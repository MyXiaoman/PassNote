package vault.otp

import vault.model.OtpEntry
import vault.model.VaultPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * OTP 列表投影与展示状态。
 */
class OtpListTest {

    private fun otp(
        id: String = "o1",
        issuer: String = "GitHub",
        account: String = "me@example.com",
        order: Int = 0,
        period: Int = 30,
    ) = OtpEntry(
        id = id, issuer = issuer, account = account,
        secret = "JBSWY3DPEHPK3PXP", sortOrder = order, period = period,
    )

    @Test
    fun `投影过滤墓碑`() {
        var p = VaultPayload()
        p = p.upsertOtp(otp(id = "a"))
        p = p.upsertOtp(otp(id = "b"))
        p = p.deleteOtp("a")

        val rows = OtpList.rows(p)
        assertEquals(1, rows.size)
        assertEquals("b", rows[0].id)
    }

    @Test
    fun `投影按 sortOrder 排序`() {
        var p = VaultPayload()
        p = p.upsertOtp(otp(id = "c", issuer = "C", order = 30))
        p = p.upsertOtp(otp(id = "a", issuer = "A", order = 10))
        p = p.upsertOtp(otp(id = "b", issuer = "B", order = 20))

        assertEquals(listOf("A", "B", "C"), OtpList.rows(p).map { it.issuer })
    }

    @Test
    fun `空账号显示占位文案`() {
        var p = VaultPayload()
        p = p.upsertOtp(otp(account = ""))
        assertEquals("（无账号）", OtpList.rows(p)[0].displayAccount)
    }

    @Test
    fun `按 issuer 过滤`() {
        var p = VaultPayload()
        p = p.upsertOtp(otp(id = "a", issuer = "GitHub"))
        p = p.upsertOtp(otp(id = "b", issuer = "Google"))
        val rows = OtpList.rows(p)

        assertEquals(1, OtpList.filter(rows, "GitHub").size)
        assertEquals(1, OtpList.filter(rows, "github").size, "应大小写不敏感")
        assertEquals(2, OtpList.filter(rows, "").size)
        assertEquals(0, OtpList.filter(rows, "zzz").size)
    }

    @Test
    fun `按账号过滤`() {
        var p = VaultPayload()
        p = p.upsertOtp(otp(id = "a", account = "me@gh.com"))
        p = p.upsertOtp(otp(id = "b", account = "me@gmail.com"))
        val rows = OtpList.rows(p)
        assertEquals(1, OtpList.filter(rows, "gh.com").size)
    }

    // ---------------------------------------------------- 展示状态

    @Test
    fun `展示状态包含验证码`() {
        var p = VaultPayload()
        p = p.upsertOtp(otp())
        val row = OtpList.rows(p)[0]

        val state = OtpList.stateOf(row, 59)
        assertEquals(6, state.code.length)
        assertTrue(state.code.all { it.isDigit() })
    }

    @Test
    fun `剩余秒数与进度正确`() {
        var p = VaultPayload()
        p = p.upsertOtp(otp(period = 30))
        val row = OtpList.rows(p)[0]

        // 刚换码那一秒
        var state = OtpList.stateOf(row, 30)
        assertEquals(30, state.secondsRemaining)
        assertEquals(1.0f, state.progress)

        // 中间
        state = OtpList.stateOf(row, 45)
        assertEquals(15, state.secondsRemaining)
        assertEquals(0.5f, state.progress, 0.01f)

        // 快到点
        state = OtpList.stateOf(row, 59)
        assertEquals(1, state.secondsRemaining)
    }

    @Test
    fun `剩余五秒以上可以复制`() {
        var p = VaultPayload()
        p = p.upsertOtp(otp(period = 30))
        val row = OtpList.rows(p)[0]

        // 剩余 5 秒（ts=55 → 剩 5）不该被禁
        assertTrue(OtpList.stateOf(row, 55).copyEnabled, "剩余正好 5 秒还能复制")
        // 剩余 6 秒
        assertTrue(OtpList.stateOf(row, 54).copyEnabled)
        assertTrue(OtpList.stateOf(row, 30).copyEnabled)
    }

    @Test
    fun `剩余不足五秒禁止复制`() {
        var p = VaultPayload()
        p = p.upsertOtp(otp(period = 30))
        val row = OtpList.rows(p)[0]

        // 剩余 4 秒
        assertFalse(OtpList.stateOf(row, 56).copyEnabled, "剩余 4 秒应禁复制")
        // 剩余 1 秒
        assertFalse(OtpList.stateOf(row, 59).copyEnabled, "剩余 1 秒应禁复制")
    }

    @Test
    fun `边界 5 秒是分界点`() {
        var p = VaultPayload()
        p = p.upsertOtp(otp(period = 30))
        val row = OtpList.rows(p)[0]

        assertEquals(5, row.secondsRemaining(55))
        assertTrue(row.isTooLateToCopy(56), "剩 4 秒算太晚")
        assertFalse(row.isTooLateToCopy(55), "剩 5 秒还不算太晚")
    }

    @Test
    fun `六十秒周期也遵守同样的截止规则`() {
        var p = VaultPayload()
        p = p.upsertOtp(otp(period = 60))
        val row = OtpList.rows(p)[0]

        assertTrue(row.isTooLateToCopy(56), "剩 4 秒禁复制")
        assertFalse(row.isTooLateToCopy(55), "剩 5 秒可以")
        assertFalse(row.isTooLateToCopy(0), "剩 60 秒可以")
    }

    @Test
    fun `周期内验证码稳定`() {
        var p = VaultPayload()
        p = p.upsertOtp(otp(period = 30))
        val row = OtpList.rows(p)[0]

        val base = row.code(30)
        for (t in 30L..59L) {
            assertEquals(base, row.code(t), "周期内 $t 秒不该换码")
        }
        // 跨周期才换
        assertTrue(base != row.code(60))
    }

    @Test
    fun `八位验证码也正确`() {
        var p = VaultPayload()
        p = p.upsertOtp(otp().copy(digits = 8))
        val row = OtpList.rows(p)[0]
        assertEquals(8, row.code(1000).length)
    }

    @Test
    fun `不同 issuer 生成不同码`() {
        var p = VaultPayload()
        p = p.upsertOtp(otp(id = "a", issuer = "A"))
        p = p.upsertOtp(
            otp(id = "b", issuer = "B").copy(secret = "MFRGGZDFMZTWQ2LK")
        )
        val rows = OtpList.rows(p)
        assertTrue(rows[0].code(1000) != rows[1].code(1000))
    }

    // ---------------------------------------------------------- 搜索

    /** 直接构造 OtpRow（列表投影后的形态）。 */
    private fun row(
        id: String,
        issuer: String,
        account: String = "",
        secret: String = "JBSWY3DPEHPK3PXP",
    ) = OtpRow(
        id = id,
        issuer = issuer,
        account = account,
        secret = secret,
        algorithm = "SHA1",
        digits = 6,
        period = 30,
        sortOrder = 0,
    )

    @Test
    fun `搜索匹配 issuer`() {
        val rows = listOf(
            row("1", issuer = "GitHub", account = "me@x.com"),
            row("2", issuer = "Google", account = "me@y.com"),
        )
        assertEquals(1, search(rows, "github").size)
        assertEquals(1, search(rows, "GITHUB").size, "应大小写不敏感")
    }

    @Test
    fun `搜索匹配 account`() {
        val rows = listOf(
            row("1", issuer = "GitHub", account = "work@company.com"),
            row("2", issuer = "Google", account = "personal@gmail.com"),
        )
        val got = search(rows, "company")
        assertEquals(1, got.size)
        assertEquals("1", got[0].id)
    }

    @Test
    fun `空关键词返回全部`() {
        val rows = listOf(row("1", "A", "a"), row("2", "B", "b"))
        assertEquals(2, search(rows, "").size)
        assertEquals(2, search(rows, "   ").size)
    }

    @Test
    fun `不匹配 secret`() {
        val rows = listOf(
            row("1", issuer = "GitHub", account = "me@x.com", secret = "JBSWY3DPEHPK3PXP"),
        )
        assertEquals(0, search(rows, "JBSWY3").size, "密钥不该被搜到")
    }

    @Test
    fun `没有匹配返回空列表`() {
        val rows = listOf(row("1", "GitHub", "me@x.com"))
        assertTrue(search(rows, "zzz").isEmpty())
    }
}

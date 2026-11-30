package vault.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * OTP 条目——独立数据模型。
 */
class OtpEntryTest {

    private fun otp(
        id: String = "otp-1",
        issuer: String = "GitHub",
    ) = OtpEntry(
        id = id,
        issuer = issuer,
        account = "me@example.com",
        secret = "JBSWY3DPEHPK3PXP",
    )

    @Test
    fun `默认参数正确`() {
        val e = otp()
        assertEquals("SHA1", e.algorithm, "默认算法应为 SHA1")
        assertEquals(6, e.digits, "默认 6 位")
        assertEquals(30, e.period, "默认 30 秒")
    }

    @Test
    fun `新增与查找`() {
        val v = VaultPayload().upsertOtp(otp())
        assertNotNull(v.otpById("otp-1"))
        assertEquals(1, v.otpEntries.size)
    }

    @Test
    fun `OTP 与密码是两个独立集合`() {
        var v = VaultPayload()
        v = v.upsertPassword(PasswordEntry(id = "pwd-1", title = "密码"))
        v = v.upsertOtp(otp(id = "otp-1"))

        assertEquals(1, v.passwords.size)
        assertEquals(1, v.otpEntries.size)
        // 两个 id 空间互不重叠，删一个不影响另一个
        v = v.deletePassword("pwd-1")
        assertTrue(v.otpById("otp-1")!!.deleted.not(), "删密码不该影响 OTP")
    }

    @Test
    fun `删除 OTP 是打墓碑`() {
        var v = VaultPayload().upsertOtp(otp())
        v = v.deleteOtp("otp-1", now = 5000L)

        val dead = v.otpById("otp-1")!!
        assertTrue(dead.deleted)
        assertEquals(2, dead.version)
        assertEquals(5000L, dead.updatedAt)
        assertEquals(0, v.visibleOtpEntries().size)
    }

    @Test
    fun `可见列表按 sortOrder 排序`() {
        var v = VaultPayload()
        v = v.upsertOtp(otp(id = "c", issuer = "C").copy(sortOrder = 30))
        v = v.upsertOtp(otp(id = "a", issuer = "A").copy(sortOrder = 10))
        v = v.upsertOtp(otp(id = "b", issuer = "B").copy(sortOrder = 20))

        val order = v.visibleOtpEntries().map { it.issuer }
        assertEquals(listOf("A", "B", "C"), order)
    }

    @Test
    fun `支持 SHA256 与 8 位 与 60 秒`() {
        val e = otp().copy(algorithm = "SHA256", digits = 8, period = 60)
        val v = VaultPayload().upsertOtp(e)
        val back = v.otpById("otp-1")!!
        assertEquals("SHA256", back.algorithm)
        assertEquals(8, back.digits)
        assertEquals(60, back.period)
    }

    @Test
    fun `非法参数要被拒绝`() {
        assertFailsWith<IllegalArgumentException>("未知算法应拒绝") {
            otp().copy(algorithm = "MD5")
        }
        assertFailsWith<IllegalArgumentException>("位数只能是 6 或 8") {
            otp().copy(digits = 7)
        }
        assertFailsWith<IllegalArgumentException>("周期只能是 30 或 60") {
            otp().copy(period = 45)
        }
        assertFailsWith<IllegalArgumentException>("空 issuer 应拒绝") {
            otp(issuer = "")
        }
        assertFailsWith<IllegalArgumentException>("空 secret 应拒绝") {
            otp().copy(secret = "")
        }
    }

    @Test
    fun `序列化往返`() {
        val e = otp().copy(notes = "备注", tags = listOf("工作"), sortOrder = 5)
        val json = kotlinx.serialization.json.Json { encodeDefaults = true }
        val back = json.decodeFromString(
            OtpEntry.serializer(),
            json.encodeToString(OtpEntry.serializer(), e)
        )
        assertEquals(e, back)
    }
}

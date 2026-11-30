package vault.merge

import vault.model.OtpEntry
import vault.model.PasswordEntry
import vault.model.VaultPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TombstonePrunerTest {

    private val DAY = 24L * 60 * 60 * 1000
    private val NOW = 1_700_000_000_000L

    private fun pw(
        id: String,
        deleted: Boolean = false,
        updatedAt: Long = NOW,
    ) = PasswordEntry(
        id = id, title = id, deleted = deleted, updatedAt = updatedAt,
    )

    private fun otp(
        id: String,
        deleted: Boolean = false,
        updatedAt: Long = NOW,
    ) = OtpEntry(
        id = id, issuer = id, account = "", secret = "JBSWY3DPEHPK3PXP",
        deleted = deleted, updatedAt = updatedAt,
    )

    @Test
    fun `未删除的记录不会被清`() {
        val p = VaultPayload(passwords = listOf(pw("a", deleted = false, updatedAt = NOW - 200 * DAY)))
        val r = TombstonePruner.prune(p, NOW, 90)
        assertEquals(0, r.totalRemoved)
        assertEquals(1, r.payload.passwords.size)
    }

    @Test
    fun `超过保留期的墓碑被清掉`() {
        val p = VaultPayload(
            passwords = listOf(
                pw("old", deleted = true, updatedAt = NOW - 100 * DAY),
                pw("new", deleted = true, updatedAt = NOW - 10 * DAY),
            )
        )
        val r = TombstonePruner.prune(p, NOW, 90)
        assertEquals(1, r.totalRemoved)
        assertEquals(listOf("new"), r.payload.passwords.map { it.id })
    }

    @Test
    fun `刚好在保留期边界的不清`() {
        val p = VaultPayload(
            passwords = listOf(pw("edge", deleted = true, updatedAt = NOW - 90 * DAY))
        )
        val r = TombstonePruner.prune(p, NOW, 90)
        assertEquals(0, r.totalRemoved, "正好 90 天不该清，要严格大于")
    }

    @Test
    fun `OTP 墓碑也会被清`() {
        val p = VaultPayload(
            otpEntries = listOf(
                otp("old", deleted = true, updatedAt = NOW - 100 * DAY),
                otp("alive", deleted = false),
            )
        )
        val r = TombstonePruner.prune(p, NOW, 90)
        assertEquals(1, r.totalRemoved)
        assertEquals(1, r.removedOtps)
        assertEquals(listOf("alive"), r.payload.otpEntries.map { it.id })
    }

    @Test
    fun `密码和 OTP 同时清理`() {
        val p = VaultPayload(
            passwords = listOf(pw("p1", deleted = true, updatedAt = NOW - 100 * DAY)),
            otpEntries = listOf(otp("o1", deleted = true, updatedAt = NOW - 100 * DAY)),
        )
        val r = TombstonePruner.prune(p, NOW, 90)
        assertEquals(2, r.totalRemoved)
        assertEquals(1, r.removedPasswords)
        assertEquals(1, r.removedOtps)
        assertTrue(r.payload.passwords.isEmpty())
        assertTrue(r.payload.otpEntries.isEmpty())
    }

    @Test
    fun `updatedAt 为 0 的墓碑不清`() {
        // 防御性：老数据可能没有 updatedAt。不清更安全——
        // 宁可留着一个不知道多久前删的条目，也别误清刚删的。
        val p = VaultPayload(
            passwords = listOf(pw("unknown", deleted = true, updatedAt = 0))
        )
        val r = TombstonePruner.prune(p, NOW, 90)
        assertEquals(0, r.totalRemoved)
        assertEquals(1, r.payload.passwords.size)
    }

    @Test
    fun `countPrunable 只返回数量不改数据`() {
        val p = VaultPayload(
            passwords = listOf(
                pw("a", deleted = true, updatedAt = NOW - 100 * DAY),
                pw("b", deleted = true, updatedAt = NOW - 100 * DAY),
                pw("c"),
            )
        )
        assertEquals(2, TombstonePruner.countPrunable(p, NOW, 90))
        // 原 payload 未被修改
        assertEquals(3, p.passwords.size)
    }

    @Test
    fun `changed 标记正确`() {
        val nothing = TombstonePruner.prune(VaultPayload(), NOW, 90)
        assertFalse(nothing.changed)

        val something = TombstonePruner.prune(
            VaultPayload(passwords = listOf(pw("x", deleted = true, updatedAt = NOW - 200 * DAY))),
            NOW, 90,
        )
        assertTrue(something.changed)
    }

    @Test
    fun `自定义保留天数`() {
        val p = VaultPayload(
            passwords = listOf(pw("a", deleted = true, updatedAt = NOW - 10 * DAY))
        )
        assertEquals(0, TombstonePruner.prune(p, NOW, 90).totalRemoved)
        assertEquals(1, TombstonePruner.prune(p, NOW, 5).totalRemoved, "保留 5 天时该清")
    }

    @Test
    fun `保留天数为 0 会抛异常`() {
        val r = runCatching { TombstonePruner.prune(VaultPayload(), NOW, 0) }
        assertTrue(r.isFailure, "retainDays=0 应该拒绝——那会清掉所有墓碑，同步就废了")
    }
}

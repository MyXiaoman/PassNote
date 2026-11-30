package vault.merge

import vault.model.OtpEntry
import vault.model.PasswordEntry
import vault.model.VaultPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 库级合并：两个集合各自独立、互不干扰。
 */
class VaultMergerTest {

    private fun pw(id: String, v: Long, title: String = "T") =
        PasswordEntry(id = id, version = v, title = title)

    private fun otp(id: String, v: Long, issuer: String = "Issuer") =
        OtpEntry(id = id, version = v, issuer = issuer, secret = "JBSWY3DPEHPK3PXP")

    @Test
    fun `两个集合各自独立合并`() {
        val local = VaultPayload(
            passwords = listOf(pw("p1", 1)),
            otpEntries = listOf(otp("o1", 1)),
        )
        val remote = VaultPayload(
            passwords = listOf(pw("p2", 1)),
            otpEntries = listOf(otp("o2", 1)),
        )

        val r = VaultMerger.merge(local, remote, now = 1000L)

        assertEquals(2, r.merged.passwords.size)
        assertEquals(2, r.merged.otpEntries.size)
        assertFalse(r.hasConflict)
    }

    @Test
    fun `删密码不影响 OTP`() {
        val local = VaultPayload(
            passwords = listOf(pw("p1", 1)),
            otpEntries = listOf(otp("o1", 1)),
        )
        val remote = VaultPayload(
            passwords = listOf(pw("p1", 5).copy(deleted = true)),
            otpEntries = listOf(otp("o1", 1)),
        )

        val r = VaultMerger.merge(local, remote, now = 1000L)

        assertTrue(r.merged.passwordById("p1")!!.deleted, "密码应被删除")
        assertFalse(r.merged.otpById("o1")!!.deleted, "OTP 不该受影响")
        assertEquals(1, r.merged.visibleOtpEntries().size)
    }

    @Test
    fun `密码冲突与 OTP 冲突分别返回`() {
        val local = VaultPayload(
            passwords = listOf(pw("p1", 3, "本地密码版")),
            otpEntries = listOf(otp("o1", 3, "本地发行方")),
        )
        val remote = VaultPayload(
            passwords = listOf(pw("p1", 3, "远端密码版")),
            otpEntries = listOf(otp("o1", 3, "远端发行方")),
        )

        val r = VaultMerger.merge(local, remote, now = 5000L)

        assertEquals(1, r.passwordConflicts.size, "密码应有一条冲突")
        assertEquals(1, r.otpConflicts.size, "OTP 应有一条冲突")
        assertEquals(2, r.conflictCount)
        assertTrue(r.hasConflict)
    }

    @Test
    fun `密码冲突不影响 OTP 无冲突状态`() {
        val local = VaultPayload(
            passwords = listOf(pw("p1", 3, "本地")),
            otpEntries = listOf(otp("o1", 1)),
        )
        val remote = VaultPayload(
            passwords = listOf(pw("p1", 3, "远端")),
            otpEntries = listOf(otp("o1", 1)),
        )

        val r = VaultMerger.merge(local, remote, now = 5000L)

        assertEquals(1, r.passwordConflicts.size)
        assertEquals(0, r.otpConflicts.size)
    }

    @Test
    fun `OTP 合并同样遵守版本号大者胜`() {
        val local = VaultPayload(otpEntries = listOf(otp("o1", 2, "旧")))
        val remote = VaultPayload(otpEntries = listOf(otp("o1", 9, "新")))

        val r = VaultMerger.merge(local, remote, now = 1000L)
        assertEquals("新", r.merged.otpById("o1")!!.issuer)
        assertFalse(r.hasConflict)
    }

    @Test
    fun `合并是幂等的 重复合并同一对结果不变`() {
        val local = VaultPayload(passwords = listOf(pw("p1", 3, "本地")))
        val remote = VaultPayload(passwords = listOf(pw("p1", 3, "远端")))

        val first = VaultMerger.merge(local, remote, now = 1000L)
        assertEquals(1, first.passwordConflicts.size)

        // 冲突副本落地之后，再合一次不应该再产生新冲突
        val second = VaultMerger.merge(first.merged, remote, now = 2000L)
        assertEquals(
            0, second.passwordConflicts.size,
            "已经落地过的冲突副本不该每轮都再产生一条，实际：${second.passwordConflicts.size}"
        )
    }

    @Test
    fun `内容比较不看 updatedAt`() {
        val a = PasswordEntry(id = "x", version = 1, updatedAt = 100L, title = "同")
        val b = PasswordEntry(id = "x", version = 1, updatedAt = 999999L, title = "同")
        assertTrue(
            VaultMerger.passwordContentEquals(a, b),
            "updatedAt 不同但正文相同，不该算冲突"
        )
    }

    @Test
    fun `内容比较覆盖所有正文字段`() {
        val base = PasswordEntry(id = "x", version = 1, title = "T", username = "u", password = "p")

        assertFalse(VaultMerger.passwordContentEquals(base, base.copy(title = "T2")))
        assertFalse(VaultMerger.passwordContentEquals(base, base.copy(username = "u2")))
        assertFalse(VaultMerger.passwordContentEquals(base, base.copy(password = "p2")))
        assertFalse(VaultMerger.passwordContentEquals(base, base.copy(url = "http://x")))
        assertFalse(VaultMerger.passwordContentEquals(base, base.copy(notes = "备注")))
        assertFalse(VaultMerger.passwordContentEquals(base, base.copy(tags = listOf("t"))))
        assertFalse(VaultMerger.passwordContentEquals(base, base.copy(deleted = true)))
        // 置顶状态也是「内容」的一部分。
        // 漏掉它会导致：两边只有置顶不同时被判「内容相同」，
        // 于是静默丢掉远端改的置顶状态，而且没有任何冲突提示。
        assertFalse(
            VaultMerger.passwordContentEquals(base, base.copy(pinned = true)),
            "pinned 必须纳入内容比较，否则置顶状态会静默丢失",
        )
    }

    @Test
    fun `OTP 内容比较覆盖所有正文字段`() {
        val base = OtpEntry(id = "x", version = 1, issuer = "I", secret = "S")

        assertFalse(VaultMerger.otpContentEquals(base, base.copy(issuer = "I2")))
        assertFalse(VaultMerger.otpContentEquals(base, base.copy(account = "a")))
        assertFalse(VaultMerger.otpContentEquals(base, base.copy(secret = "S2")))
        assertFalse(VaultMerger.otpContentEquals(base, base.copy(algorithm = "SHA256")))
        assertFalse(VaultMerger.otpContentEquals(base, base.copy(digits = 8)))
        assertFalse(VaultMerger.otpContentEquals(base, base.copy(period = 60)))
        assertFalse(VaultMerger.otpContentEquals(base, base.copy(sortOrder = 5)))
        assertFalse(
            VaultMerger.otpContentEquals(base, base.copy(pinned = true)),
            "pinned 必须纳入 OTP 内容比较",
        )
    }

    @Test
    fun `只有置顶不同时算冲突而不是相同`() {
        // 这是第 13 条的直接回归：
        // 两台设备只有置顶状态不同 → 必须产生冲突，不能静默取本地
        val local = PasswordEntry(id = "p1", version = 3, title = "T", pinned = true)
        val remote = PasswordEntry(id = "p1", version = 3, title = "T", pinned = false)

        assertFalse(
            VaultMerger.passwordContentEquals(local, remote),
            "只有 pinned 不同，内容比较必须返回 false（否则会判成「内容相同」而静默覆盖）",
        )

        val merged = VaultMerger.merge(
            local = VaultPayload(passwords = listOf(local)),
            remote = VaultPayload(passwords = listOf(remote)),
        )

        assertTrue(
            merged.conflictCount > 0,
            "只有置顶不同也该产生冲突，让用户决定。实际冲突数：${merged.conflictCount}",
        )
    }
}

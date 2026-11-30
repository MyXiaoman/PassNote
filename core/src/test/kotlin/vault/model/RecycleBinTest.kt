package vault.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 「最近删除」的恢复与清空。
 *
 * 重点验证一个反直觉的地方：**删除也是一种修改**，
 * 所以恢复时必须递增 version，否则同步时恢复会被墓碑盖掉。
 */
class RecycleBinTest {

    private fun pw(
        id: String,
        title: String = "GitHub",
        version: Long = 1,
        deleted: Boolean = false,
        updatedAt: Long = 0L,
    ) = PasswordEntry(
        id = id, title = title, version = version,
        deleted = deleted, updatedAt = updatedAt,
    )

    private fun otp(
        id: String,
        issuer: String = "GitHub",
        version: Long = 1,
        deleted: Boolean = false,
        updatedAt: Long = 0L,
    ) = OtpEntry(
        id = id, issuer = issuer, account = "",
        secret = "JBSWY3DPEHPK3PXP", version = version,
        deleted = deleted, updatedAt = updatedAt,
    )

    // ------------------------------------------------------ 列表

    @Test
    fun `已删除的密码按删除时间倒序`() {
        val p = VaultPayload(
            passwords = listOf(
                pw("a", deleted = true, updatedAt = 1000),
                pw("b", deleted = true, updatedAt = 3000),
                pw("c", deleted = true, updatedAt = 2000),
                pw("d", deleted = false),
            )
        )
        assertEquals(listOf("b", "c", "a"), p.deletedPasswords().map { it.id })
    }

    @Test
    fun `已删除的 OTP 按删除时间倒序`() {
        val p = VaultPayload(
            otpEntries = listOf(
                otp("a", deleted = true, updatedAt = 100),
                otp("b", deleted = true, updatedAt = 300),
            )
        )
        assertEquals(listOf("b", "a"), p.deletedOtpEntries().map { it.id })
    }

    @Test
    fun `空回收站返回空列表`() {
        assertTrue(VaultPayload().deletedPasswords().isEmpty())
        assertTrue(VaultPayload().deletedOtpEntries().isEmpty())
    }

    // ------------------------------------------------------ 恢复

    @Test
    fun `恢复密码会递增版本号`() {
        val p = VaultPayload(
            passwords = listOf(pw("a", version = 4, deleted = true))
        )
        val r = p.restorePassword("a")
        val e = r.passwordById("a")!!
        assertFalse(e.deleted)
        assertEquals(5L, e.version, "必须递增，否则同步时恢复会被墓碑盖掉")
    }

    @Test
    fun `恢复未删除的记录是幂等的`() {
        val p = VaultPayload(passwords = listOf(pw("a", version = 3)))
        val r = p.restorePassword("a")
        assertEquals(p, r, "本来就没删，不该动任何东西")
    }

    @Test
    fun `恢复不存在的 id 原样返回`() {
        val p = VaultPayload(passwords = listOf(pw("a")))
        assertEquals(p, p.restorePassword("nonexistent"))
    }

    @Test
    fun `恢复的密码重新出现在可见列表`() {
        val p = VaultPayload(passwords = listOf(pw("a", deleted = true)))
        assertEquals(0, p.visiblePasswords().size)
        assertEquals(1, p.restorePassword("a").visiblePasswords().size)
    }

    @Test
    fun `恢复 OTP 同样递增版本号`() {
        val p = VaultPayload(
            otpEntries = listOf(otp("o", version = 7, deleted = true))
        )
        val e = p.restoreOtp("o").otpById("o")!!
        assertFalse(e.deleted)
        assertEquals(8L, e.version)
    }

    // ------------------------------------------------------ 永久删除

    @Test
    fun `永久删除会真的移除记录`() {
        val p = VaultPayload(
            passwords = listOf(pw("a", deleted = true), pw("b"))
        )
        val r = p.purgePassword("a")
        assertEquals(1, r.passwords.size)
        assertEquals(null, r.passwordById("a"))
    }

    @Test
    fun `不能永久删除未删除的活记录`() {
        val p = VaultPayload(passwords = listOf(pw("a", deleted = false)))
        val r = p.purgePassword("a")
        assertEquals(p, r, "活记录必须先走删除流程，不能直接清")
        assertEquals(1, r.passwords.size)
    }

    @Test
    fun `永久删除不存在的不报错`() {
        val p = VaultPayload(passwords = listOf(pw("a", deleted = true)))
        assertEquals(p, p.purgePassword("zzz"))
    }

    @Test
    fun `永久删除 OTP 墓碑`() {
        val p = VaultPayload(
            otpEntries = listOf(otp("o", deleted = true), otp("k"))
        )
        val r = p.purgeOtp("o")
        assertEquals(1, r.otpEntries.size)
        assertEquals(null, r.otpById("o"))
    }

    @Test
    fun `墓碑清理不会误清活记录`() {
        val p = VaultPayload(
            passwords = listOf(pw("dead", deleted = true), pw("alive", deleted = false))
        )
        val r = p.purgePassword("dead")
        assertEquals(listOf("alive"), r.passwords.map { it.id })
        assertFalse(r.passwordById("alive")!!.deleted)
    }
}

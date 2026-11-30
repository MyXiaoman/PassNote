package vault.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 置顶排序 + schema 版本号。
 *
 * 两件事放一个文件：它们都是「数据模型演进」的一部分，
 * 而且置顶字段正是用默认值兼容旧库的活例子。
 */
class PinnedAndSchemaTest {

    private fun pw(id: String, title: String, pinned: Boolean = false) = PasswordEntry(
        id = id, title = title, pinned = pinned,
    )

    private fun otp(id: String, issuer: String, order: Int = 0, pinned: Boolean = false) = OtpEntry(
        id = id, issuer = issuer, account = "", secret = "JBSWY3DPEHPK3PXP",
        sortOrder = order, pinned = pinned,
    )

    // ------------------------------------------------------ 置顶排序

    @Test
    fun `置顶的密码排在最前`() {
        val p = VaultPayload(
            passwords = listOf(
                pw("1", "Apple"),
                pw("2", "Zebra", pinned = true),
                pw("3", "Banana"),
            )
        )
        val got = p.visiblePasswords().map { it.title }
        assertEquals(listOf("Zebra", "Apple", "Banana"), got)
    }

    @Test
    fun `多个置顶之间按名称排`() {
        val p = VaultPayload(
            passwords = listOf(
                pw("1", "Zulu", pinned = true),
                pw("2", "Alpha", pinned = true),
                pw("3", "Mike"),
            )
        )
        assertEquals(listOf("Alpha", "Zulu", "Mike"), p.visiblePasswords().map { it.title })
    }

    @Test
    fun `名称排序不区分大小写`() {
        val p = VaultPayload(
            passwords = listOf(pw("1", "beta"), pw("2", "Alpha"), pw("3", "gamma"))
        )
        assertEquals(listOf("Alpha", "beta", "gamma"), p.visiblePasswords().map { it.title })
    }

    @Test
    fun `墓碑不参与排序`() {
        val p = VaultPayload(
            passwords = listOf(
                pw("1", "Deleted", pinned = true).copy(deleted = true),
                pw("2", "Alive"),
            )
        )
        assertEquals(listOf("Alive"), p.visiblePasswords().map { it.title })
    }

    @Test
    fun `置顶的 OTP 排在最前`() {
        val p = VaultPayload(
            otpEntries = listOf(
                otp("1", "First", order = 0),
                otp("2", "Pinned", order = 99, pinned = true),
                otp("3", "Second", order = 1),
            )
        )
        assertEquals(listOf("Pinned", "First", "Second"), p.visibleOtpEntries().map { it.issuer })
    }

    @Test
    fun `OTP 非置顶按 sortOrder 排`() {
        val p = VaultPayload(
            otpEntries = listOf(
                otp("1", "C", order = 30),
                otp("2", "A", order = 10),
                otp("3", "B", order = 20),
            )
        )
        assertEquals(listOf("A", "B", "C"), p.visibleOtpEntries().map { it.issuer })
    }

    // ------------------------------------------------------ 版本号

    @Test
    fun `新库带当前版本号`() {
        assertEquals(VaultPayload.CURRENT_SCHEMA_VERSION, VaultPayload().schemaVersion)
    }

    @Test
    fun `旧库没有版本号字段时按 1 处理`() {
        // 模拟 V1.0 之前的库：JSON 里没有 schemaVersion
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val text = """{"passwords":[],"otpEntries":[]}"""

        val r = SchemaMigration.decode(json, text)
        assertTrue(r is SchemaMigration.Result.Ok, "应该能正常读出，实际 $r")
        assertEquals(1, (r as SchemaMigration.Result.Ok).payload.schemaVersion)
    }

    @Test
    fun `未来版本的库被明确拒绝`() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val text = """{"schemaVersion":99,"passwords":[],"otpEntries":[]}"""

        val r = SchemaMigration.decode(json, text, appVersion = 1)
        assertTrue(r is SchemaMigration.Result.TooNew, "应该拒绝，实际 $r")
        assertEquals(99, (r as SchemaMigration.Result.TooNew).vaultVersion)
    }

    @Test
    fun `同版本的库正常读出`() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val text = """{"schemaVersion":1,"passwords":[],"otpEntries":[]}"""

        val r = SchemaMigration.decode(json, text)
        assertTrue(r is SchemaMigration.Result.Ok)
    }

    @Test
    fun `没有 pinned 字段的旧 JSON 能读出且默认 false`() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        // V1.0 的密码记录里没有 pinned
        val text = """
            {"schemaVersion":1,
             "passwords":[{"id":"a","title":"Old","username":"","password":""}],
             "otpEntries":[]}
        """.trimIndent()

        val r = SchemaMigration.decode(json, text)
        assertTrue(r is SchemaMigration.Result.Ok, "应该能读，实际 $r")
        val entry = (r as SchemaMigration.Result.Ok).payload.passwords.first()
        assertFalse(entry.pinned, "缺失的 pinned 应默认为 false")
    }
}

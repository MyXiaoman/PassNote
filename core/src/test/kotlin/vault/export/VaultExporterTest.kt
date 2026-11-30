package vault.export

import vault.model.OtpEntry
import vault.model.PasswordEntry
import vault.model.VaultPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VaultExporterTest {

    private fun pw(
        id: String = "p1",
        title: String = "GitHub",
        username: String = "me@x.com",
        password: String = "secret123",
        url: String? = "https://github.com",
        notes: String? = null,
        pinned: Boolean = false,
        deleted: Boolean = false,
        tags: List<String> = emptyList(),
    ) = PasswordEntry(
        id = id, title = title, username = username, password = password,
        url = url, notes = notes, pinned = pinned, deleted = deleted, tags = tags,
    )

    private fun otp(id: String = "o1", issuer: String = "GitHub", pinned: Boolean = false) =
        OtpEntry(
            id = id, issuer = issuer, account = "me@x.com",
            secret = "JBSWY3DPEHPK3PXP", pinned = pinned,
        )

    // ---------------------------------------------------------- CSV

    @Test
    fun `CSV 有表头且列名通用`() {
        val r = VaultExporter.toCsv(VaultPayload(passwords = listOf(pw())))
        val header = r.content.lineSequence().first()
        // 第一个字符是 BOM，跳过
        assertTrue(header.contains("name,url,username,password,notes"))
    }

    @Test
    fun `CSV 带 BOM 让 Excel 正确识别 UTF-8`() {
        val r = VaultExporter.toCsv(VaultPayload(passwords = listOf(pw(title = "中文名"))))
        assertEquals('\uFEFF', r.content.first())
        assertTrue(r.content.contains("中文名"))
    }

    @Test
    fun `CSV 不含已删除的记录`() {
        val r = VaultExporter.toCsv(
            VaultPayload(passwords = listOf(pw(id = "a"), pw(id = "b", deleted = true)))
        )
        assertEquals(1, r.entryCount)
        assertTrue(r.content.contains("GitHub"))
    }

    @Test
    fun `CSV 转义含逗号的字段`() {
        val r = VaultExporter.toCsv(
            VaultPayload(passwords = listOf(pw(notes = "a, b, c")))
        )
        assertTrue(r.content.contains("\"a, b, c\""))
    }

    @Test
    fun `CSV 转义含引号的字段`() {
        val r = VaultExporter.toCsv(
            VaultPayload(passwords = listOf(pw(notes = "he said \"hi\"")))
        )
        // 内部引号变成两个
        assertTrue(r.content.contains("he said \"\"hi\"\""))
    }

    @Test
    fun `CSV 转义换行`() {
        val r = VaultExporter.toCsv(
            VaultPayload(passwords = listOf(pw(notes = "line1\nline2")))
        )
        assertTrue(r.content.contains("\"line1\nline2\""))
    }

    @Test
    fun `CSV 用 CRLF 换行`() {
        val r = VaultExporter.toCsv(VaultPayload(passwords = listOf(pw())))
        assertTrue(r.content.contains("\r\n"))
    }

    @Test
    fun `CSV 空库只有表头`() {
        val r = VaultExporter.toCsv(VaultPayload())
        assertEquals(0, r.entryCount)
        // 空库 = BOM + 表头 + 一个 CRLF，只有一个非空行
        assertEquals(1, r.content.split("\r\n").filter { it.isNotBlank() }.size)
    }

    // ---------------------------------------------------------- JSON

    @Test
    fun `JSON 包含密码和 OTP`() {
        val r = VaultExporter.toJson(
            VaultPayload(passwords = listOf(pw(), pw(id = "p2")), otpEntries = listOf(otp()))
        )
        assertEquals(3, r.entryCount)
        assertTrue(r.content.contains("\"passwords\""))
        assertTrue(r.content.contains("\"otpEntries\""))
        assertTrue(r.content.contains("JBSWY3DPEHPK3PXP"))
    }

    @Test
    fun `JSON 转义特殊字符`() {
        val r = VaultExporter.toJson(
            VaultPayload(passwords = listOf(pw(notes = "quote\" and \\ back")))
        )
        assertTrue(r.content.contains("\\\""), "引号应被转义")
        assertTrue(r.content.contains("\\\\"), "反斜杠应被转义")
    }

    @Test
    fun `JSON 不含已删除`() {
        val r = VaultExporter.toJson(
            VaultPayload(passwords = listOf(pw(id = "a"), pw(id = "b", deleted = true)))
        )
        assertEquals(1, r.entryCount)
    }

    @Test
    fun `JSON 保留置顶标记`() {
        val r = VaultExporter.toJson(
            VaultPayload(passwords = listOf(pw(pinned = true)))
        )
        assertTrue(r.content.contains("\"pinned\": true"))
    }

    @Test
    fun `建议的文件名带时间戳和正确扩展名`() {
        val csv = VaultExporter.toCsv(VaultPayload())
        val json = VaultExporter.toJson(VaultPayload())
        assertTrue(csv.suggestedFileName.endsWith(".csv"))
        assertTrue(json.suggestedFileName.endsWith(".json"))
        assertTrue(csv.suggestedFileName.contains("-"))
    }

    @Test
    fun `JSON 里 null 字段正确输出`() {
        val r = VaultExporter.toJson(
            VaultPayload(passwords = listOf(pw(url = null, notes = null)))
        )
        assertTrue(r.content.contains("\"url\": null"))
        assertTrue(r.content.contains("\"notes\": null"))
    }
}

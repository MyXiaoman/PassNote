package vault.export

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * CSV 公式注入防护。
 *
 * 这是 OWASP 明确列出的攻击面：攻击者在一条记录的备注里写
 * `=HYPERLINK("http://evil","点我")`，用户导出后用 Excel 打开就中招。
 *
 * 防护方式是以 `=` `+` `-` `@` 开头的字段前面加单引号。
 * 注意**只影响导出**，库里的数据不能改——否则同步会把引号带回来。
 */
class CsvInjectionTest {

    private fun csvOf(vararg entries: Pair<String, String>, password: String = ""): String {
        // 简化构造：只塞 title 和 notes，其余留空
        val payload = vault.model.VaultPayload(
            passwords = entries.mapIndexed { i, (title, notes) ->
                vault.model.PasswordEntry(
                    id = "p$i",
                    title = title,
                    username = "",
                    password = password,
                    notes = notes,
                )
            },
        )
        return VaultExporter.toCsv(payload).content
    }

    @Test
    fun `等号开头的字段被加引号`() {
        val csv = csvOf("=1+1" to "")
        assertTrue(csv.contains("'=1+1"), "等号开头应该加单引号：$csv")
    }

    @Test
    fun `加号减号at也防护`() {
        assertTrue(csvOf("+cmd" to "").contains("'+cmd"))
        assertTrue(csvOf("-cmd" to "").contains("'-cmd"))
        assertTrue(csvOf("@SUM" to "").contains("'@SUM"))
    }

    @Test
    fun `HYPERLINK 攻击串被防护`() {
        val attack = """=HYPERLINK("http://evil.example","点我")"""
        val csv = csvOf("普通标题" to attack)
        // 关键：必须出现单引号前缀，否则 Excel 会执行公式
        assertTrue(csv.contains("'=HYPERLINK"), "攻击串应该被加引号：$csv")
        // 同时引号本身要被转义成两个（RFC4180）
        assertTrue(csv.contains("\"\"http://evil"), "内部引号应该被转义：$csv")
    }

    @Test
    fun `正常内容不受影响`() {
        val csv = csvOf("GitHub" to "工作账号")
        assertTrue(csv.contains("GitHub"))
        assertTrue(csv.contains("工作账号"))
        assertFalse(csv.contains("'GitHub"), "不该给正常内容加引号")
    }

    @Test
    fun `中间出现等号不处理`() {
        // 只有开头才危险，中间是正常的
        val csv = csvOf("a=b" to "")
        assertFalse(csv.contains("'a=b"), "中间的等号不该被处理：$csv")
        assertTrue(csv.contains("a=b"))
    }

    @Test
    fun `空字段不崩`() {
        val csv = csvOf("" to "")
        assertTrue(csv.isNotEmpty())
    }


    @Test
    fun `密码列保真 不加单引号`() {
        // 这是第 45 条的回归：
        // 密码以 - 开头时**不能**加 ' 前缀，否则迁移到别的管理器就登不上。
        val csv = csvOf("普通标题" to "", password = "-Kf9!x")
        assertTrue(
            csv.contains("-Kf9!x"),
            "密码必须原样导出：$csv",
        )
        assertFalse(
            csv.contains("'-Kf9!x"),
            "密码列不该被加单引号（会导致迁移后登不上）：$csv",
        )
    }

    @Test
    fun `标题和备注仍然防护`() {
        // 密码保真，但 title / notes 的防注入不能丢
        val csv = csvOf("=cmd" to "@evil")
        assertTrue(csv.contains("'=cmd"), "标题要防护：$csv")
        assertTrue(csv.contains("'@evil"), "备注要防护：$csv")
    }

    @Test
    fun `前导空白后的危险字符也能防护`() {
        // \t=HYPERLINK(...) 在部分表格软件里也会被当公式
        val csv = csvOf("标题" to "\t=HYPERLINK(\"http://x\")")
        assertTrue(
            csv.contains("'\t=HYPERLINK") || csv.contains("'\t"),
            "前导制表符 + = 也要防护：$csv",
        )
    }}

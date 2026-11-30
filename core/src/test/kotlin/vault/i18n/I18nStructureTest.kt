package vault.i18n

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import java.io.File

/**
 * i18n 的结构性约束（第 36 条）。
 *
 * ### 为什么需要这些测试
 *
 * `StringsTest` 只检查了「有文案 / 英文里没中文」。但 i18n 还有几类
 * **只在运行时才炸**的问题，靠人工看是看不出来的：
 *
 * 1. **占位符数量不一致** —— 中文那句有 3 个 `%s`，英文只有 2 个，
 *    `String.format` 在**英文界面下**抛 `MissingFormatArgumentException`
 * 2. **双反斜杠 `\\n`** —— 界面会直接显示字面的 "\n" 两个字符
 * 3. **字面量 `%`** —— 文案里的「50%」没写成「50%%」，
 *    `String.format` 会当成格式符抛异常
 *
 * 这三类问题不会在中文界面暴露，只在切到英文时出现，
 * 而开发者通常只用一种语言测试。
 *
 * ### 关于死 key
 *
 * 这里**不做**「禁止未引用 key」的断言。
 * 理由：静态扫描无法可靠判断「反射调用」或「拼接出来的 key 名」，
 * 而且真的预留几个待用的 key 是合理的。
 * 死 key 靠定期人工清理，不靠测试卡。
 */
class I18nStructureTest {

    /** 找到 i18n 源文件所在目录（测试工作目录是模块目录）。 */
    private fun i18nDir(): File {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            val candidate = File(dir, "core/src/main/kotlin/vault/i18n/Strings.kt")
            if (candidate.isFile) return candidate.parentFile
            dir = dir.parentFile
        }
        throw AssertionError("找不到 i18n 目录，user.dir=${System.getProperty("user.dir")}")
    }

    /**
     * 从源码里抽出「key -> 文案」，分中英两份。
     *
     * 用解析源码而不是遍历 `StringKey.entries`，
     * 是因为要拿到**原始字面量**（含 `\n` 的转义形式），
     * 而 `of()` 返回的是已经处理过的字符串——那样就看不出 `\\n` 了。
     */
    private fun parse(objName: String): Map<String, String> {
        val src = File(i18nDir(), "Strings.kt").readText()
        val i0 = src.indexOf("object $objName")
        val i1 = if (objName == "ChineseStrings") {
            src.indexOf("object EnglishStrings")
        } else {
            src.length
        }
        val seg = src.substring(i0, i1)

        val result = mutableMapOf<String, String>()
        // 匹配 `StringKey.XXX -> "..."`（可能跨多行用 + 拼接）
        val rx = Regex(
            """StringKey\.([A-Z][A-Z0-9_]+)\s*->\s*((?:"(?:[^"\\]|\\.)*"\s*\+?\s*)+)""",
        )
        for (m in rx.findAll(seg)) {
            val key = m.groupValues[1]
            val body = m.groupValues[2]
            // 把所有字符串片段拼起来（保留转义原样）
            val parts = Regex(""""((?:[^"\\]|\\.)*)"""").findAll(body)
                .map { it.groupValues[1] }
                .toList()
            result[key] = parts.joinToString("")
        }
        return result
    }

    @Test
    fun `中英文的占位符数量必须一致`() {
        val zh = parse("ChineseStrings")
        val en = parse("EnglishStrings")

        val problems = mutableListOf<String>()
        for ((key, zhText) in zh) {
            val enText = en[key] ?: continue
            // 统计 %s / %d / %f 这类占位符（排除 %%）
            fun count(text: String): Int {
                var n = 0
                var i = 0
                while (i < text.length) {
                    if (text[i] == '%' && i + 1 < text.length) {
                        if (text[i + 1] == '%') {
                            i += 2
                            continue
                        }
                        // 跳过宽度/精度修饰，找到转换符
                        var j = i + 1
                        while (j < text.length && text[j] !in "sdfxXoeEgGcCbBhHn%") j++
                        if (j < text.length) n++
                        i = j + 1
                        continue
                    }
                    i++
                }
                return n
            }
            val a = count(zhText)
            val b = count(enText)
            if (a != b) {
                problems += "$key: 中文 $a 个占位符，英文 $b 个\n    zh=「$zhText」\n    en=「$enText」"
            }
        }
        assertTrue(
            problems.isEmpty(),
            "占位符数量不一致会让 String.format 在另一种语言下抛异常：\n" +
                problems.joinToString("\n"),
        )
    }

    @Test
    fun `文案里不能出现双反斜杠 n`() {
        // 源码里写成 "\\n"（两个字面反斜杠 + n）会导致界面显示 "\n" 而不换行。
        // 正确写法是 "\n"（一个反斜杠 + n）。
        val problems = mutableListOf<String>()
        for ((name, _) in listOf("ChineseStrings" to 0, "EnglishStrings" to 0)) {
            val map = parse(name)
            for ((key, text) in map) {
                // 在**原始字面量**里找「反斜杠 反斜杠 n」
                if (text.contains("\\\\n")) {
                    problems += "$name / $key: 发现双反斜杠 n"
                }
            }
        }
        assertTrue(
            problems.isEmpty(),
            "双反斜杠 \\\\n 会让界面显示字面的 \\n：\n" + problems.joinToString("\n"),
        )
    }

    @Test
    fun `字面量百分号必须写成两个`() {
        // 「50%」这种在 format 里会被当成格式符。必须写「50%%」。
        // 判据：单个 % 后面跟的不是合法转换符 → 有问题
        val problems = mutableListOf<String>()
        for (name in listOf("ChineseStrings", "EnglishStrings")) {
            for ((key, text) in parse(name)) {
                var i = 0
                while (i < text.length) {
                    if (text[i] == '%' && i + 1 < text.length) {
                        if (text[i + 1] == '%') {
                            i += 2
                            continue
                        }
                        var j = i + 1
                        while (j < text.length && text[j] !in "sdfxXoeEgGcCbBhHn%") j++
                        if (j >= text.length) {
                            problems += "$name / $key: 结尾孤立的 % —— 「$text」"
                        }
                        i = j + 1
                        continue
                    }
                    if (text[i] == '%') {
                        problems += "$name / $key: 结尾孤立的 % —— 「$text」"
                    }
                    i++
                }
            }
        }
        assertTrue(problems.isEmpty(), "字面量 % 必须写成 %%：\n" + problems.joinToString("\n"))
    }

    @Test
    fun `每个 key 的中英文都不能为空`() {
        val zh = parse("ChineseStrings")
        val en = parse("EnglishStrings")
        assertEquals(zh.size, en.size, "中英文条目数应该一致")
        for ((k, v) in zh) {
            assertTrue(v.isNotBlank(), "中文为空：$k")
        }
        for ((k, v) in en) {
            assertTrue(v.isNotBlank(), "English is blank: $k")
        }
    }
}

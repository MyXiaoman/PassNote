package vault.i18n

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StringsTest {

    // ------------------------------------------------------ 完整性

    @Test
    fun `中英文都有全部键的文案`() {
        // 这是 enum 方案的**核心价值**：漏翻译编译期就该失败。
        // 但 when 表达式在 Kotlin 里只有「覆盖所有分支」才会编译通过，
        // 所以这里补一条运行期检查，防止将来有人改成 else 分支。
        StringKey.entries.forEach { key ->
            val zh = ChineseStrings.of(key)
            val en = EnglishStrings.of(key)
            assertTrue(zh.isNotBlank(), "中文缺文案：$key")
            assertTrue(en.isNotBlank(), "English missing: $key")
        }
    }

    @Test
    fun `英文文案里没有残留的中文`() {
        val cjk = Regex("[\\u4e00-\\u9fff]")

        // 唯一允许中英混排的一条：语言选择器本身。
        // 它必须同时显示两种语言的写法，否则英文界面下
        // 用户不知道哪个选项是中文。
        val bilingual = setOf(StringKey.ST_LANGUAGE)

        StringKey.entries.forEach { key ->
            if (key in bilingual) return@forEach
            val en = EnglishStrings.of(key)
            // 作者名「黄小满」是**专有名词**，英文界面下也不翻译成
            // 拼音或别的写法——那是他的名字，不是可译的词。
            // 所以先把它剔除再检查有没有其他残留中文。
            val stripped = en.replace("黄小满", "")
            assertTrue(
                !cjk.containsMatchIn(stripped),
                "英文文案里混了中文：$key → 「$en」",
            )
        }
    }

    @Test
    fun `中文文案确实用的是中文`() {
        val cjk = Regex("[\\u4e00-\\u9fff]")
        // 少量键本来就用拉丁字母，中文界面里也不译
        val allowLatinOnly = setOf(
            StringKey.TAB_OTP,              // "OTP" 是通用缩写，不译
            StringKey.SETTINGS_SYNC_DESC,   // "WebDAV" 是协议名，不译
            StringKey.APP_NAME,             // "PassNote" 是产品名，不译
            StringKey.ABOUT_RELEASE,        // "V%s"，只有版本号，无汉字
            StringKey.ABOUT_GITHUB,         // "GitHub" 是品牌名，不译
        )
        StringKey.entries
            .filter { it !in allowLatinOnly }
            .forEach { key ->
                val zh = ChineseStrings.of(key)
                assertTrue(
                    cjk.containsMatchIn(zh),
                    "中文文案没有汉字：$key → 「$zh」",
                )
            }
    }

    // ------------------------------------------------------ 占位符

    @Test
    fun `带占位符的文案展开正确`() {
        assertEquals(
            "共 5 条",
            ChineseStrings.format(StringKey.LIST_COUNT, "5"),
        )
        assertEquals(
            "5 entries",
            EnglishStrings.format(StringKey.LIST_COUNT, "5"),
        )
    }

    @Test
    fun `多个占位符按顺序替换`() {
        val zh = ChineseStrings.format(StringKey.GENERATOR_STRENGTH, "20", "122")
        assertEquals("20 位 · 约 122 bit 熵", zh)
    }

    @Test
    fun `参数不足时保留占位符而不是崩溃`() {
        val r = ChineseStrings.format(StringKey.LIST_COUNT)   // 没给参数
        assertTrue(r.contains("%s"), "没给参数时该保留占位符，实际「$r」")
    }

    @Test
    fun `null 参数渲染成空串`() {
        val r = ChineseStrings.format(StringKey.LIST_COUNT, null)
        assertEquals("共  条", r)
    }

    // ------------------------------------------------------ 语言切换

    @Test
    fun `按语言取到对应实现`() {
        assertEquals(ChineseStrings, stringsFor(Language.ZH))
        assertEquals(EnglishStrings, stringsFor(Language.EN))
    }

    @Test
    fun `非法语言名退回中文`() {
        assertEquals(Language.ZH, Language.fromName(null))
        assertEquals(Language.ZH, Language.fromName(""))
        assertEquals(Language.ZH, Language.fromName("FR"))
        assertEquals(Language.EN, Language.fromName("EN"))
    }

    @Test
    fun `StringKey 的 fallback 是中文`() {
        // fallback 用于「还没有本地化环境」的兜底，应该是默认语言
        assertEquals(
            ChineseStrings.of(StringKey.APP_NAME),
            StringKey.APP_NAME.fallback,
        )
    }

    // ------------------------------------------------------ 一致性

    @Test
    fun `同一个键在两套语言里语义对应`() {
        // 抽查几条容易翻错的：
        // 1. LIST_COUNT 两边都该带占位符
        assertTrue(ChineseStrings.of(StringKey.LIST_COUNT).contains("%s"))
        assertTrue(EnglishStrings.of(StringKey.LIST_COUNT).contains("%s"))

        // 2. 警告类文案都该说明后果
        assertTrue(ChineseStrings.of(StringKey.UNLOCK_FORGOT_WARNING).isNotBlank())
        assertTrue(EnglishStrings.of(StringKey.UNLOCK_FORGOT_WARNING).isNotBlank())

        // 3. 导出警告两边都要提到「明文 / plaintext」
        assertTrue(ChineseStrings.of(StringKey.DATA_EXPORT_WARNING).contains("明文"))
        assertTrue(
            EnglishStrings.of(StringKey.DATA_EXPORT_WARNING).contains("plaintext"),
            "英文必须明确说是 plaintext——这是安全警告，不能含糊",
        )
    }

    @Test
    fun `键的数量是合理的`() {
        // 防止有人误删一堆键。数字变化时这个测试会提醒复核。
        assertTrue(
            StringKey.entries.size >= 100,
            "文案键只有 ${StringKey.entries.size} 个，可能被误删了",
        )
    }
}

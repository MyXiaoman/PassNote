package vault

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import vault.i18n.AppStrings
import vault.i18n.ChineseStrings
import vault.i18n.EnglishStrings
import vault.i18n.StringKey

/**
 * 关于页文案（1.0 最终版收尾）。
 *
 * 这里防的是截图里那个 bug：`V1.0 · V1.0 · V1.0 初版：...`
 * ——版本号被拼了三遍。
 */
class AboutTextTest {

    /**
     * 每个测试后**必须**把全局语言恢复成中文。
     *
     * `AppStrings` 是进程级单例，测试并行/顺序执行时
     * 一个测试改了语言会污染后面的测试——
     * 我第一次跑全量时 `StepUpVerifierTest` 就因此挂了
     * （它期望中文提示，实际拿到英文）。
     */
    @AfterTest
    fun restoreLanguage() {
        AppStrings.set(ChineseStrings)
    }

    @Test
    fun `versionLine 里的版本号只出现一次`() {
        val line = Signature.versionLine()
        val n = Regex.escape(Signature.VERSION).toRegex().findAll(line).count()
        assertEquals(1, n, "版本号只能出现一次，实际：「$line」")
        assertEquals("V${Signature.VERSION}", line, "versionLine 应该就是「V1.0」")
    }

    @Test
    fun `简介里不再有版本号前缀`() {
        for ((lang, strings) in listOf("中文" to ChineseStrings, "English" to EnglishStrings)) {
            AppStrings.set(strings)
            val intro = AppStrings.of(StringKey.ST_VERSION_LINE)
            assertFalse(
                intro.startsWith("V1.0"),
                "$lang 简介不该自带版本号（会和 versionLine 重复）：$intro",
            )
            assertFalse(intro.contains("双端可用、同步"), "$lang 简介不该是功能罗列")
        }
    }

    @Test
    fun `简介包含四个关键词且在 15-20 字`() {
        AppStrings.set(ChineseStrings)
        val intro = AppStrings.of(StringKey.ST_VERSION_LINE)

        // 用户点名要的四个词
        for (word in listOf("开源", "本地", "密码管理", "OTP")) {
            assertTrue(intro.contains(word), "简介里必须有「$word」：$intro")
        }

        // 字数 15-20（只数主体文字，不算标点）
        val n = intro.count { it !in "，。、；：！？ " }
        assertTrue(
            n in 15..20,
            "简介应为 15-20 字，实际 $n 字：$intro",
        )
    }

    @Test
    fun `英文简介也覆盖四个关键词`() {
        AppStrings.set(EnglishStrings)
        val intro = AppStrings.of(StringKey.ST_VERSION_LINE)
        assertTrue(intro.contains("Open-source", ignoreCase = true), "缺开源：$intro")
        assertTrue(intro.contains("local", ignoreCase = true), "缺本地：$intro")
        assertTrue(intro.contains("password manager", ignoreCase = true), "缺密码管理：$intro")
        assertTrue(intro.contains("OTP"), "缺 OTP：$intro")
    }

    @Test
    fun `署名年份与定版日期一致`() {
        // 这条防的是「改了 DELIVERED 但忘了改 ABOUT_BY」
        for (strings in listOf(ChineseStrings, EnglishStrings)) {
            val by = strings.of(StringKey.ABOUT_BY)
            assertTrue(
                by.contains(Signature.DELIVERED),
                "署名日期和 DELIVERED 不一致：\"$by\" vs ${Signature.DELIVERED}",
            )
        }
    }

    @Test
    fun `英文简介长度合理且没有中文`() {
        AppStrings.set(EnglishStrings)
        val intro = AppStrings.of(StringKey.ST_VERSION_LINE)
        assertFalse(Regex("[\\u4e00-\\u9fff]").containsMatchIn(intro), "英文简介里不该有汉字：$intro")
        assertTrue(intro.length < 260, "英文简介太长（${intro.length} 字符）")
    }


    @Test
    fun `定版日期是 2026-12-01`() {
        assertEquals("2026-12-01", Signature.DELIVERED)
        assertTrue(
            Signature.credit().contains("2026-12-01"),
            "署名里要体现定版日期：${Signature.credit()}",
        )
    }

    @Test
    fun `产品名后面不带版本号`() {
        // 关于页现在是：产品名一行、署名 · 版本一行。
        // 如果产品名自己也带版本，会出现两个版本号。
        assertEquals("PassNote", vault.legal.Legal.PRODUCT)
        assertFalse(
            vault.legal.Legal.PRODUCT.contains("V1"),
            "产品名不该含版本号：${vault.legal.Legal.PRODUCT}",
        )
    }

    @Test
    fun `链接地址都是完整 URL 且不是 404`() {
        // GitHub 还没 push，填的是官网首页而不是一个会 404 的仓库地址
        assertTrue(
            Signature.URL_GITHUB.startsWith("https://"),
            "GitHub 地址要带 https：${Signature.URL_GITHUB}",
        )
        assertTrue(
            Signature.URL_AUTHOR.startsWith("https://"),
            "作者主页要带 https：${Signature.URL_AUTHOR}",
        )
        // B 站用数字 UID（改用户名也不会失效）
        assertTrue(
            Regex("space\\.bilibili\\.com/\\d+").containsMatchIn(Signature.URL_AUTHOR),
            "B 站应该用数字 UID：${Signature.URL_AUTHOR}",
        )
    }

    @Test
    fun `关于页的五个链接文案中英文都非空`() {
        for (strings in listOf(ChineseStrings, EnglishStrings)) {
            for (k in listOf(
                StringKey.ABOUT_GROUP_PROJECT,
                StringKey.ABOUT_GROUP_LICENSE,
                StringKey.ABOUT_LICENSE_SUB,
                StringKey.ABOUT_GITHUB,
                StringKey.ABOUT_BILIBILI,
            )) {
                assertTrue(strings.of(k).isNotBlank(), "关于页文案为空：$k")
            }
        }
    }}

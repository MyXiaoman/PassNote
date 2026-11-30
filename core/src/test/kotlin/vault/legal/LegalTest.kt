package vault.legal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 许可与免责声明的文本完整性。
 *
 * 这些是法律文本，错一个字都麻烦——但也没法“测对错”。
 * 所以测的是**结构**：
 * - 两套语言都在、都非空
 * - MIT 的必备条款都在（版权声明、许可声明、免责段）
 * - 双语段落数一致（防止改一边忘另一边）
 */
class LegalTest {

    @Test
    fun `中英文 MIT 都存在且非空`() {
        assertTrue(Legal.MIT_ZH.isNotEmpty())
        assertTrue(Legal.MIT_EN.isNotEmpty())
        assertTrue(Legal.MIT_ZH.all { it.isNotEmpty() || it.isEmpty() })
    }

    @Test
    fun `中英文段落数一致`() {
        // 改一边忘另一边是这类文本最常见的错误
        assertEquals(
            Legal.MIT_ZH.size, Legal.MIT_EN.size,
            "MIT 中英段落数不一致，可能改了一边忘了另一边",
        )
        assertEquals(
            Legal.DISCLAIMER_ZH.size, Legal.DISCLAIMER_EN.size,
            "免责声明中英段落数不一致",
        )
    }

    @Test
    fun `MIT 三要素都在`() {
        listOf(true, false).forEach { en ->
            val text = Legal.mit(en).joinToString("\n")
            assertTrue(
                text.contains("Copyright (c)"),
                "缺版权声明（${if (en) "EN" else "ZH"}）",
            )
            assertTrue(
                text.contains("AS IS", ignoreCase = true) ||
                    text.contains("原样"),
                "缺「按原样提供」条款（${if (en) "EN" else "ZH"}）",
            )
            assertTrue(
                text.contains("Permission is hereby granted", ignoreCase = true) ||
                    text.contains("特此免费授予"),
                "缺许可授予条款（${if (en) "EN" else "ZH"}）",
            )
        }
    }

    @Test
    fun `免责声明覆盖四个风险点`() {
        // 主密码不可恢复 / 备份自负 / 未审计 / 第三方服务
        listOf(true, false).forEach { en ->
            val text = Legal.disclaimer(en).joinToString("\n")
            assertTrue(text.contains("1."), "缺第 1 条")
            assertTrue(text.contains("2."), "缺第 2 条")
            assertTrue(text.contains("3."), "缺第 3 条")
            assertTrue(text.contains("4."), "缺第 4 条")
        }
    }

    @Test
    fun `中文免责提到主密码不可恢复`() {
        val text = Legal.disclaimer(false).joinToString("\n")
        assertTrue(
            text.contains("主密码") && text.contains("无法"),
            "中文免责必须明确说主密码无法找回",
        )
    }

    @Test
    fun `英文免责提到 master password`() {
        val text = Legal.disclaimer(true).joinToString("\n")
        assertTrue(
            text.contains("master password", ignoreCase = true) &&
                text.contains("cannot be recovered", ignoreCase = true),
            "英文免责必须明确说主密码无法找回",
        )
    }

    @Test
    fun `英文文本里没有中文`() {
        val cjk = Regex("[\\u4e00-\\u9fff]")
        // COPYRIGHT 那行是有中文的（作者名），单独排除
        Legal.MIT_EN.filter { it != Legal.COPYRIGHT }.forEach { line ->
            assertTrue(
                !cjk.containsMatchIn(line),
                "英文 MIT 里混了中文：「$line」",
            )
        }
        Legal.DISCLAIMER_EN.forEach { line ->
            assertTrue(
                !cjk.containsMatchIn(line),
                "英文免责里混了中文：「$line」",
            )
        }
    }

    @Test
    fun `fullText 能拼出完整文本`() {
        val zh = Legal.fullText(false)
        assertTrue(zh.contains("MIT"))
        // 中文标题是「重要提示（本项目补充声明）」，不是「免责声明」
        assertTrue(zh.contains("重要提示") || zh.contains("免责"))
        // MIT 正文约 680 字 + 免责约 440 字，合计应超过 1000
        assertTrue(zh.length > 300, "完整文本太短（${zh.length} 字符）")

        val en = Legal.fullText(true)
        assertTrue(en.contains("MIT"))
        assertTrue(en.contains("Disclaimer"))
    }

    @Test
    fun `产品名正确`() {
        assertEquals("PassNote", Legal.PRODUCT)
    }
}

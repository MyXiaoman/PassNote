package vault.edit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 密码生成器。
 */
class PasswordGeneratorTest {

    @Test
    fun `默认长度 20`() {
        assertEquals(20, PasswordGenerator.generate().length)
    }

    @Test
    fun `指定长度生效`() {
        for (len in listOf(4, 8, 16, 32, 64, 128)) {
            assertEquals(len, PasswordGenerator.generate(PasswordGenerator.Options(length = len)).length)
        }
    }

    @Test
    fun `只数字模式只产生数字`() {
        val pw = PasswordGenerator.generate(
            PasswordGenerator.Options(
                length = 50, useLower = false, useUpper = false,
                useDigits = true, useSymbols = false, requireEachClass = false,
            )
        )
        assertTrue(pw.all { it.isDigit() }, "应只含数字，实际：$pw")
    }

    @Test
    fun `每类至少出现一次`() {
        repeat(20) {
            val pw = PasswordGenerator.generate(
                PasswordGenerator.Options(length = 12, requireEachClass = true)
            )
            assertTrue(pw.any { it.isLowerCase() }, "缺小写：$pw")
            assertTrue(pw.any { it.isUpperCase() }, "缺大写：$pw")
            assertTrue(pw.any { it.isDigit() }, "缺数字：$pw")
            assertTrue(pw.any { !it.isLetterOrDigit() }, "缺符号：$pw")
        }
    }

    @Test
    fun `不要求每类时可能出现单一类别`() {
        // 只选数字，长度 1，必然全是数字
        val pw = PasswordGenerator.generate(
            PasswordGenerator.Options(
                length = 1, useLower = false, useUpper = false,
                useDigits = true, useSymbols = false, requireEachClass = false,
            )
        )
        assertTrue(pw[0].isDigit())
    }

    @Test
    fun `排除易混淆字符`() {
        repeat(50) {
            val pw = PasswordGenerator.generate(
                PasswordGenerator.Options(length = 40, avoidAmbiguous = true)
            )
            for (bad in listOf('l', 'I', '1', '0', 'O', 'o')) {
                assertTrue(bad !in pw, "不该出现易混淆字符 '$bad'，实际：$pw")
            }
        }
    }

    @Test
    fun `不排除时应能看到易混淆字符`() {
        // 大量生成，总该出现 0 或 1（概率上几乎必然）
        val all = (1..200).map {
            PasswordGenerator.generate(
                PasswordGenerator.Options(length = 40, avoidAmbiguous = false)
            )
        }.joinToString("")
        assertTrue(all.any { it == '0' } || all.any { it == '1' } || all.any { it == 'O' })
    }

    @Test
    fun `连续生成一万次无重复`() {
        val seen = HashSet<String>(16384)
        repeat(10_000) {
            val pw = PasswordGenerator.generate(PasswordGenerator.Options(length = 16))
            if (!seen.add(pw)) throw AssertionError("第 ${it + 1} 次出现重复密码：$pw")
        }
        assertEquals(10_000, seen.size)
    }

    @Test
    fun `同一配置两次生成不同`() {
        val opts = PasswordGenerator.Options(length = 24)
        val a = PasswordGenerator.generate(opts)
        val b = PasswordGenerator.generate(opts)
        assertTrue(a != b)
    }

    @Test
    fun `长度越界被拒绝`() {
        assertFailsWith<IllegalArgumentException> { PasswordGenerator.Options(length = 0) }
        assertFailsWith<IllegalArgumentException> { PasswordGenerator.Options(length = 1025) }
    }

    @Test
    fun `不允许一种类别都不选`() {
        assertFailsWith<IllegalArgumentException> {
            PasswordGenerator.Options(
                useLower = false, useUpper = false,
                useDigits = false, useSymbols = false,
            )
        }
    }

    @Test
    fun `长度不足以容纳所有类别时拒绝`() {
        assertFailsWith<IllegalArgumentException> {
            PasswordGenerator.generate(
                PasswordGenerator.Options(length = 3, requireEachClass = true)
            )
        }
    }

    @Test
    fun `字符分布大致均匀`() {
        // 用「只数字」模式，长度 1000，看每个数字出现次数是否接近均值
        val pw = PasswordGenerator.generate(
            PasswordGenerator.Options(
                length = 1000, useLower = false, useUpper = false,
                useDigits = true, useSymbols = false,
                avoidAmbiguous = false, requireEachClass = false,
            )
        )
        val counts = pw.groupingBy { it }.eachCount()
        val expected = pw.length / 10.0
        for (d in '0'..'9') {
            val c = counts[d] ?: 0
            // 允许 ±40% 偏差（统计波动足够容纳）
            assertTrue(
                c > expected * 0.6 && c < expected * 1.4,
                "数字 '$d' 出现 $c 次，期望约 $expected"
            )
        }
    }

    @Test
    fun `熵估算合理`() {
        val opts = PasswordGenerator.Options(length = 20)
        val bits = PasswordGenerator.entropyBits(opts)
        // 字符集约 70 个，20 位 → 约 122 bit
        assertTrue(bits > 100, "熵应大于 100 bit，实际 $bits")
        assertTrue(bits < 160, "熵不该超过 160 bit，实际 $bits")
    }

    @Test
    fun `长密码熵更高`() {
        val a = PasswordGenerator.entropyBits(PasswordGenerator.Options(length = 12))
        val b = PasswordGenerator.entropyBits(PasswordGenerator.Options(length = 24))
        assertTrue(b > a)
    }
}

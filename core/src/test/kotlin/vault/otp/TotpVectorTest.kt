package vault.otp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * RFC 6238 附录 B 标准测试向量。
 *
 * 这是规格里点名的硬性验收：**六个时间点全部对上**才算 TOTP 实现正确。
 *
 * 附录 B 用的密钥是 ASCII "12345678901234567890"，
 * 转成 Base32 是 "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"。
 * SHA256 / SHA512 用的是同一串密钥的重复扩展。
 */
class TotpVectorTest {

    /** RFC 6238 的种子：ASCII "12345678901234567890"（20 字节）。 */
    private val seed = "12345678901234567890".toByteArray(Charsets.US_ASCII)

    private fun seedBase32(): String = encodeBase32ForTest(seed)

    private fun seed32(): ByteArray = ByteArray(32) { seed[it % seed.size] }
    private fun seed64(): ByteArray = ByteArray(64) { seed[it % seed.size] }

    /** 测试用最小 Base32 编码（仅用于构造测试向量，生产代码不需要编码）。 */
    private fun encodeBase32ForTest(data: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val sb = StringBuilder()
        var buffer = 0
        var bits = 0
        for (b in data) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                sb.append(alphabet[(buffer shr bits) and 0x1F])
            }
        }
        if (bits > 0) {
            sb.append(alphabet[(buffer shl (5 - bits)) and 0x1F])
        }
        return sb.toString()
    }

    @Test
    fun `Base32 测试用编码器自检`() {
        // "12345678901234567890" 的 Base32 是 GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ
        assertEquals(
            "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ",
            encodeBase32ForTest(seed)
        )
        // 反向验证：我们自己写的解码器要能解回来
        val decoded = Base32.decode("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
        assertEquals("12345678901234567890", String(decoded.bytes, Charsets.US_ASCII))
    }

    // ---------------------------------------------------- RFC 6238 附录 B

    /**
     * SHA1 六个测试点（附录 B 表格）。
     *
     * 时间戳 → 期望 8 位验证码
     */
    @Test
    fun `RFC 6238 SHA1 六个标准向量`() {
        val cases = listOf(
            59L to "94287082",
            1111111109L to "07081804",
            1111111111L to "14050471",
            1234567890L to "89005924",
            2000000000L to "69279037",
            20000000000L to "65353130",
        )

        for ((t, expected) in cases) {
            val actual = Totp.hotp(seed, t / 30, "SHA1", 8)
            assertEquals(expected, actual, "时间点 $t 的 SHA1 验证码不符")
        }
    }

    @Test
    fun `RFC 6238 SHA256 六个标准向量`() {
        val cases = listOf(
            59L to "46119246",
            1111111109L to "68084774",
            1111111111L to "67062674",
            1234567890L to "91819424",
            2000000000L to "90698825",
            20000000000L to "77737706",
        )

        for ((t, expected) in cases) {
            val actual = Totp.hotp(seed32(), t / 30, "SHA256", 8)
            assertEquals(expected, actual, "时间点 $t 的 SHA256 验证码不符")
        }
    }

    @Test
    fun `RFC 6238 SHA512 六个标准向量`() {
        val cases = listOf(
            59L to "90693936",
            1111111109L to "25091201",
            1111111111L to "99943326",
            1234567890L to "93441116",
            2000000000L to "38618901",
            20000000000L to "47863826",
        )

        for ((t, expected) in cases) {
            val actual = Totp.hotp(seed64(), t / 30, "SHA512", 8)
            assertEquals(expected, actual, "时间点 $t 的 SHA512 验证码不符")
        }
    }

    // ---------------------------------------------------- 通过完整入口验证

    @Test
    fun `通过 generate 入口走一遍 SHA1 向量`() {
        val b32 = seedBase32()
        val cases = listOf(
            59L to "94287082",
            1111111109L to "07081804",
            1234567890L to "89005924",
            20000000000L to "65353130",
        )
        for ((t, expected) in cases) {
            val actual = Totp.generate(
                b32, t, algorithm = "SHA1", digits = 8, period = 30,
            )
            assertEquals(expected, actual, "generate 入口在 $t 处不符")
        }
    }

    @Test
    fun `六位模式取八位结果的后六位`() {
        // TOTP 的 6 位是 modulo 10^6，等价于 8 位结果 mod 10^6
        val b32 = seedBase32()
        val eight = Totp.generate(b32, 59, "SHA1", 8, 30)
        val six = Totp.generate(b32, 59, "SHA1", 6, 30)
        assertEquals("287082", six)
        assertEquals(eight.takeLast(6), six)
    }

    // ---------------------------------------------------- 时间步与边界

    @Test
    fun `同一周期内验证码不变`() {
        val b32 = seedBase32()
        val base = Totp.generate(b32, 59)
        // 59 秒在周期 1（30..59）里，周期内都该一样
        for (t in 30L..59L) {
            assertEquals(base, Totp.generate(b32, t), "周期内 $t 秒不该变")
        }
    }

    @Test
    fun `跨周期验证码改变`() {
        val b32 = seedBase32()
        val a = Totp.generate(b32, 59)
        val b = Totp.generate(b32, 60)
        assertTrue(a != b, "跨周期应该换码")
    }

    @Test
    fun `剩余秒数计算`() {
        assertEquals(30, Totp.secondsRemaining(0, 30))
        assertEquals(1, Totp.secondsRemaining(29, 30))
        assertEquals(30, Totp.secondsRemaining(30, 30))
        assertEquals(1, Totp.secondsRemaining(59, 30))
        assertEquals(60, Totp.secondsRemaining(0, 60))
        assertEquals(1, Totp.secondsRemaining(59, 60))
    }

    @Test
    fun `已过秒数计算`() {
        assertEquals(0, Totp.secondsElapsed(0, 30))
        assertEquals(29, Totp.secondsElapsed(29, 30))
        assertEquals(0, Totp.secondsElapsed(30, 30))
        assertEquals(29, Totp.secondsElapsed(59, 30))
    }

    // ---------------------------------------------------- 参数校验

    @Test
    fun `不支持的算法被拒绝`() {
        assertFailsWith<IllegalArgumentException> {
            Totp.hotp(seed, 1, "MD5", 6)
        }
    }

    @Test
    fun `位数只能是 6 或 8`() {
        assertFailsWith<IllegalArgumentException> { Totp.hotp(seed, 1, "SHA1", 7) }
        assertFailsWith<IllegalArgumentException> { Totp.hotp(seed, 1, "SHA1", 5) }
    }

    @Test
    fun `空密钥被拒绝`() {
        assertFailsWith<IllegalArgumentException> { Totp.hotp(ByteArray(0), 1) }
    }

    // ---------------------------------------------------- 校验（带容差）

    @Test
    fun `校验当前周期通过`() {
        val b32 = seedBase32()
        val code = Totp.generate(b32, 1000, "SHA1", 6, 30)
        assertTrue(Totp.verify(b32, code, 1000, "SHA1", 6, 30))
    }

    @Test
    fun `校验上一个周期也通过（容差一周期）`() {
        val b32 = seedBase32()
        // 59 秒的码，在 60 秒时校验应该仍然通过
        val code = Totp.generate(b32, 59, "SHA1", 6, 30)
        assertTrue(
            Totp.verify(b32, code, 60, "SHA1", 6, 30, windowSteps = 1),
            "刚过期的码应该还认，否则用户明明输对了却报错"
        )
    }

    @Test
    fun `校验下一个周期也通过`() {
        val b32 = seedBase32()
        val code = Totp.generate(b32, 60, "SHA1", 6, 30)
        assertTrue(Totp.verify(b32, code, 59, "SHA1", 6, 30, windowSteps = 1))
    }

    @Test
    fun `差太远不通过`() {
        val b32 = seedBase32()
        val code = Totp.generate(b32, 100, "SHA1", 6, 30)
        assertFalse(Totp.verify(b32, code, 100 + 30 * 5, "SHA1", 6, 30, windowSteps = 1))
    }

    @Test
    fun `错误验证码不通过`() {
        val b32 = seedBase32()
        assertFalse(Totp.verify(b32, "000000", 1000, "SHA1", 6, 30))
    }

    @Test
    fun `非数字输入不通过`() {
        val b32 = seedBase32()
        assertFalse(Totp.verify(b32, "abcdef", 1000, "SHA1", 6, 30))
        assertFalse(Totp.verify(b32, "12 34 56", 1000, "SHA1", 6, 30))
    }

    @Test
    fun `长度不符不通过`() {
        val b32 = seedBase32()
        assertFalse(Totp.verify(b32, "123", 1000, "SHA1", 6, 30))
        assertFalse(Totp.verify(b32, "1234567", 1000, "SHA1", 6, 30))
    }
}

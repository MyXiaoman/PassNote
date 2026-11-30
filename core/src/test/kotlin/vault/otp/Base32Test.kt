package vault.otp

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Base32 解码的容错与严格性。
 *
 * 重点：**非法字符必须报错，不能静默跳过**。
 * 静默跳过的后果是生成一个看起来正常、实际解不开的密钥——
 * 用户导入成功、保存成功，然后每次验证码都是错的，根本查不出原因。
 */
class Base32Test {

    @Test
    fun `标准解码`() {
        // "12345678901234567890" 的 Base32
        val r = Base32.decode("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
        assertEquals("12345678901234567890", String(r.bytes, Charsets.US_ASCII))
    }

    @Test
    fun `小写也要能解`() {
        val upper = Base32.decode("JBSWY3DPEHPK3PXP")
        val lower = Base32.decode("jbswy3dpehpk3pxp")
        assertContentEquals(upper.bytes, lower.bytes, "大小写不该影响结果")
    }

    @Test
    fun `带空格能解`() {
        val withSpaces = Base32.decode("JBSW Y3DP EHPK 3PXP")
        val without = Base32.decode("JBSWY3DPEHPK3PXP")
        assertContentEquals(without.bytes, withSpaces.bytes, "空格应被忽略")
    }

    @Test
    fun `带连字符能解`() {
        val r = Base32.decode("JBSW-Y3DP-EHPK-3PXP")
        assertContentEquals(Base32.decode("JBSWY3DPEHPK3PXP").bytes, r.bytes)
    }

    @Test
    fun `带换行和制表符能解`() {
        val r = Base32.decode("JBSW\nY3DP\r\nEHPK\t3PXP")
        assertContentEquals(Base32.decode("JBSWY3DPEHPK3PXP").bytes, r.bytes)
    }

    @Test
    fun `尾部填充能解`() {
        val r = Base32.decode("JBSWY3DPEHPK3PXP====")
        assertContentEquals(Base32.decode("JBSWY3DPEHPK3PXP").bytes, r.bytes)
    }

    @Test
    fun `规范化字符串是大写无空白无填充`() {
        val r = Base32.decode("jbsw y3dp ehpk 3pxp====")
        assertEquals("JBSWY3DPEHPK3PXP", r.normalized)
    }

    @Test
    fun `非法字符必须报错 不能静默跳过`() {
        // '0' 和 '1' 不在 Base32 字母表里（用的是 2-7），
        // 这正是用户最容易手误输入的两个
        assertFailsWith<IllegalArgumentException>("含 '0' 应报错") {
            Base32.decode("JBSWY3DPEHPK3PX0")
        }
        assertFailsWith<IllegalArgumentException>("含 '1' 应报错") {
            Base32.decode("JBSWY3DPEHPK3PX1")
        }
        assertFailsWith<IllegalArgumentException>("含 '8' 应报错") {
            Base32.decode("JBSWY3DPEHPK3PX8")
        }
        assertFailsWith<IllegalArgumentException>("含 '9' 应报错") {
            Base32.decode("JBSWY3DPEHPK3PX9")
        }
    }

    @Test
    fun `报错信息要指明是哪个字符`() {
        try {
            Base32.decode("JBSW0Y3D")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("0"), "错误信息应指出问题字符：${e.message}")
        }
    }

    @Test
    fun `空字符串报错`() {
        assertFailsWith<IllegalArgumentException> { Base32.decode("") }
        assertFailsWith<IllegalArgumentException> { Base32.decode("   ") }
    }

    @Test
    fun `残缺长度报错`() {
        // 余数 1、3、6 是不合法的 Base32 长度
        assertFailsWith<IllegalArgumentException>("长度 1（余数 1）应报错") {
            Base32.decode("J")
        }
        assertFailsWith<IllegalArgumentException>("长度 9（余数 1）应报错") {
            Base32.decode("JBSWY3DPE")
        }
    }

    @Test
    fun `合法长度都能解`() {
        // 余数 0,2,4,5,7 都是合法的
        for (len in listOf(2, 4, 5, 7, 8, 10, 16, 32)) {
            val s = "J".repeat(len)
            runCatching { Base32.decode(s) }.getOrElse {
                throw AssertionError("长度 $len 应该合法，却报错：${it.message}")
            }
        }
    }

    @Test
    fun `isValid 判断正确`() {
        assertTrue(Base32.isValid("JBSWY3DPEHPK3PXP"))
        assertTrue(Base32.isValid("jbsw y3dp ehpk 3pxp"))
        assertFalse(Base32.isValid("JBSWY3DPEHPK3PX0"))
        assertFalse(Base32.isValid(""))
    }

    @Test
    fun `常见真实密钥都能解`() {
        // 这些都是实际站点给出的标准示例密钥
        val samples = listOf(
            "JBSWY3DPEHPK3PXP",
            "GEZDGNBVGY3TQOJQ",
            "MFRGGZDFMZTWQ2LK",
            "ONSWG4TFOQ======",
        )
        for (s in samples) {
            val r = runCatching { Base32.decode(s) }
            assertTrue(r.isSuccess, "标准密钥 '$s' 应该能解：${r.exceptionOrNull()?.message}")
        }
    }
}

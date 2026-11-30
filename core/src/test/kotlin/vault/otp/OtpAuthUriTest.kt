package vault.otp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * otpauth:// URI 解析。
 *
 * 各家站点生成的 URI 细节不一，解析必须宽容；
 * 但宽容不等于瞎猜——解不出来要报错，不能给个「看起来成功」的结果。
 */
class OtpAuthUriTest {

    @Test
    fun `标准 Google 风格 URI`() {
        val p = OtpAuthUri.parse(
            "otpauth://totp/GitHub:me@example.com?secret=JBSWY3DPEHPK3PXP&issuer=GitHub"
        )
        assertEquals("GitHub", p.issuer)
        assertEquals("me@example.com", p.account)
        assertEquals("JBSWY3DPEHPK3PXP", p.secret)
        assertEquals("SHA1", p.algorithm)
        assertEquals(6, p.digits)
        assertEquals(30, p.period)
    }

    @Test
    fun `不带 issuer 参数时从 label 取`() {
        val p = OtpAuthUri.parse(
            "otpauth://totp/Google:me@gmail.com?secret=JBSWY3DPEHPK3PXP"
        )
        assertEquals("Google", p.issuer)
        assertEquals("me@gmail.com", p.account)
    }

    @Test
    fun `issuer 参数优先于 label 前缀`() {
        val p = OtpAuthUri.parse(
            "otpauth://totp/OldName:me@example.com?secret=JBSWY3DPEHPK3PXP&issuer=NewName"
        )
        assertEquals("NewName", p.issuer, "query 里的 issuer 更明确，应优先")
    }

    @Test
    fun `label 没有冒号时 issuer 必须来自 query`() {
        val p = OtpAuthUri.parse(
            "otpauth://totp/me@example.com?secret=JBSWY3DPEHPK3PXP&issuer=GitHub"
        )
        assertEquals("GitHub", p.issuer)
        assertEquals("me@example.com", p.account)
    }

    @Test
    fun `label 无冒号且无 issuer 参数时报错`() {
        assertFailsWith<IllegalArgumentException> {
            OtpAuthUri.parse("otpauth://totp/me@example.com?secret=JBSWY3DPEHPK3PXP")
        }
    }

    @Test
    fun `参数顺序不影响解析`() {
        val a = OtpAuthUri.parse(
            "otpauth://totp/GitHub:me@x.com?secret=JBSWY3DPEHPK3PXP&issuer=GitHub&digits=8"
        )
        val b = OtpAuthUri.parse(
            "otpauth://totp/GitHub:me@x.com?digits=8&issuer=GitHub&secret=JBSWY3DPEHPK3PXP"
        )
        assertEquals(a, b)
    }

    @Test
    fun `参数名大小写不敏感`() {
        val p = OtpAuthUri.parse(
            "otpauth://totp/GitHub:me@x.com?SECRET=JBSWY3DPEHPK3PXP&ISSUER=GitHub&DIGITS=8"
        )
        assertEquals("JBSWY3DPEHPK3PXP", p.secret)
        assertEquals(8, p.digits)
    }

    @Test
    fun `支持 SHA256 和 8 位和 60 秒`() {
        val p = OtpAuthUri.parse(
            "otpauth://totp/X:y?secret=JBSWY3DPEHPK3PXP&issuer=X&algorithm=SHA256&digits=8&period=60"
        )
        assertEquals("SHA256", p.algorithm)
        assertEquals(8, p.digits)
        assertEquals(60, p.period)
    }

    @Test
    fun `算法名小写也能接受`() {
        val p = OtpAuthUri.parse(
            "otpauth://totp/X:y?secret=JBSWY3DPEHPK3PXP&issuer=X&algorithm=sha256"
        )
        assertEquals("SHA256", p.algorithm)
    }

    @Test
    fun `URL 编码的 label 能正确解码`() {
        val p = OtpAuthUri.parse(
            "otpauth://totp/My%20Site:me%40example.com?secret=JBSWY3DPEHPK3PXP&issuer=My%20Site"
        )
        assertEquals("My Site", p.issuer)
        assertEquals("me@example.com", p.account, "%40 应解成 @")
    }

    @Test
    fun `label 里的加号不被当成空格`() {
        // java.net.URLDecoder 会把 + 解成空格，但 otpauth 里 + 是字面字符
        val p = OtpAuthUri.parse(
            "otpauth://totp/X:a+b?secret=JBSWY3DPEHPK3PXP&issuer=X"
        )
        assertEquals("a+b", p.account, "+ 应保持原样")
    }

    @Test
    fun `密钥大小写和空格都能处理`() {
        val p = OtpAuthUri.parse(
            "otpauth://totp/X:y?secret=jbsw y3dp ehpk 3pxp&issuer=X"
        )
        assertEquals("JBSWY3DPEHPK3PXP", p.secret, "应规范化成大写无空格")
    }

    @Test
    fun `不是 otpauth 开头要报错`() {
        assertFailsWith<IllegalArgumentException> { OtpAuthUri.parse("https://example.com") }
        assertFailsWith<IllegalArgumentException> { OtpAuthUri.parse("随便一段文字") }
    }

    @Test
    fun `hotp 类型不支持`() {
        assertFailsWith<IllegalArgumentException> {
            OtpAuthUri.parse("otpauth://hotp/X:y?secret=JBSWY3DPEHPK3PXP&issuer=X&counter=1")
        }
    }

    @Test
    fun `缺 secret 要报错`() {
        assertFailsWith<IllegalArgumentException> {
            OtpAuthUri.parse("otpauth://totp/X:y?issuer=X")
        }
    }

    @Test
    fun `secret 非法要报错`() {
        assertFailsWith<IllegalArgumentException> {
            OtpAuthUri.parse("otpauth://totp/X:y?secret=INVALID!@#&issuer=X")
        }
    }

    @Test
    fun `算法不支持要报错`() {
        assertFailsWith<IllegalArgumentException> {
            OtpAuthUri.parse("otpauth://totp/X:y?secret=JBSWY3DPEHPK3PXP&issuer=X&algorithm=MD5")
        }
    }

    @Test
    fun `位数非法要报错`() {
        assertFailsWith<IllegalArgumentException> {
            OtpAuthUri.parse("otpauth://totp/X:y?secret=JBSWY3DPEHPK3PXP&issuer=X&digits=7")
        }
    }

    @Test
    fun `周期非法要报错`() {
        assertFailsWith<IllegalArgumentException> {
            OtpAuthUri.parse("otpauth://totp/X:y?secret=JBSWY3DPEHPK3PXP&issuer=X&period=0")
        }
        assertFailsWith<IllegalArgumentException> {
            OtpAuthUri.parse("otpauth://totp/X:y?secret=JBSWY3DPEHPK3PXP&issuer=X&period=9999")
        }
    }

    @Test
    fun `parseOrNull 失败时返回 null 不抛异常`() {
        assertNull(OtpAuthUri.parseOrNull("不是URI"))
        assertNull(OtpAuthUri.parseOrNull("otpauth://totp/X:y"))
        assertNotNull(OtpAuthUri.parseOrNull(
            "otpauth://totp/X:y?secret=JBSWY3DPEHPK3PXP&issuer=X"
        ))
    }

    // ---------------------------------------------------- 往返

    @Test
    fun `build 与 parse 往返一致`() {
        val uri = OtpAuthUri.build(
            issuer = "GitHub",
            account = "me@example.com",
            secretBase32 = "JBSWY3DPEHPK3PXP",
            algorithm = "SHA256",
            digits = 8,
            period = 60,
        )
        val p = OtpAuthUri.parse(uri)
        assertEquals("GitHub", p.issuer)
        assertEquals("me@example.com", p.account)
        assertEquals("JBSWY3DPEHPK3PXP", p.secret)
        assertEquals("SHA256", p.algorithm)
        assertEquals(8, p.digits)
        assertEquals(60, p.period)
    }

    @Test
    fun `build 默认参数时不写多余 query`() {
        val uri = OtpAuthUri.build("X", "y", "JBSWY3DPEHPK3PXP")
        assertTrue("algorithm" !in uri, "默认算法不该写进 URI")
        assertTrue("digits" !in uri)
        assertTrue("period" !in uri)
    }

    @Test
    fun `生成的验证码与手写参数一致`() {
        val uri = "otpauth://totp/X:y?secret=JBSWY3DPEHPK3PXP&issuer=X&digits=8&period=60"
        val p = OtpAuthUri.parse(uri)
        val fromUri = Totp.generate(p.secret, 1700000000, p.algorithm, p.digits, p.period)
        val direct = Totp.generate("JBSWY3DPEHPK3PXP", 1700000000, "SHA1", 8, 60)
        assertEquals(direct, fromUri)
    }


    // ---------------------------------------------------- 中文（回归）

    @Test
    fun `中文 issuer 和 account 能正确往返`() {
        // 这条防的是「每个 %XX 当成一个字符」的旧解码逻辑：
        // 中文在 UTF-8 里是 3 字节，编码成 %E4%B8%AD，
        // 旧代码会解成三个 Latin-1 字符 → 变成乱码「ä¸­」。
        //
        // 原来的往返测试只用了 "GitHub" / "me@example.com" 这种纯 ASCII，
        // 正好绕开了这个 bug。
        val uri = OtpAuthUri.build(
            issuer = "谷歌",
            account = "me@example.com",
            secretBase32 = "JBSWY3DPEHPK3PXP",
        )
        val p = OtpAuthUri.parse(uri)
        assertEquals("谷歌", p.issuer, "中文 issuer 往返后不该变乱码。URI=$uri")
        assertEquals("me@example.com", p.account)
    }

    @Test
    fun `中文 account 能正确往返`() {
        val uri = OtpAuthUri.build(
            issuer = "GitHub",
            account = "张三@example.com",
            secretBase32 = "JBSWY3DPEHPK3PXP",
        )
        val p = OtpAuthUri.parse(uri)
        assertEquals("张三@example.com", p.account, "中文 account 往返后不该变乱码。URI=$uri")
    }

    @Test
    fun `issuer 里带冒号不会切错`() {
        // otpauth 规范里 label 是 `issuer:account`，冒号是分隔符。
        // 如果 issuer 自己有冒号而不编码，parse 时 indexOf(':') 会切在错位置。
        val uri = OtpAuthUri.build(
            issuer = "公司:内部",
            account = "me@example.com",
            secretBase32 = "JBSWY3DPEHPK3PXP",
        )
        val p = OtpAuthUri.parse(uri)
        assertEquals("公司:内部", p.issuer, "issuer 自带冒号应被编码，不该在解析时错切。URI=$uri")
        assertEquals("me@example.com", p.account)
    }

    @Test
    fun `中文不被原样写进 URI`() {
        // isLetterOrDigit() 对中文也返回 true，
        // 旧代码会把中文原样写进 URI 而不编码。
        val uri = OtpAuthUri.build(
            issuer = "谷歌",
            account = "账号",
            secretBase32 = "JBSWY3DPEHPK3PXP",
        )
        assertTrue(
            uri.all { it.code < 128 },
            "URI 里不该出现非 ASCII 字符。实际：$uri",
        )
    }}

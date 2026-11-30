package vault.otp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 二维码解码 + 内容归类。
 *
 * 这里不测「真的解一张图」——那需要真实二维码图片文件，
 * 而且 ZXing 自己的解码正确性不该由我们来证明。
 *
 * 测的是**我们的那一层**：
 * - 像素参数校验
 * - 解不出二维码时的分类
 * - 内容归类的判断标准（尤其是 Base32 密钥的误判风险）
 */
class QrDecoderTest {

    // ------------------------------------------------------ 参数校验

    @Test
    fun `像素数量和尺寸不符时抛异常`() {
        val r = runCatching {
            QrDecoder.decodePixels(IntArray(10), width = 4, height = 4)
        }
        assertTrue(r.isFailure, "10 个像素配 4x4 是调用方的 bug，该早点炸")
        assertTrue(r.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `尺寸为 0 时返回不可读而不是崩溃`() {
        val r = QrDecoder.decodePixels(IntArray(0), width = 0, height = 0)
        assertTrue(r is QrDecoder.Result.Unreadable)
    }

    @Test
    fun `全白图片没有二维码`() {
        // 32x32 全白——不含任何二维码
        val px = IntArray(32 * 32) { 0xFFFFFFFF.toInt() }
        val r = QrDecoder.decodePixels(px, 32, 32)
        assertTrue(
            r is QrDecoder.Result.NoQrCode,
            "全白图应该是「没找到二维码」，不是「读不出来」，实际 $r",
        )
    }

    // ------------------------------------------------------ 内容归类

    @Test
    fun `识别 otpauth URI`() {
        val uri = "otpauth://totp/GitHub:me@x.com?secret=JBSWY3DPEHPK3PXP&issuer=GitHub"
        val c = QrDecoder.classify(uri)
        assertTrue(c is QrDecoder.Content.OtpUri, "实际 $c")
        assertEquals("GitHub", c.parsed.issuer)
        assertEquals("me@x.com", c.parsed.account)
        assertEquals("JBSWY3DPEHPK3PXP", c.parsed.secret)
    }

    @Test
    fun `大小写不同的 otpauth 也能识别`() {
        // 注意必须带 issuer：OtpAuthUri.parse 要求能从 label 或 query 确定 issuer，
        // 「只有 account 没有 issuer」是老实现也拒绝的，不属于「大小写」这一项该测的
        val c = QrDecoder.classify("OTPAUTH://TOTP/Test:me?secret=JBSWY3DPEHPK3PXP")
        assertTrue(c is QrDecoder.Content.OtpUri, "实际 $c")
    }

    @Test
    fun `识别裸 Base32 密钥`() {
        val c = QrDecoder.classify("JBSWY3DPEHPK3PXP")
        assertTrue(c is QrDecoder.Content.RawSecret, "实际 $c")
        assertEquals("JBSWY3DPEHPK3PXP", (c as QrDecoder.Content.RawSecret).secret)
    }

    @Test
    fun `太短的 Base32 不算密钥`() {
        // "ABC" 也全是 A-Z2-7，但只有 3 位，绝不可能是 TOTP 密钥
        val c = QrDecoder.classify("ABC")
        assertTrue(
            c is QrDecoder.Content.NotOtp,
            "太短的不该当成密钥——不然随便扫个「OK」都成密钥了，实际 $c",
        )
    }

    @Test
    fun `网址不会被误判成密钥`() {
        val c = QrDecoder.classify("https://example.com/some/path")
        assertTrue(c is QrDecoder.Content.NotOtp, "实际 $c")
    }

    @Test
    fun `中文内容不会被误判成密钥`() {
        val c = QrDecoder.classify("这是一段中文，不是二维码密钥")
        assertTrue(c is QrDecoder.Content.NotOtp, "实际 $c")
    }

    @Test
    fun `Wi-Fi 二维码不是 OTP`() {
        val c = QrDecoder.classify("WIFI:T:WPA;S:MyNetwork;P:password123;;")
        assertTrue(c is QrDecoder.Content.NotOtp, "实际 $c")
    }

    @Test
    fun `坏掉的 otpauth 归为 NotOtp 而不是崩溃`() {
        // 缺 secret
        val c = QrDecoder.classify("otpauth://totp/Test?issuer=Test")
        assertTrue(
            c is QrDecoder.Content.NotOtp,
            "解不开的 otpauth 该老实说「不是 OTP」，不能抛异常，实际 $c",
        )
    }

    @Test
    fun `带等号填充的 Base32 也认`() {
        val c = QrDecoder.classify("JBSWY3DPEHPK3PXP====")
        assertTrue(c is QrDecoder.Content.RawSecret, "实际 $c")
        assertEquals(
            "JBSWY3DPEHPK3PXP",
            (c as QrDecoder.Content.RawSecret).secret,
            "填充符该被去掉",
        )
    }

    @Test
    fun `NotOtp 里保留内容摘要便于用户判断`() {
        val long = "https://example.com/" + "a".repeat(200)
        val c = QrDecoder.classify(long)
        assertTrue(c is QrDecoder.Content.NotOtp)
        assertTrue(
            (c as QrDecoder.Content.NotOtp).preview.length <= 80,
            "预览要截断，否则一张二维码能把界面撑爆",
        )
    }
}

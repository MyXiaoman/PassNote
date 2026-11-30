package vault.otp

/**
 * 二维码解码（B3 扫码添加 OTP）。
 *
 * ### 为什么用 ZXing 的 core
 *
 * `com.google.zxing:core` 是**纯 Java、零 Android 依赖**的库——
 * 同一套解码代码两端都能跑，不用为 Windows 和 Android 各写一份。
 *
 * 备选是 ML Kit（Google 的），但它依赖 Play Services，
 * APK 会大十几 MB，而且桌面上用不了。这里只需要解一张二维码，
 * 不值得为此背上那套东西。
 *
 * ### 解码结果的处理
 *
 * 二维码里可能是：
 * - 完整的 `otpauth://` URI → 直接解析
 * - 只有 Base32 密钥 → 提示用户手输 issuer/account
 * - 别的什么东西（网址、Wi-Fi 密码）→ 明确告诉用户这不是 OTP 码
 *
 * **不做「猜测」**：解出来不是 otpauth 就直说，不要拿密钥硬凑一条记录。
 */
object QrDecoder {

    /** 解码结果。 */
    sealed class Result {
        /** 成功解出文本内容。 */
        data class Text(val content: String) : Result()

        /** 图片里没有二维码。 */
        data object NoQrCode : Result()

        /** 图片读不出来（格式不支持、文件损坏）。 */
        data class Unreadable(val reason: String) : Result()
    }

    /**
     * 从像素数据解码。
     *
     * 这个函数**不依赖任何图片 IO**——调用方负责把图片变成
     * width × height 的 ARGB 数组。这样 core 不用引 javax.imageio，
     * Android 上也能直接用相机帧调。
     *
     * @param pixels ARGB 像素，长度必须是 width*height
     * @param width 宽
     * @param height 高
     */
    fun decodePixels(pixels: IntArray, width: Int, height: Int): Result {
        require(pixels.size == width * height) {
            "像素数量 ${pixels.size} 与尺寸 ${width}x$height 不符"
        }
        if (width <= 0 || height <= 0) return Result.Unreadable("图片尺寸非法：${width}x$height")

        return try {
            val source = com.google.zxing.RGBLuminanceSource(width, height, pixels)
            val bitmap = com.google.zxing.BinaryBitmap(
                com.google.zxing.common.HybridBinarizer(source)
            )
            val reader = com.google.zxing.qrcode.QRCodeReader()
            val result = reader.decode(bitmap)
            Result.Text(result.text)
        } catch (e: com.google.zxing.NotFoundException) {
            Result.NoQrCode
        } catch (e: com.google.zxing.ChecksumException) {
            Result.Unreadable("二维码校验失败，图片可能不清楚")
        } catch (e: com.google.zxing.FormatException) {
            Result.Unreadable("二维码格式无法识别")
        } catch (e: Throwable) {
            Result.Unreadable(e.message?.take(120) ?: "解码失败")
        }
    }

    /**
     * 判断解出来的是什么类型的内容。
     *
     * 这个分类是为了给用户**准确的下一步提示**：
     * 解出一个网址和「二维码不是 OTP」是两种不同的反馈。
     */
    sealed class Content {
        /** 是 otpauth URI，可以直接导入。 */
        data class OtpUri(val parsed: OtpAuthUri.Parsed) : Content()

        /** 看起来是 Base32 密钥（可能用户扫的是别人贴的密钥码）。 */
        data class RawSecret(val secret: String) : Content()

        /** 不是 OTP 相关的内容。 */
        data class NotOtp(val preview: String) : Content()
    }

    /**
     * 把解码出的文本归类。
     *
     * `RawSecret` 这一支要谨慎：Base32 密钥的字符集和很多
     * 短字符串重合，误判会让用户存一条没用的记录。
     * 所以拿严标准判——**只有纯 A-Z2-7、长度 ≥16** 才算密钥。
     */
    fun classify(text: String): Content {
        val t = text.trim()

        if (t.startsWith("otpauth://", ignoreCase = true)) {
            return runCatching { Content.OtpUri(OtpAuthUri.parse(t)) }
                .getOrElse { Content.NotOtp(t.take(80)) }
        }

        val looksLikeSecret = t.length in 16..128 &&
            t.all { it in 'A'..'Z' || it in '2'..'7' || it == '=' }
        if (looksLikeSecret) {
            return Content.RawSecret(t.trimEnd('='))
        }

        return Content.NotOtp(t.take(80))
    }
}

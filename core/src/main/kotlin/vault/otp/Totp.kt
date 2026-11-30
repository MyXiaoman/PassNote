package vault.otp

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * TOTP 生成器（RFC 6238 / HOTP RFC 4226）。
 *
 * **不自己实现 HMAC，也不自己实现 SHA**——JDK 的 `Mac` 已经提供了
 * 经过充分验证的实现。我们要写的只有 RFC 里那几十行「时间步」和
 * 「动态截断」逻辑，这两部分才是 TOTP 特有的。
 */
object Totp {

    /** 默认参数，与绝大多数站点一致。 */
    const val DEFAULT_ALGORITHM = "SHA1"
    const val DEFAULT_DIGITS = 6
    const val DEFAULT_PERIOD = 30

    /** T0：RFC 6238 规定的起始时间（Unix 纪元）。 */
    private const val T0 = 0L

    /**
     * 计算某个时间点的 TOTP 验证码。
     *
     * @param secretBase32 Base32 密钥（会做容错清理）
     * @param timestampSeconds Unix 时间戳（秒）
     * @param algorithm SHA1 / SHA256 / SHA512
     * @param digits 6 或 8
     * @param period 时间步长（秒），30 或 60
     * @return 补零后的验证码字符串
     */
    fun generate(
        secretBase32: String,
        timestampSeconds: Long,
        algorithm: String = DEFAULT_ALGORITHM,
        digits: Int = DEFAULT_DIGITS,
        period: Int = DEFAULT_PERIOD,
    ): String {
        require(digits == 6 || digits == 8) { "位数只能是 6 或 8，当前 $digits" }
        require(period > 0) { "周期必须为正，当前 $period" }

        val secret = Base32.decode(secretBase32).bytes
        require(secret.isNotEmpty()) { "密钥解码后为空" }

        // 时间步：从 T0 起算经过了多少个 period
        val counter = (timestampSeconds - T0) / period
        return hotp(secret, counter, algorithm, digits)
    }

    /**
     * HOTP（RFC 4226）：HMAC 之后做动态截断。
     *
     * 这是 TOTP 的内核，TOTP 只是在它外面套了一层「时间换计数器」。
     */
    fun hotp(
        secret: ByteArray,
        counter: Long,
        algorithm: String = DEFAULT_ALGORITHM,
        digits: Int = DEFAULT_DIGITS,
    ): String {
        require(secret.isNotEmpty()) { "密钥不能为空" }
        require(digits == 6 || digits == 8) { "位数只能是 6 或 8" }

        val macName = when (algorithm.uppercase()) {
            "SHA1" -> "HmacSHA1"
            "SHA256" -> "HmacSHA256"
            "SHA512" -> "HmacSHA512"
            else -> throw IllegalArgumentException(
                "不支持的算法：$algorithm（只允许 SHA1/SHA256/SHA512）"
            )
        }

        // 计数器转成 8 字节大端（RFC 4226 §5.2）
        val counterBytes = ByteArray(8)
        var c = counter
        for (i in 7 downTo 0) {
            counterBytes[i] = (c and 0xFF).toByte()
            c = c ushr 8
        }

        val mac = Mac.getInstance(macName)
        mac.init(SecretKeySpec(secret, macName))
        val hash = mac.doFinal(counterBytes)

        // 动态截断（RFC 4226 §5.3）：
        // 取 hash 最后一个字节的低 4 位作为偏移，从那里取 4 字节
        val offset = hash[hash.size - 1].toInt() and 0x0F
        val binary = ((hash[offset].toInt() and 0x7F) shl 24) or
            ((hash[offset + 1].toInt() and 0xFF) shl 16) or
            ((hash[offset + 2].toInt() and 0xFF) shl 8) or
            (hash[offset + 3].toInt() and 0xFF)

        val modulo = when (digits) {
            6 -> 1_000_000
            8 -> 100_000_000
            else -> error("unreachable")
        }
        val code = binary % modulo
        return code.toString().padStart(digits, '0')
    }

    /**
     * 当前周期剩余的秒数。
     *
     * UI 用它画环形倒计时。
     */
    fun secondsRemaining(
        timestampSeconds: Long,
        period: Int = DEFAULT_PERIOD,
    ): Int {
        require(period > 0)
        val elapsed = timestampSeconds % period
        return (period - elapsed).toInt().let { if (it == period) period else it }
    }

    /**
     * 当前周期已过的秒数（0 .. period-1）。
     */
    fun secondsElapsed(
        timestampSeconds: Long,
        period: Int = DEFAULT_PERIOD,
    ): Int {
        require(period > 0)
        return (timestampSeconds % period).toInt()
    }

    /**
     * 校验用户输入的验证码是否正确。
     *
     * 允许 ±1 个周期的容差——客户端和服务器时钟常有几十秒偏差，
     * 严格只比当前周期会让用户明明输对了却报错。
     */
    fun verify(
        secretBase32: String,
        code: String,
        timestampSeconds: Long,
        algorithm: String = DEFAULT_ALGORITHM,
        digits: Int = DEFAULT_DIGITS,
        period: Int = DEFAULT_PERIOD,
        windowSteps: Int = 1,
    ): Boolean {
        val trimmed = code.trim()
        if (trimmed.length != digits || !trimmed.all { it.isDigit() }) return false

        for (offset in -windowSteps..windowSteps) {
            val t = timestampSeconds + offset * period.toLong()
            if (t < 0) continue
            if (generate(secretBase32, t, algorithm, digits, period) == trimmed) {
                return true
            }
        }
        return false
    }
}

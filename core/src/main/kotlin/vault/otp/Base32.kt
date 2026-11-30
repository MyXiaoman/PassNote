package vault.otp

/**
 * Base32 解码（RFC 4648，不填充）。
 *
 * 为什么只解码不编码：我们只从别处导入密钥，不需要反向生成。
 * 少写一个方向就少一处出错的地方。
 *
 * 容错要求（规格 4.5）：
 * - 允许小写
 * - 允许空格、连字符（用户从网页复制时常带）
 * - 允许尾部 `=` 填充
 * - 遇到非法字符必须报错，**不能静默跳过**——静默跳过会生产出
 *   一个看起来正常但根本解不开的密钥，比直接报错危险得多
 */
object Base32 {

    /**
     * secret 的长度上限（字符数）。
     *
     * 1024 字符 ≈ 5120 bit。RFC 4226 只要求至少 128 bit（26 字符），
     * 这里给了 40 倍余量——正常密钥永远碰不到。
     *
     * 存在的意义不是「限制用户」，是**在解析前拦住恶意输入**：
     * 下面几次 `replace` 会各建一份新 String，长输入会在校验前放大内存。
     */
    const val MAX_SECRET_CHARS = 1024


    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    data class DecodeResult(
        val bytes: ByteArray,
        /** 清理后的规范化字符串（大写、无空格无填充）。 */
        val normalized: String,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is DecodeResult) return false
            return bytes.contentEquals(other.bytes) && normalized == other.normalized
        }

        override fun hashCode(): Int = 31 * bytes.contentHashCode() + normalized.hashCode()
    }

    /**
     * 解码 Base32 字符串。
     *
     * @throws IllegalArgumentException 含非法字符或长度不合法时
     */
    fun decode(input: String): DecodeResult {
        // ---- 先查长度，再做任何字符串处理 ----
        //
        // 下面的 5 次 `replace` + `uppercase()` 会各建一份新 String。
        // 一个 10 MB 的输入会在校验之前就创建 6 份副本 ——
        // 而 secret 的来源是**二维码扫描**，完全不可信。
        //
        // RFC 4226 建议至少 128 bit（26 个 Base32 字符）。
        // 1024 字符约 5120 bit，已经是夸张的余量。
        require(input.length <= MAX_SECRET_CHARS) {
            "密钥过长：${input.length} 个字符，上限 $MAX_SECRET_CHARS。" +
                "正常的 TOTP 密钥不超过 100 字符。"
        }

        val cleaned = input
            .replace(" ", "")
            .replace("-", "")
            .replace("\n", "")
            .replace("\r", "")
            .replace("\t", "")
            .replace("=", "")
            .uppercase()

        require(cleaned.isNotEmpty()) { "密钥为空" }

        for ((i, c) in cleaned.withIndex()) {
            require(c in ALPHABET) {
                "密钥含非法字符 '$c'（位置 $i）。Base32 只允许 A-Z 和 2-7"
            }
        }

        // Base32 的有效长度：不能出现「只剩 1 个字符」这种残缺状态
        val remainder = cleaned.length % 8
        require(remainder != 1 && remainder != 3 && remainder != 6) {
            "密钥长度不合法：${cleaned.length} 个字符（余数 $remainder）。" +
                "Base32 长度余数不能是 1/3/6"
        }

        val out = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bitsLeft = 0

        for (c in cleaned) {
            val idx = ALPHABET.indexOf(c)
            buffer = (buffer shl 5) or idx
            bitsLeft += 5
            if (bitsLeft >= 8) {
                bitsLeft -= 8
                out.write((buffer shr bitsLeft) and 0xFF)
            }
        }

        return DecodeResult(out.toByteArray(), cleaned)
    }

    /** 判断某个字符串是否可能是合法的 Base32 密钥（用于输入时的即时校验）。 */
    fun isValid(input: String): Boolean = runCatching { decode(input) }.isSuccess
}

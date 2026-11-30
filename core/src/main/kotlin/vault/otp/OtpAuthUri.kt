package vault.otp

/**
 * `otpauth://totp/...` URI 解析。
 *
 * 这个格式没有严格的 RFC，各家实现细节不一，所以解析要**尽量宽容**：
 * 参数顺序不定、大小写不一、label 里可能带 `:` 也可能不带、
 * issuer 可能在 query 里也可能只在 label 里。
 *
 * 但宽容不等于瞎猜：解不出来就报错，让用户手输，而不是给一个
 * 看起来成功、实际密钥错了的条目。
 */
object OtpAuthUri {

    /**
     * URI 长度上限（字符数）。
     *
     * 正常 otpauth URI 不超过 200 字符，8192 是 40 倍余量。
     *
     * 这个常量存在的意义不是限制用户，是**在解析前拦住恶意二维码**——
     * 下面 `urlDecode` 会逐字节复制，长输入会在校验前放大内存。
     */
    const val MAX_URI_CHARS = 8192


    data class Parsed(
        val issuer: String,
        val account: String,
        val secret: String,
        val algorithm: String,
        val digits: Int,
        val period: Int,
    )

    /**
     * 解析 URI。
     *
     * @throws IllegalArgumentException 不是 otpauth URI、缺 secret、参数非法
     */
    fun parse(uri: String): Parsed {
        // ---- 先查长度 ----
        //
        // 输入来自**二维码扫描**，完全不可信。
        // 解析过程里 `urlDecode` 用 ByteArrayOutputStream 逐字节写、
        // `substringBefore('?')` 又复制一份——长输入会在校验前放大内存。
        //
        // 正常的 otpauth URI 不超过 200 字符（含 base32 secret 和 issuer），
        // 8192 是 40 倍余量。
        require(uri.length <= MAX_URI_CHARS) {
            "二维码内容过长：${uri.length} 字符，上限 $MAX_URI_CHARS"
        }

        val trimmed = uri.trim()
        require(trimmed.startsWith("otpauth://", ignoreCase = true)) {
            "不是 otpauth:// 开头的 URI"
        }

        // 掐掉协议头后按 ? 分成「路径部分」和「参数部分」
        val afterScheme = trimmed.substringAfter("://")
        val typeEnd = afterScheme.indexOf('/')
        require(typeEnd > 0) { "URI 缺少类型段（应为 totp/...）" }

        val type = afterScheme.substring(0, typeEnd).lowercase()
        require(type == "totp") {
            "只支持 totp 类型，当前是 $type（HOTP 计数器模式不适用）"
        }

        val rest = afterScheme.substring(typeEnd + 1)
        val pathPart = rest.substringBefore('?')
        val queryPart = if (rest.contains('?')) rest.substringAfter('?') else ""

        // ---- 先按**编码形态**切分，再各自解码 ----
        //
        // 顺序不能反。
        //
        // 如果先 urlDecode 再 indexOf(':')：
        //   issuer 里的冒号被编码成 %3A，解码后又变回 ':'
        //   → indexOf 切在了 issuer 内部，issuer 和 account 全错
        //
        // 正确做法：在**还没解码**的字符串上找冒号。
        // 此时真分隔符是字面 ':'，issuer 内部的冒号是 '%3A'，不会混淆。
        val rawColonIdx = pathPart.indexOf(':')
        val labelIssuer: String
        val labelAccount: String
        if (rawColonIdx >= 0) {
            labelIssuer = urlDecode(pathPart.substring(0, rawColonIdx)).trim()
            labelAccount = urlDecode(pathPart.substring(rawColonIdx + 1)).trim()
        } else {
            labelIssuer = ""
            labelAccount = urlDecode(pathPart).trim()
        }

        // 解析 query 参数（大小写不敏感）
        val params = mutableMapOf<String, String>()
        if (queryPart.isNotEmpty()) {
            for (pair in queryPart.split('&')) {
                if (pair.isEmpty()) continue
                val eq = pair.indexOf('=')
                if (eq < 0) continue
                val k = pair.substring(0, eq).lowercase()
                val v = urlDecode(pair.substring(eq + 1))
                params[k] = v
            }
        }

        val secretRaw = params["secret"]
            ?: throw IllegalArgumentException("URI 里没有 secret 参数")
        // 校验密钥合法性，坏密钥要在导入时就拦住
        val decoded = Base32.decode(secretRaw)

        // issuer 优先取 query（更明确），否则取 label 前缀
        val issuer = params["issuer"]?.takeIf { it.isNotBlank() }
            ?: labelIssuer.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("无法确定 issuer（label 里没有，query 里也没有）")

        val account = labelAccount

        val algorithm = (params["algorithm"] ?: Totp.DEFAULT_ALGORITHM).uppercase()
        require(algorithm in setOf("SHA1", "SHA256", "SHA512")) {
            "不支持的算法：$algorithm"
        }

        val digits = params["digits"]?.toIntOrNull() ?: Totp.DEFAULT_DIGITS
        require(digits == 6 || digits == 8) { "位数只能是 6 或 8，当前 $digits" }

        val period = params["period"]?.toIntOrNull() ?: Totp.DEFAULT_PERIOD
        require(period > 0 && period <= 300) {
            "周期不合法：$period（应在 1..300 秒）"
        }

        return Parsed(
            issuer = issuer,
            account = account,
            secret = decoded.normalized,
            algorithm = algorithm,
            digits = digits,
            period = period,
        )
    }

    /** 宽容解析：失败返回 null，不抛异常。用于「粘贴进来即时判断」的场景。 */
    fun parseOrNull(uri: String): Parsed? = runCatching { parse(uri) }.getOrNull()

    /**
     * 生成导入用的 URI（便于用户从本软件导出到别处）。
     */
    fun build(
        issuer: String,
        account: String,
        secretBase32: String,
        algorithm: String = Totp.DEFAULT_ALGORITHM,
        digits: Int = Totp.DEFAULT_DIGITS,
        period: Int = Totp.DEFAULT_PERIOD,
    ): String {
        // ---- 分两段编码，中间的冒号保持字面 ----
        //
        // 原来是把整个 label（含冒号）一起 urlEncode。
        // 而 urlEncode 现在会把冒号编码成 %3A，
        // 于是 parse 端就找不到字面的分隔符了。
        //
        // 正确做法：issuer 和 account **各自**编码，再用字面 ':' 拼起来。
        // 这样 issuer 内部的冒号是 %3A，真分隔符是 ':'，不会混淆。
        val label = if (account.isBlank()) {
            urlEncode(issuer)
        } else {
            urlEncode(issuer) + ":" + urlEncode(account)
        }
        val q = buildString {
            append("secret=").append(secretBase32.replace(" ", "").replace("=", "").uppercase())
            if (algorithm.uppercase() != Totp.DEFAULT_ALGORITHM) {
                append("&algorithm=").append(algorithm.uppercase())
            }
            if (digits != Totp.DEFAULT_DIGITS) append("&digits=").append(digits)
            if (period != Totp.DEFAULT_PERIOD) append("&period=").append(period)
            if (issuer.isNotBlank()) append("&issuer=").append(urlEncode(issuer))
        }
        // label 里的各段在上面已经分别编码过，这里不能再整体编码一次
        return "otpauth://totp/$label?$q"
    }

    /**
     * URL 解码。
     *
     * 不用 `java.net.URLDecoder`，因为它会把 `+` 解成空格——
     * 在 otpauth 的 label 里 `+` 是字面字符（Base32 密钥里也可能有）。
     * 这里只处理 `%XX`。
     */
    private fun urlDecode(s: String): String {
        // ---- 按**字节**收集，最后统一按 UTF-8 解码 ----
        //
        // 原来每个 `%XX` 直接 `v.toChar()` 追加到 StringBuilder。
        // 那对 ASCII 是对的，对中文是错的：
        //
        //   中文「中」的 UTF-8 是 E4 B8 AD
        //   编码成 %E4%B8%AD
        //   旧代码解出三个 Char：0xE4 'ä'、0xB8 '¸'、0xAD ''
        //   → 结果是乱码「ä¸­」，不是「中」
        //
        // 正确做法：把字节攒进 ByteArrayOutputStream，
        // 全部收完再 `String(bytes, UTF_8)`。
        val bytes = java.io.ByteArrayOutputStream(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val hex = s.substring(i + 1, i + 3)
                val v = hex.toIntOrNull(16)
                if (v != null) {
                    bytes.write(v)
                    i += 3
                    continue
                }
            }
            // 没编码的字符：ASCII 直接写一个字节；
            // 非 ASCII（理论上不该出现，但容错）按 UTF-8 写多个字节。
            if (c.code < 128) {
                bytes.write(c.code)
            } else {
                bytes.write(c.toString().toByteArray(Charsets.UTF_8))
            }
            i++
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    private fun urlEncode(s: String): String {
        val sb = StringBuilder()
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF

            // ---- 只放行 ASCII 的安全字符 ----
            //
            // 两个修正：
            //
            // 1. **不能用 `isLetterOrDigit()`**。Kotlin 的 Char 扩展按 Unicode 判定，
            //    中文也返回 true —— 于是中文会被原样写进 URI 而不编码。
            //    多数解析器能容忍，但不符合 RFC 3986，而且某些二维码库会出错。
            //    改成显式判 ASCII 范围。
            //
            // 2. **去掉 ':'**。otpauth 规范里 label 是 `issuer:account`，
            //    冒号是**分隔符**。原来把 ':' 列为不编码，导致 issuer 自带冒号时
            //    `parse()` 里的 `indexOf(':')` 切错位置。
            //    现在冒号一律编码成 %3A，解析时才不会歧义。
            val isSafe = (c in 'a'.code..'z'.code) ||
                (c in 'A'.code..'Z'.code) ||
                (c in '0'.code..'9'.code) ||
                c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code

            if (isSafe) {
                sb.append(c.toChar())
            } else {
                sb.append('%').append("%02X".format(c))
            }
        }
        return sb.toString()
    }
}

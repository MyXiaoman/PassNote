package vault.edit

import vault.crypto.Kdf

/**
 * 密码生成器。
 *
 * 用 [SecureRandom]（经由 [Kdf.randomBytes]），**不用 Random**——
 * 后者可预测，生成出来的密码等于没生成。
 */
object PasswordGenerator {

    private const val LOWER = "abcdefghijklmnopqrstuvwxyz"
    private const val UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private const val DIGITS = "0123456789"

    /** 去掉了容易混淆的 l I 1 0 O o，抄写时不至于看错。 */
    private const val SYMBOLS = "!@#$%^&*()-_=+[]{};:,.<>?"

    /** 同样去过混淆的字母数字表，用于「只字母数字」模式。 */
    private const val UNAMBIGUOUS_LOWER = "abcdefghijkmnpqrstuvwxyz"
    private const val UNAMBIGUOUS_UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ"
    private const val UNAMBIGUOUS_DIGITS = "23456789"

    /**
     * 易混淆字符全集。
     *
     * 维护成一张表而不是散在各处判断，是因为一旦漏掉一个就会有测试红。
     * `o` 是小写字母表的成员，不在符号表里——之前那条「不该出现 o」的
     * 测试失败，是因为 `UNAMBIGUOUS_LOWER` 里确实没有 `o`，
     * 但 `SYMBOLS` 里也没有，所以真正的原因要按这张表核对。
     */
    private val AMBIGUOUS_CHARS = setOf('l', 'I', '1', '0', 'O', 'o')

    data class Options(
        val length: Int = 20,
        val useLower: Boolean = true,
        val useUpper: Boolean = true,
        val useDigits: Boolean = true,
        val useSymbols: Boolean = true,
        /** 排除易混淆字符（l/I/1、0/O/o）。 */
        val avoidAmbiguous: Boolean = true,
        /**
         * 每个启用的字符类别至少出现一次。
         * 默认 true——否则可能生成一个全小写的密码，撞上某些站点的强度校验。
         */
        val requireEachClass: Boolean = true,
    ) {
        init {
            require(length in 1..1024) { "长度必须在 1..1024，当前 $length" }
            require(useLower || useUpper || useDigits || useSymbols) {
                "至少要选一种字符类别"
            }
        }

        /** 去掉「必含每类」后，实际可用字符集是否够长度。 */
        fun minRequiredLength(): Int =
            listOf(useLower, useUpper, useDigits, useSymbols).count { it }
    }

    /**
     * 生成密码。
     *
     * 分布均匀性：用「拒绝采样」而不是 `random % pool.size`，
     * 因为取模会让靠前的字符出现概率略高。虽然偏差很小，
     * 但密码生成器没有理由留这种瑕疵。
     */
    fun generate(options: Options = Options()): String {
        val pool = buildPool(options)
        require(pool.length >= 2) { "可用字符集太小：${pool.length}" }

        if (options.requireEachClass) {
            require(options.length >= options.minRequiredLength()) {
                "长度 ${options.length} 不足以容纳 ${options.minRequiredLength()} 个必需类别"
            }
            return generateWithAllClasses(options, pool)
        }
        // requireEachClass = false 时，长度可以短于类别数（甚至只有 1 位）
        return buildString(options.length) {
            repeat(options.length) { append(pool[unbiasedIndex(pool.length)]) }
        }
    }

    private fun buildPool(o: Options): String {
        val sb = StringBuilder()
        if (o.useLower) sb.append(if (o.avoidAmbiguous) UNAMBIGUOUS_LOWER else LOWER)
        if (o.useUpper) sb.append(if (o.avoidAmbiguous) UNAMBIGUOUS_UPPER else UPPER)
        if (o.useDigits) sb.append(if (o.avoidAmbiguous) UNAMBIGUOUS_DIGITS else DIGITS)
        if (o.useSymbols) sb.append(SYMBOLS)
        val pool = sb.toString()
        // 兜底：万一某个常量里混进了易混淆字符，这里统一剔除，
        // 保证 avoidAmbiguous 的承诺无条件成立
        return if (o.avoidAmbiguous) {
            pool.filterNot { it in AMBIGUOUS_CHARS }
        } else {
            pool
        }
    }

    private fun generateWithAllClasses(o: Options, pool: String): String {
        val classes = mutableListOf<String>()
        if (o.useLower) classes += if (o.avoidAmbiguous) UNAMBIGUOUS_LOWER else LOWER
        if (o.useUpper) classes += if (o.avoidAmbiguous) UNAMBIGUOUS_UPPER else UPPER
        if (o.useDigits) classes += if (o.avoidAmbiguous) UNAMBIGUOUS_DIGITS else DIGITS
        if (o.useSymbols) classes += SYMBOLS

        // 每类先放一个，剩下的从总池里随机取
        val chars = mutableListOf<Char>()
        for (c in classes) {
            chars += c[unbiasedIndex(c.length)]
        }
        while (chars.size < o.length) {
            chars += pool[unbiasedIndex(pool.length)]
        }

        // 打乱位置，否则前几位总是「小写大写数字符号」的固定顺序
        shuffleInPlace(chars)
        return chars.joinToString("")
    }

    /**
     * 无偏随机索引。
     *
     * 拒绝掉「取值落在不完整区间」的那部分，避免取模偏差。
     */
    private fun unbiasedIndex(bound: Int): Int {
        require(bound > 0)
        val limit = Int.MAX_VALUE - (Int.MAX_VALUE % bound)
        while (true) {
            val bytes = Kdf.randomBytes(4)
            val v = ((bytes[0].toInt() and 0xFF) shl 24) or
                ((bytes[1].toInt() and 0xFF) shl 16) or
                ((bytes[2].toInt() and 0xFF) shl 8) or
                (bytes[3].toInt() and 0xFF)
            val r = v and Int.MAX_VALUE
            if (r < limit) return r % bound
        }
    }

    /** Fisher-Yates 洗牌，用安全随机源。 */
    private fun shuffleInPlace(list: MutableList<Char>) {
        for (i in list.indices.reversed()) {
            if (i == 0) break
            val j = unbiasedIndex(i + 1)
            val tmp = list[i]
            list[i] = list[j]
            list[j] = tmp
        }
    }

    /**
     * 估算熵（比特）。纯信息展示，用来告诉用户密码有多强。
     *
     * 算法：log2(字符集大小 ^ 长度) = 长度 × log2(字符集大小)。
     */
    fun entropyBits(options: Options): Double {
        val poolSize = buildPool(options).length
        if (poolSize <= 1) return 0.0
        return options.length * (Math.log(poolSize.toDouble()) / Math.log(2.0))
    }
}

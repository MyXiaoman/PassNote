package vault.crypto

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.security.SecureRandom

/**
 * 密钥派生与随机数。
 *
 * 只做两件事：Argon2id 派生、安全随机。
 * 算法本身完全交给 BouncyCastle，这里不实现任何密码学原语。
 */
object Kdf {

    private val rng = SecureRandom()

    /** 生成密码学安全的随机字节。禁止用 Random / 时间戳 / 设备 ID 当熵源。 */
    fun randomBytes(n: Int): ByteArray {
        require(n > 0) { "长度必须为正：$n" }
        return ByteArray(n).also { rng.nextBytes(it) }
    }

    /**
     * Argon2id 派生。
     *
     * 注意：Argon2id 的类型常量是 [Argon2Parameters.ARGON2_id]，
     * 不是 Argon2i 也不是 Argon2d——前者抗侧信道弱，后者抗 GPU 弱，
     * Argon2id 是两者混合，也是 RFC 9106 推荐的默认。
     */
    fun argon2id(
        password: CharArray,
        salt: ByteArray,
        params: Argon2Params,
    ): ByteArray {
        require(salt.size == params.saltLength) {
            "salt 长度不符：期望 ${params.saltLength}，实际 ${salt.size}"
        }
        require(password.isNotEmpty()) { "密码不能为空" }

        // ---- 运行时堆检查 ----
        //
        // `Argon2Params.MAX_MEMORY_KIB` 是**编译期常量**，测试里用
        // `Runtime.getRuntime().maxMemory()` 断言只能约束 CI 的 JVM
        // （堆通常几百 MB 到几 GB），256 MiB 稳过。
        //
        // 但安卓真机上 heap 可能只有 128 MiB —— 恶意库头写
        // 262144（新上限内的合法值）照样 OOM。
        //
        // 所以真正的约束必须在这里：用**当前进程**的堆来判断。
        //
        // 阈值取 1/2：BouncyCastle 主缓冲区之外还有临时数组，
        // 但那些是短暂的，1/2 足够保守。
        //
        // **默认参数（64 MiB）必须在任何正常设备上都能过**——
        // 否则用户会打不开自己刚建的库，那是比 OOM 更糟的故障。
        //
        // 真实设备参考：
        //   安卓中端机 heap 256 MiB → 1/2 = 128 MiB，64 MiB 通过
        //   安卓低端机 heap 128 MiB → 1/2 = 64 MiB，**刚好卡线**
        //   桌面默认 heap 通常 ≥ 1 GiB → 毫无压力
        //
        // 所以再补一条：**不大于默认值时无条件放行**。
        // 这样低端机也不会因为「刚好卡线」的浮点/取整问题被误拒。
        val maxHeapKib = Runtime.getRuntime().maxMemory() / 1024
        val withinDefault = params.memoryKib <= vault.crypto.Argon2Params.DEFAULT_MEMORY_KIB
        require(withinDefault || params.memoryKib <= maxHeapKib / 2) {
            "库文件要求的 Argon2 内存（${params.memoryKib} KiB）超过本机可用堆" +
                "（${maxHeapKib} KiB，允许到 ${maxHeapKib / 2} KiB）。" +
                "这个库文件可能来自参数更高的设备，或者已损坏。"
        }

        val bcParams = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withIterations(params.iterations)
            .withMemoryAsKB(params.memoryKib)
            .withParallelism(params.parallelism)
            .withSalt(salt)
            .build()

        val generator = Argon2BytesGenerator().apply { init(bcParams) }

        val out = ByteArray(params.hashLength)
        // BouncyCastle 的 API 收 ByteArray；转完立刻把临时数组擦掉
        val pwBytes = password.toUtf8Bytes()
        try {
            generator.generateBytes(pwBytes, out)
        } finally {
            pwBytes.fill(0)
        }
        return out
    }

    /**
     * CharArray → UTF-8 字节，全程**不产生 `String`**。
     *
     * ### 原来的问题
     *
     * ```kotlin
     * val sb = StringBuilder(size)
     * for (c in this) sb.append(c)
     * val bytes = sb.toString().toByteArray(Charsets.UTF_8)   // ← 漏出 String
     * for (i in sb.indices) sb.setCharAt(i, '\u0000')          // 只擦了 sb
     * ```
     *
     * `sb.toString()` 产出的那个 `String` **无法擦除**（不可变），
     * 也无法控制它什么时候被 GC 回收。而它里面装的就是**主密码的明文**。
     *
     * 下面的 `setCharAt` 只清理了 StringBuilder 的缓冲，管不到那个 String。
     *
     * ### 现在的做法
     *
     * `CharsetEncoder.encode(CharBuffer.wrap(chars))` 直接从 CharArray
     * 编到 ByteBuffer，**中间不经过任何 String**。
     *
     * ### 关于「JIT 常量折叠 / 字符串驻留」
     *
     * 网上常把这两条当成 String 不可擦的理由，但严格说它们是**错的**：
     * - 驻留只针对**字面量**和显式 `intern()` 的结果
     * - 常量折叠发生在编译期，管不到运行时构造的 String
     *
     * 真正成立的只有两条：
     * 1. `String` 不可变，没有就地清零的 API
     * 2. GC 时机不可控
     *
     * 这两条已经足够说明问题，不需要夸大。
     *
     * ### 仍然残留的风险（如实说明）
     *
     * `ByteBuffer` 若内部有 backing array，`encode` 的中间结果会留在堆上。
     * 下面尽力擦了，但**JVM 不保证 `hasArray()` 之后那块内存独占**。
     * 这是「减少暴露面」，不是「彻底消除」。
     *
     * `internal` 而不是 `private`：单测要直接验证编码结果。
     *
     * 不给外部调用——这个函数只服务于 [argon2id]，
     * 暴露成 public 会让别人误以为它是通用工具（而它不做任何校验）。
     */
    internal fun CharArray.toUtf8Bytes(): ByteArray {
        // 编码错误直接抛，不要静默替换成 '?'——那会让密码悄悄变样
        val encoder = Charsets.UTF_8.newEncoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)

        // 直接从 CharArray 编码，全程不产生 String
        val buf = encoder.encode(java.nio.CharBuffer.wrap(this))

        // 先把内容读进 out，再擦中间缓冲
        val out = ByteArray(buf.remaining())
        buf.get(out)

        // 中间缓冲区擦掉（尽力而为）。
        //
        // 注意顺序：必须**先 get 再 fill**。反过来的话 out 里就是零了。
        //
        // hasArray() 是必需的防护：encoder 可能返回 direct buffer，
        // 那种情况调 array() 会抛 UnsupportedOperationException。
        runCatching {
            if (buf.hasArray()) {
                java.util.Arrays.fill(buf.array(), 0.toByte())
            }
        }

        return out
    }

    /** 擦除敏感字节数组。 */
    fun wipe(vararg arrays: ByteArray?) {
        for (a in arrays) a?.fill(0)
    }

    /** 擦除敏感字符数组。 */
    fun wipe(vararg arrays: CharArray?) {
        for (a in arrays) a?.fill('\u0000')
    }
}

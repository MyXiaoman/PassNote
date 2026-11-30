package vault.crypto

/**
 * KDF 参数。
 *
 * 参数写死成常量，不做成用户可配置项——用户可以调低，多半是因为嫌慢，
 * 而"慢"恰恰是抗暴力破解的全部价值。
 */
data class Argon2Params(
    val memoryKib: Int = DEFAULT_MEMORY_KIB,   // 64 MiB
    val iterations: Int = 3,
    val parallelism: Int = 4,
    val saltLength: Int = 16,
    val hashLength: Int = 32,
) {
    init {
        // ---- 下限：防止用户把强度调低 ----
        require(memoryKib >= MIN_MEMORY_KIB) {
            "内存参数过低：$memoryKib KiB，至少 $MIN_MEMORY_KIB"
        }
        require(iterations >= 1) { "迭代次数至少 1" }
        require(parallelism >= 1) { "并行度至少 1" }
        require(saltLength >= 16) { "salt 至少 16 字节" }
        require(hashLength == 16 || hashLength == 24 || hashLength == 32) {
            "hashLength 必须是 16/24/32（AES 密钥长度），当前 $hashLength"
        }

        // ---- 上限：防止恶意库头打 OOM ----
        //
        // ### 为什么必须有上限
        //
        // 这三个值是从**文件头**读出来的（`fromHeaderBytes`）。
        // 攻击者可以构造一个头部写 `memoryKib = 2^31-1` 的文件，
        // 用户一打开就分配 2 TB 内存 → OOM / 系统卡死。
        //
        // 这是密码管理器的经典攻击面：攻击者不需要解开库，
        // 只要让程序崩掉就够了（拒绝服务，甚至诱导用户删库重来）。
        //
        // ### 上限取值
        //
        // 按「**放大后的实际内存占用**」定，不是按「理论上合法」：
        //   memoryKib    256 MiB —— 默认 64 MiB 的 4 倍
        //   iterations   8       —— 默认 3 的 2.7 倍
        //   parallelism  8       —— 超过 CPU 核数没意义
        //
        // 最初定的是 1 GiB / 16 / 16，理由写「高端桌面也不会超过」——
        // 那个判断**忘了这些参数来自外部输入**：攻击者只要把头部 12 字节
        // 写成 0x00100000/16/16（全部通过校验），用户一解锁就 OOM。
        //
        // 而且 Argon2 派生发生在 GCM 认证**之前**，AAD 保护不到这一步——
        // 完全不需要知道主密码就能触发。
        //
        // 注：这几个是**编译期常量**，只约束「明显恶意」的值；
        // 真正按当前设备能力判断的是 `Kdf.argon2id()` 里的运行时堆检查。
        require(memoryKib <= MAX_MEMORY_KIB) {
            "内存参数过大：$memoryKib KiB，上限 $MAX_MEMORY_KIB（疑似恶意文件）"
        }
        require(iterations <= MAX_ITERATIONS) {
            "迭代次数过大：$iterations，上限 $MAX_ITERATIONS（疑似恶意文件）"
        }
        require(parallelism <= MAX_PARALLELISM) {
            "并行度过大：$parallelism，上限 $MAX_PARALLELISM（疑似恶意文件）"
        }
    }

    /** 序列化成库头里那 12 字节（三个 uint32）。 */
    fun toHeaderBytes(): ByteArray = ByteArray(12).also { b ->
        writeInt(b, 0, memoryKib)
        writeInt(b, 4, iterations)
        writeInt(b, 8, parallelism)
    }

    companion object {
        /** 默认内存（64 MiB）。 */
        const val DEFAULT_MEMORY_KIB = 65536

        /** 下限：低于这个强度不足以抵抗离线爆破。 */
        const val MIN_MEMORY_KIB = 8192

        /**
         * 内存上限：256 MiB（默认值 64 MiB 的 4 倍）。
         *
         * ### 为什么不按「理论上合法」定
         *
         * b46 版定的是 1 GiB，理由是「高端桌面跑 Argon2id 也不会超过」。
         * 这个判断忘了一件事：**这些参数来自库文件头部，是外部输入。**
         *
         * 攻击者只需要把 12 字节写成 `0x00100000 / 16 / 16`（全部通过校验），
         * 用户一解锁就会触发：
         *   - 桌面：JVM 尝试分配 1 GiB 堆 → OOM 崩溃
         *   - 安卓：远超单进程堆上限 → 必被 LMK 杀掉
         *
         * 而且 Argon2 派生发生在 GCM 认证**之前**——AAD 保护不到这一步，
         * 也就是说完全不需要知道主密码就能触发。
         *
         * 256 MiB 对正常用户（默认 64 MiB）留了 4 倍余量，
         * 足够「用户手动调高参数」的场景，又不至于一按就崩。
         */
        const val MAX_MEMORY_KIB = 262_144

        /**
         * 迭代次数上限。
         *
         * 默认 3，8 是 2.7 倍。再高就是「宁可卡死也要防爆破」，
         * 而卡死对密码管理器来说等于数据打不开。
         */
        const val MAX_ITERATIONS = 8

        /**
         * 并行度上限。
         *
         * 超过 CPU 核数没有意义（多余线程只是空转），
         * 而线程数超过 CPU 核数在低端机上反而拖慢（上限 8，旧版是 16）。
         */
        const val MAX_PARALLELISM = 8

        fun fromHeaderBytes(b: ByteArray, saltLength: Int, hashLength: Int): Argon2Params {
            require(b.size >= 12) { "头部参数区不足 12 字节，实际 ${b.size}" }
            return Argon2Params(
                memoryKib = readInt(b, 0),
                iterations = readInt(b, 4),
                parallelism = readInt(b, 8),
                saltLength = saltLength,
                hashLength = hashLength,
            )
        }

        private fun writeInt(b: ByteArray, off: Int, v: Int) {
            b[off] = (v ushr 24).toByte()
            b[off + 1] = (v ushr 16).toByte()
            b[off + 2] = (v ushr 8).toByte()
            b[off + 3] = v.toByte()
        }

        private fun readInt(b: ByteArray, off: Int): Int =
            ((b[off].toInt() and 0xFF) shl 24) or
                ((b[off + 1].toInt() and 0xFF) shl 16) or
                ((b[off + 2].toInt() and 0xFF) shl 8) or
                (b[off + 3].toInt() and 0xFF)
    }
}

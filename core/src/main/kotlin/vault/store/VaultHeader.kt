package vault.store

import vault.crypto.AesGcm
import vault.crypto.Argon2Params
import vault.crypto.Kdf

/**
 * vault.db 的头部（明文区）。
 *
 * 结构固定 8 + 2 + 16 + 12 + 2 + 12 + N 字节：
 *
 * ```
 *   magic             8   "VAULT01"
 *   version           2   uint16，库格式版本
 *   argon2_salt      16  派生 KEK 用
 *   argon2_params    12   内存/轮数/并行度（三 uint32）
 *   wrapped_dek_len   2   uint16，被包裹 DEK 的长度
 *   wrapped_dek       N   用 KEK 加密的 DEK（内含它自己的 nonce）
 * ```
 *
 * 注意 `argon2_params` 冗余存在头部，而不是从代码常量读——
 * 这样以后调高默认参数，老库仍然能用它自己的参数解开。
 */
object VaultHeader {

    /**
     * 文件魔数，**必须正好 8 字节**。
     *
     * 这里刻意用 init 块校验长度：曾经写成 "VAULT01"（7 个字符）却按 8 字节解析，
     * 导致把 version 的高字节当成 magic 的第 8 位，读文件全部失败。
     * 字符串长度靠眼睛数不可靠，让程序自己盯着。
     */
    const val MAGIC_LEN = 8
    val MAGIC = "VAULTDB1".toByteArray(Charsets.US_ASCII)

    init {
        require(MAGIC.size == MAGIC_LEN) {
            "MAGIC 必须是 $MAGIC_LEN 字节，实际 ${MAGIC.size}"
        }
    }

    const val FORMAT_VERSION: Int = 1

    const val SALT_LEN = 16
    const val PARAMS_LEN = 12
    const val DEK_LEN = 32
    const val FIXED_LEN = MAGIC_LEN + 2 + SALT_LEN + PARAMS_LEN + 2

    /**
     * 库头的全部信息。
     *
     * @param wrappedDek 用 KEK 加密后的 DEK（含 nonce）
     */
    data class Parts(
        val formatVersion: Int,
        val salt: ByteArray,
        val params: Argon2Params,
        val wrappedDek: ByteArray,
    ) {
        // ByteArray 的 equals/hashCode 是引用比较，这里显式实现，便于测试
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Parts) return false
            return formatVersion == other.formatVersion &&
                salt.contentEquals(other.salt) &&
                params == other.params &&
                wrappedDek.contentEquals(other.wrappedDek)
        }

        override fun hashCode(): Int {
            var r = formatVersion
            r = 31 * r + salt.contentHashCode()
            r = 31 * r + params.hashCode()
            r = 31 * r + wrappedDek.contentHashCode()
            return r
        }
    }

    /** 序列化头部（不含加密区）。 */
    fun encode(parts: Parts): ByteArray {
        require(parts.salt.size == SALT_LEN) { "salt 长度必须是 $SALT_LEN" }
        require(parts.wrappedDek.size in 1..65535) { "wrappedDek 长度非法" }

        val out = java.io.ByteArrayOutputStream(FIXED_LEN + parts.wrappedDek.size)
        out.write(MAGIC)
        out.write(uint16(parts.formatVersion))
        out.write(parts.salt)
        out.write(parts.params.toHeaderBytes())
        out.write(uint16(parts.wrappedDek.size))
        out.write(parts.wrappedDek)
        return out.toByteArray()
    }

    /** 解析头部。头部之后的内容是加密区，由调用方处理。 */
    fun decode(bytes: ByteArray): Pair<Parts, Int> {
        require(bytes.size >= FIXED_LEN) {
            "文件太小，至少 $FIXED_LEN 字节，实际 ${bytes.size}"
        }

        val magic = bytes.copyOfRange(0, MAGIC_LEN)
        require(magic.contentEquals(MAGIC)) {
            "不是 vault.db 文件（magic 不符）"
        }

        var off = MAGIC_LEN
        val formatVersion = readUInt16(bytes, off); off += 2
        require(formatVersion in 1..FORMAT_VERSION) {
            "不支持的库格式版本：$formatVersion（本程序支持到 $FORMAT_VERSION）"
        }

        val salt = bytes.copyOfRange(off, off + SALT_LEN); off += SALT_LEN
        val paramsBytes = bytes.copyOfRange(off, off + PARAMS_LEN); off += PARAMS_LEN
        val params = Argon2Params.fromHeaderBytes(paramsBytes, SALT_LEN, DEK_LEN)

        val dekLen = readUInt16(bytes, off); off += 2
        require(dekLen in 1..65535) { "wrappedDek 长度非法：$dekLen" }
        require(bytes.size >= off + dekLen) {
            "文件被截断：头部声明 wrappedDek 为 $dekLen 字节，但剩余不足"
        }

        val wrappedDek = bytes.copyOfRange(off, off + dekLen); off += dekLen
        return Parts(formatVersion, salt, params, wrappedDek) to off
    }

    /** 组装完整文件：头部 + 加密区。 */
    fun build(parts: Parts, encryptedPayload: ByteArray): ByteArray =
        encode(parts) + encryptedPayload

    /**
     * 拆分完整文件。返回 (头部信息, 头部字节长度, 加密区)。
     */
    fun split(fileBytes: ByteArray): Triple<Parts, Int, ByteArray> {
        val (parts, off) = decode(fileBytes)
        val encrypted = fileBytes.copyOfRange(off, fileBytes.size)
        require(encrypted.isNotEmpty()) { "加密区为空，文件不完整" }
        return Triple(parts, off, encrypted)
    }

    private fun uint16(v: Int): ByteArray = byteArrayOf(
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte(),
    )

    private fun readUInt16(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    /**
     * 用「已经用该 salt 派生好的 KEK」生成新库头。
     *
     * salt 由调用方传入而不是内部生成，是为了让 KEK 与 salt 必然配套：
     * 密钥派生需要 salt，而头部需要记录 salt，这里如果各自生成就会错配。
     */
    fun createWithSalt(
        kek: ByteArray,
        salt: ByteArray,
        params: Argon2Params,
    ): Parts {
        require(salt.size == SALT_LEN) { "salt 长度必须是 $SALT_LEN" }
        val dek = Kdf.randomBytes(DEK_LEN)
        try {
            val wrapped = AesGcm.encrypt(kek, dek)
            return Parts(FORMAT_VERSION, salt, params, wrapped)
        } finally {
            Kdf.wipe(dek)
        }
    }
}

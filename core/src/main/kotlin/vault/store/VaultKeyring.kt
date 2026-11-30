package vault.store

import vault.crypto.AesGcm
import vault.crypto.Argon2Params
import vault.crypto.Kdf
import vault.crypto.KeyDerivation

/**
 * 打开库之后持有的状态：DEK 与头部信息。
 *
 * DEK 是解开所有数据的钥匙，只在内存里存在，用完必须 [close] 擦除。
 * 刻意不实现 Serializable，也不重写 toString——避免误把密钥打进日志。
 */
class VaultKeyring private constructor(
    val parts: VaultHeader.Parts,
    private var dek: ByteArray?,
) {

    val isOpen: Boolean
        get() = dek != null

    /** 取 DEK 的副本。调用方用完要自己擦。 */
    fun requireDek(): ByteArray {
        val d = dek ?: throw IllegalStateException("库已关闭，请重新解锁")
        return d.copyOf()
    }

    /** 用完擦除 DEK。之后任何操作都会抛异常。 */
    fun close() {
        dek?.let { Kdf.wipe(it) }
        dek = null
    }

    companion object {
        /**
         * 直接用已解出的 DEK 构造 keyring。
         *
         * 供生物识别路径使用：那条路径上 DEK 是被平台受保护密钥解开后
         * 直接送过来的，不需要（也不应该）再走一遍主密码派生。
         *
         * 调用方负责擦除传入的 dek 副本——这里会复制一份持有。
         */
        fun fromDek(parts: VaultHeader.Parts, dek: ByteArray): VaultKeyring {
            require(dek.size == VaultHeader.DEK_LEN) {
                "DEK 长度异常：${dek.size}，期望 ${VaultHeader.DEK_LEN}"
            }
            return VaultKeyring(parts, dek.copyOf())
        }

        /**
         * 用主密码打开库头，解出 DEK。
         *
         * 密码错误时 AES-GCM 的 tag 校验失败会抛异常——这正是我们要的。
         * 不要 catch 成其他语义，更不要吞掉。
         */
        fun unlock(parts: VaultHeader.Parts, password: CharArray): VaultKeyring {
            val kdf = KeyDerivation(parts.params)
            val kek = kdf.deriveKek(password, parts.salt)
            try {
                val dek = AesGcm.decrypt(kek, parts.wrappedDek)
                require(dek.size == VaultHeader.DEK_LEN) {
                    "DEK 长度异常：${dek.size}，期望 ${VaultHeader.DEK_LEN}"
                }
                // 交给 keyring 持有；这里不能 wipe，否则刚建好就废了
                return VaultKeyring(parts, dek)
            } finally {
                Kdf.wipe(kek)
            }
        }

        /**
         * 首次创建：生成 salt，派生 KEK，随机 DEK，包裹后返回 keyring。
         */
        fun create(
            password: CharArray,
            params: Argon2Params = Argon2Params(),
        ): VaultKeyring {
            require(password.isNotEmpty()) { "主密码不能为空" }
            val salt = Kdf.randomBytes(VaultHeader.SALT_LEN)
            val kek = KeyDerivation(params).deriveKek(password, salt)
            try {
                // createWithSalt 内部已经生成 DEK、包裹、并擦掉了明文 DEK，
                // 所以这里重新解出一次给 keyring 持有
                val parts = VaultHeader.createWithSalt(kek, salt, params)
                val dek = AesGcm.decrypt(kek, parts.wrappedDek)
                require(dek.size == VaultHeader.DEK_LEN)
                return VaultKeyring(parts, dek)
            } finally {
                Kdf.wipe(kek)
            }
        }
    }
}

package vault.store

import kotlinx.serialization.json.Json
import vault.crypto.AesGcm
import vault.crypto.Argon2Params
import vault.crypto.Kdf
import vault.crypto.KeyDerivation
import vault.model.VaultPayload

/**
 * 把 [VaultPayload] 读写成一个加密文件。
 *
 * 顺序永远是：**先序列化成 JSON，再加密**。明文绝不落盘。
 * 刻意不提供「导出明文」方法——需要的场景另行实现并要求二次确认。
 */
class VaultFile(private val json: Json = defaultJson) {



    companion object {
        val defaultJson = Json {
            prettyPrint = false
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

        /**
         * 库文件大小上限：**12 MiB**（见下方「为什么是 12 MiB」）。
         *
         * ### 为什么必须有
         *
         * 库文件是**从 WebDAV 下载的**，属于外部输入。
         * 而两端的读取都是 `dbFile.readBytes()` ——
         * 先把整个文件读进内存，再在 `split()` 里 `copyOfRange`
         * 复制一份，解密时再复制一份。
         *
         * 一个 500 MB 的文件会在解析前就吃掉 1 GB 以上。
         * 攻击者只要能往那个目录写（或中间人篡改），
         * 就能让客户端先 OOM；而按取舍 #1，失败一律报「主密码不对」，
         * 用户会以为库坏了，可能删库重来。
         *
         * ### 为什么是 12 MiB（而不是最初定的 64 MiB）
         *
         * 1 万个密码条目约 3–5 MB，12 MiB 是 2.4–4 倍余量——正常库碰不到。
         *
         * 最初定 64 MiB 时只算了「文件本身多大」，**忘了读入后的复制系数**：
         *
         * ```
         * JSON String → toByteArray → 解密输出 → 解析树 → split 切片
         * 峰值约 5 份
         * ```
         *
         * | 上限 | ×5 峰值 | 低端安卓（heap 128 MiB，允许一半 = 64 MiB）|
         * |---|---|---|
         * | 64 MiB | 320 MiB | ✗ 必 OOM |
         * | 16 MiB | 80 MiB | ✗ 仍然超 |
         * | **12 MiB** | **60 MiB** | **✓ 过** |
         *
         * 所以上限必须按「放大后的峰值」定，不是按文件大小定。
         */
        const val MAX_VAULT_BYTES: Long = 12L * 1024 * 1024

        /**
         * 检查文件大小；超限直接抛，**不读入内存**。
         *
         * 调用方必须在 `readBytes()` **之前**调这个——
         * 读完之后再检查就没意义了，内存已经吃掉了。
         */
        fun checkSize(sizeBytes: Long) {
            require(sizeBytes <= MAX_VAULT_BYTES) {
                "库文件过大：$sizeBytes 字节，上限 $MAX_VAULT_BYTES。" +
                    "这个文件可能已损坏，或不是 PassNote 的库文件。"
            }
        }

        /** 已读入内存的字节数组的等价检查（用于 WebDAV 下载路径）。 */
        fun checkSize(bytes: ByteArray) {
            checkSize(bytes.size.toLong())
        }
    }

    /**
     * 头部 AAD：把 salt、Argon2 参数、格式版本绑进加密校验。
     *
     * 这样攻击者没法只替换 salt 或参数而保留原密文——解密会因 AAD 不符失败。
     * 这是防「换头攻击」的关键。
     */
    private fun headerAad(parts: VaultHeader.Parts): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(parts.salt)
        out.write(parts.params.toHeaderBytes())
        out.write(byteArrayOf(
            ((parts.formatVersion ushr 8) and 0xFF).toByte(),
            (parts.formatVersion and 0xFF).toByte(),
        ))
        return out.toByteArray()
    }

    /**
     * 加密并序列化整个库。
     *
     * 返回完整文件字节（头部 + 加密区）。
     */
    fun write(keyring: VaultKeyring, payload: VaultPayload): ByteArray {
        val dek = keyring.requireDek()
        try {
            val plain = json.encodeToString(VaultPayload.serializer(), payload)
            val plainBytes = plain.toByteArray(Charsets.UTF_8)
            try {
                val aad = headerAad(keyring.parts)
                val encrypted = AesGcm.encrypt(dek, plainBytes, aad)
                return VaultHeader.build(keyring.parts, encrypted)
            } finally {
                plainBytes.fill(0)
            }
        } finally {
            Kdf.wipe(dek)
        }
    }

    /**
     * 解密并反序列化。
     *
     * @param filename 仅用于报错信息
     */
    fun read(filename: String, fileBytes: ByteArray, keyring: VaultKeyring): VaultPayload {
        val (parts, _, encrypted) = VaultHeader.split(fileBytes)

        // 头部必须与 keyring 配套，否则说明不是同一个库。
        //
        // 这里刻意用一个**专门的异常类型**而不是 require：
        // 「salt 不同」有两种完全不同的原因，必须让上层能区分——
        //
        // 1. 真的拿错了文件（用户选错库）→ 该报错
        // 2. **远端的主密码被改过** → 该提示用户输入新密码
        //
        // 之前统一抛 IllegalArgumentException，上层只能靠字符串匹配，
        // 脆而且没法给用户正确的引导。
        if (!parts.salt.contentEquals(keyring.parts.salt)) {
            throw SaltMismatchException(
                "$filename 的主密码与当前不一致（salt 不同）。" +
                    "如果这是同步来的库，说明别的设备改过主密码。"
            )
        }

        val dek = keyring.requireDek()
        try {
            val aad = headerAad(parts)
            val plain = AesGcm.decrypt(dek, encrypted, aad)
            try {
                val text = plain.toString(Charsets.UTF_8)
                // 走 SchemaMigration 而不是直接 decodeFromString：
                // 它会先探版本号，遇到「更新的库」明确拒绝，
                // 而不是硬读之后被旧版本程序悄悄抹掉数据。
                return when (val r = vault.model.SchemaMigration.decode(json, text)) {
                    is vault.model.SchemaMigration.Result.Ok -> r.payload
                    is vault.model.SchemaMigration.Result.TooNew -> throw IllegalStateException(
                        "这个库是用更新版本（V${r.vaultVersion}）的程序建的，" +
                            "当前程序只支持到 V${r.appVersion}。请升级程序后再打开——" +
                            "强行用旧版本打开会导致新版本的数据丢失。"
                    )
                    is vault.model.SchemaMigration.Result.Failed -> throw IllegalStateException(r.reason)
                }
            } finally {
                plain.fill(0)
            }
        } finally {
            Kdf.wipe(dek)
        }
    }

    /**
     * 新建一个空库，返回 (keyring, 完整文件字节)。
     *
     * 注意返回的字节必须是**完整文件**（头部 + 加密的空 payload），
     * 否则写出去的文件没有加密区，下次读会报 magic 或截断错误。
     */
    fun createNew(
        password: CharArray,
        params: Argon2Params = Argon2Params(),
    ): Pair<VaultKeyring, ByteArray> {
        val keyring = VaultKeyring.create(password, params)
        val bytes = try {
            write(keyring, VaultPayload())
        } catch (e: Throwable) {
            keyring.close()
            throw e
        }
        return keyring to bytes
    }

fun changePassword(
    keyring: VaultKeyring,
    payload: VaultPayload,
    newPassword: CharArray,
    params: Argon2Params = Argon2Params(),
): Pair<VaultKeyring, ByteArray> {
    require(newPassword.isNotEmpty()) { "新主密码不能为空" }

    // 取出当前 DEK——它是数据的真正钥匙，改密码时**保持不变**
    val dek = keyring.requireDek()
    try {
        // 新 salt：每次改密码都换，避免旧 salt 泄漏带来的风险累积
        val newSalt = Kdf.randomBytes(VaultHeader.SALT_LEN)

        // 新 KEK：用新密码 + 新 salt 派生
        val newKek = KeyDerivation(params).deriveKek(newPassword, newSalt)
        try {
            // 用新 KEK 包裹**同一个 DEK**
            val newWrapped = AesGcm.encrypt(newKek, dek)

            val newParts = VaultHeader.Parts(
                formatVersion = keyring.parts.formatVersion,
                salt = newSalt,
                params = params,
                wrappedDek = newWrapped,
            )

            // 新 keyring：持有同一个 DEK，但头部是新的
            val newKeyring = VaultKeyring.fromDek(newParts, dek)

            // 用新头部重加密数据（AAD 变了，必须重来）
            val newBytes = write(newKeyring, payload)

            return newKeyring to newBytes
        } finally {
            Kdf.wipe(newKek)
        }
    } finally {
        // 自己的副本擦掉；keyring 里那份不归我们管
        Kdf.wipe(dek)
    }
}

    /**
     * 把本地库对齐到「远端已经改过主密码」的新状态。
     *
     * ### 使用场景
     *
     * A 设备改了主密码并同步 → B 设备拿着旧密码来同步，
     * 读远端库时抛 [SaltMismatchException]。
     * 用户输入新密码后调这个方法。
     *
     * ### 为什么可以这么做（关键）
     *
     * 改密码时 **DEK 是不变的**（见 [changePassword]）。
     * 所以远端的新头部里包裹的 DEK，**和本地正在用的 DEK 是同一个**。
     *
     * 于是不需要重新同步数据、也不需要重新录生物识别：
     * 1. 用新密码解开远端头部 → 拿到远端 parts + DEK
     * 2. 校验这个 DEK 和本地 DEK 相同（不同就说明是完全两个库，拒绝）
     * 3. 用远端 parts 重写本地文件（AAD 变了，数据要重加密一次）
     * 4. 本地 keyring 换用远端 parts
     *
     * @param remoteBytes 从远端拉下来的完整库文件
     * @param newPassword 用户输入的**新**主密码
     * @param localKeyring 本地当前（用旧密码解开的）keyring
     * @param localPayload 本地当前数据
     * @return 新 keyring + 新文件字节；密码不对或不是同一个库时返回 null
     */
    fun alignWithRemote(
        remoteBytes: ByteArray,
        newPassword: CharArray,
        localKeyring: VaultKeyring,
        localPayload: VaultPayload,
    ): Pair<VaultKeyring, ByteArray>? {
        // 1. 用新密码解远端
        val remoteParts = runCatching {
            VaultHeader.decode(remoteBytes).first
        }.getOrNull() ?: return null

        val remoteRing = runCatching {
            VaultKeyring.unlock(remoteParts, newPassword)
        }.getOrNull() ?: return null

        try {
            val remoteDek = remoteRing.requireDek()
            val localDek = localKeyring.requireDek()
            try {
                // 2. DEK 必须相同——不同说明这压根不是同一个库，
                //    这种情况绝不能"对齐"，那会把两个库混在一起
                if (!remoteDek.contentEquals(localDek)) return null

                // 3. 用远端 parts 重写本地数据
                val newRing = VaultKeyring.fromDek(remoteParts, remoteDek)
                val newBytes = write(newRing, localPayload)
                return newRing to newBytes
            } finally {
                Kdf.wipe(remoteDek)
                Kdf.wipe(localDek)
            }
        } finally {
            remoteRing.close()
        }
    }
}

/**
 * 库的主密码和当前 keyring 不一致。
 *
 * 最常见的场景：另一台设备改了主密码并同步上去了，
 * 本机拿着旧密码解远端库——这时不该报「文件损坏」，
 * 而该提示用户输入新密码。
 */
class SaltMismatchException(message: String) : IllegalStateException(message)

/**
 * 改主密码。
 *
 * ### 为什么不需要重新加密全部数据
 *
 * 结构是「密码 → KEK → 包裹 DEK → 用 DEK 加密数据」。
 * 主密码只负责解开 DEK，**数据本身用的是 DEK**。
 * 所以改密码 = 换一把 KEK 重新包同一个 DEK。
 *
 * 附带好处：生物识别（Windows Hello / 安卓指纹）绑的是 DEK 不是密码，
 * 改完密码它们照样能用，不用重新录。
 *
 * ### 但 salt 变了，数据还是要重加密
 *
 * `headerAad()` 把 salt 绑进了 AAD（防换头攻击）。
 * 换 salt → AAD 变 → 旧密文解不开。所以必须重新加密一遍。
 *
 * 一个密码库的数据量通常只有几 KB，重加密耗时可以忽略。
 * **这个安全设计不该为了省事砍掉。**
 *
 * ### 调用方必须做的事
 *
 * 1. **先验证旧密码**（用 [VaultKeyring.unlock] 试一次）。
 *    本方法只负责「换钥匙」，不做身份验证——职责分开，
 *    这样以后加二次验证（C1）不用改这里。
 * 2. **先备份库文件**。中途失败会导致旧密码打不开、新密码也打不开。
 * 3. 拿到返回值后原子写入磁盘，并换用新的 keyring。
 *
 * @return (新 keyring, 新的完整文件字节)
 */
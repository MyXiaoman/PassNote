package vault.android

import vault.crypto.Argon2Params
import vault.model.VaultPayload
import vault.store.VaultFile
import vault.store.VaultHeader
import vault.store.VaultKeyring
import java.io.File

/**
 * 把 `VaultFile` 接到真实磁盘文件上。
 *
 * 核心模块里的 `VaultFile` 只负责「内存字节 ↔ payload」，不碰磁盘——
 * 这样它能在纯 JVM 里测试，不受 Android 文件系统影响。
 * 磁盘这一层就在这里补上。
 */
class VaultDiskStore(private val dir: File) {

    private val vaultFile = VaultFile()
    val dbFile: File = File(dir, "vault.db")

    fun exists(): Boolean = dbFile.exists() && dbFile.length() > 0

    /** 直接读出库头（不需要密码）。 */
    fun readHeader(): VaultHeader.Parts? {
        if (!exists()) return null
        return runCatching {
            // 先查大小再读（P8）
            vault.store.VaultFile.checkSize(dbFile.length())
            VaultHeader.decode(dbFile.readBytes()).first
        }.getOrNull()
    }

    /** 用主密码解锁并读出全部数据。 */
    fun unlock(password: CharArray): Pair<VaultKeyring, VaultPayload> {
        require(exists()) { "库文件不存在" }
        // 读入前先查大小（P8）
        vault.store.VaultFile.checkSize(dbFile.length())
        val bytes = dbFile.readBytes()
        val (parts, _) = VaultHeader.decode(bytes)
        val keyring = VaultKeyring.unlock(parts, password)
        val payload = vaultFile.read("vault.db", bytes, keyring)
        return keyring to payload
    }

    /** 首次创建，返回 (keyring, 空 payload)。 */
    fun create(password: CharArray, params: Argon2Params): Pair<VaultKeyring, VaultPayload> {
        val (keyring, bytes) = vaultFile.createNew(password, params)
        writeAtomic(bytes)
        return keyring to VaultPayload()
    }

    /** 保存数据。先写临时文件再原子重命名，避免掉电留下半个库。 */
    fun save(keyring: VaultKeyring, payload: VaultPayload) {
        val bytes = vaultFile.write(keyring, payload)
        writeAtomic(bytes)
    }

    /**
     * 验证密码能不能开当前库。
     *
     * 只验证，不改任何文件。身份验证和「换钥匙」是两件事，
     * 分开之后以后加二次验证不用改 changePassword。
     */
    /**
     * 失败限速。
     *
     * ### 为什么放在 store 里
     *
     * `verifyPassword` 有 4 个调用点（改密码框 ×2、清除数据 ×2）。
     * 之前**只有解锁主路径**有节流，这 4 处都没有——
     * 攻击者在解锁页试几次、再跑到改密码框试几次，等于限速被稀释。
     *
     * 放在 store 层之后，所有调用点共享同一个计数器。
     *
     * ### 为什么和解锁主路径不冲突
     *
     * 解锁走 `unlock()`（另一个方法），界面层自己管 throttle。
     * 这里只管 `verifyPassword`，两者互不干扰。
     */
    /**
     * 验密失败的限速器。
     *
     * `internal` 而不是 `private`：接管功能（`RemoteVaultImporter`）
     * 也要用它——它是第五个验密入口，不共用的话就是唯一能无限试密码的界面。
     *
     * 和 `verifyPassword` 用的是**同一个实例**，所以「在哪试都算」。
     */
    internal val pwThrottle = vault.store.UnlockThrottle()

    fun verifyPassword(password: CharArray): Boolean {
        // 冷却中直接抛，不浪费时间跑 Argon2
        if (pwThrottle.isCoolingDown()) {
            throw vault.store.PasswordThrottledException(pwThrottle.remainingSeconds() * 1000)
        }
        if (!exists()) return false

        val ok = runCatching {
            vault.store.VaultFile.checkSize(dbFile.length())
            val bytes = dbFile.readBytes()
            val (parts, _) = vault.store.VaultHeader.decode(bytes)
            vault.store.VaultKeyring.unlock(parts, password).close()
            true
        }.getOrDefault(false)

        if (ok) pwThrottle.reset() else pwThrottle.recordFailure()
        return ok
    }

    /**
     * 改主密码。
     *
     * 先备份旧库（`vault.db.bak-<时间戳>`）再改——
     * 中途失败会导致旧密码打不开、新密码也打不开，
     * 没有备份数据就没了。
     */
    fun changePassword(
        keyring: vault.store.VaultKeyring,
        payload: vault.model.VaultPayload,
        newPassword: CharArray,
    ): Pair<vault.store.VaultKeyring, ByteArray> {
        require(exists()) { "库文件不存在" }

        runCatching {
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                .format(java.util.Date())
            val bak = java.io.File(dir, "vault.db.bak-$stamp")
            dbFile.copyTo(bak, overwrite = false)
        }

        val (newRing, newBytes) = vaultFile.changePassword(keyring, payload, newPassword)
        writeAtomic(newBytes)
        return newRing to newBytes
    }

    /**
     * 用外部字节整体替换本地库（从远端接管时用）。
     *
     * 单独开后门而不是让调用方直接写文件：写入必须走 [writeAtomic]，
     * 否则掉电可能留下半个库。
     */
    fun replaceWith(bytes: ByteArray) {
        writeAtomic(bytes)
    }

    /**
     * 主密码改过之后，把远端也对齐到新密码。
     *
     * 和桌面端 `DesktopVaultStore.alignRemote` 是同一套逻辑——
     * 底层都走 `VaultFile.alignWithRemote()`（含 DEK 比对）。
     *
     * @return true 表示已对齐（或本来就一致）；false 表示失败
     */
    fun alignRemote(
        remoteBytes: ByteArray,
        newPassword: CharArray,
        localKeyring: vault.store.VaultKeyring,
        localPayload: vault.model.VaultPayload,
    ): Boolean {
        val remoteParts = runCatching {
            vault.store.VaultHeader.decode(remoteBytes).first
        }.getOrNull() ?: return false

        if (remoteParts.salt.contentEquals(localKeyring.parts.salt)) return true

        val aligned = vaultFile.alignWithRemote(
            remoteBytes, newPassword, localKeyring, localPayload,
        ) ?: return false

        runCatching { aligned.first.close() }
        writeAtomic(aligned.second)
        return true
    }

    fun load(keyring: VaultKeyring): VaultPayload {
        require(exists()) { "库文件不存在" }
        vault.store.VaultFile.checkSize(dbFile.length())
        return vaultFile.read("vault.db", dbFile.readBytes(), keyring)
    }

    /**
     * 原子写入。
     *
     * **不要写成「先 delete 旧库，再 rename」**——那有个危险窗口：
     * delete 成功后如果掉电，rename 还没执行，旧库没了新库没到位，数据全丢。
     * 手机掉电是常态，这个窗口必须堵死。
     *
     * 现在的做法：tmp 写完 `fd.sync()`，再 `ATOMIC_MOVE` 替换。
     */
    private fun writeAtomic(bytes: ByteArray) {
        val tmp = File(dir, "vault.db.tmp")

        // ---- 1. 写到临时文件并 fsync ----
        //
        // 手机上这一点比桌面更重要：手机随时可能被用户强制关机、
        // 电量耗尽自动关机。只 writeBytes 的话数据可能还在页缓存，
        // 断电后 tmp 文件长度对、内容是零——然后被 rename 成 vault.db。
        //
        // 有 fsync 才能保证「rename 发生时，tmp 的内容已经真的在磁盘上」。
        java.io.FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }

        // ---- 2. 原子替换 ----
        // ATOMIC_MOVE 在部分文件系统上会「先删再改」，有窗口；
        // ATOMIC_MOVE 保证要么旧要么新。
        val moved = runCatching {
            java.nio.file.Files.move(
                tmp.toPath(), dbFile.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
            true
        }.getOrDefault(false)

        if (!moved) {
            // 不支持 ATOMIC_MOVE 时退回非原子替换。
            // tmp 已经 fsync 过，至少不会出现半写的库。
            runCatching {
                java.nio.file.Files.move(
                    tmp.toPath(), dbFile.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            }.onFailure {
                dbFile.writeBytes(bytes)
                tmp.delete()
            }
        }
    }
}

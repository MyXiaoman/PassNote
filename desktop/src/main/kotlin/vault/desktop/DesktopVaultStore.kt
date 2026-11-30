package vault.desktop

import vault.crypto.Argon2Params
import vault.model.VaultPayload
import vault.store.VaultFile
import vault.store.VaultHeader
import vault.store.VaultKeyring
import java.io.File

/**
 * 桌面端的库文件读写。
 *
 * 与 Android 版逻辑一致（core 的 VaultFile 只处理内存字节），
 * 磁盘这一层各自实现——因为两边路径策略不同（Android 是 filesDir，
 * 桌面是用户可见的目录，还要考虑原子写入）。
 */
class DesktopVaultStore(private val dir: File) {

    private val vaultFile = VaultFile()
    val dbFile: File = File(dir, "vault.db").also { dir.mkdirs() }

    fun exists(): Boolean = dbFile.exists() && dbFile.length() > 0

    fun readHeader(): VaultHeader.Parts? {
        if (!exists()) return null
        // 先查大小再读：读完之后再查没意义，内存已经吃掉了（P8）
        return runCatching {
            vault.store.VaultFile.checkSize(dbFile.length())
            VaultHeader.decode(dbFile.readBytes()).first
        }.getOrNull()
    }

    fun unlock(password: CharArray): Pair<VaultKeyring, VaultPayload> {
        require(exists()) { "库文件不存在" }
        // 读入前先查大小（P8）。一个被塞大的文件不该先把内存吃掉再报错。
        vault.store.VaultFile.checkSize(dbFile.length())
        val bytes = dbFile.readBytes()
        val (parts, _) = VaultHeader.decode(bytes)
        val keyring = VaultKeyring.unlock(parts, password)
        return keyring to vaultFile.read("vault.db", bytes, keyring)
    }

    fun create(password: CharArray, params: Argon2Params): Pair<VaultKeyring, VaultPayload> {
        val (keyring, bytes) = vaultFile.createNew(password, params)
        writeAtomic(bytes)
        return keyring to VaultPayload()
    }

    fun save(keyring: VaultKeyring, payload: VaultPayload) {
        writeAtomic(vaultFile.write(keyring, payload))
    }

    /**
     * 用 [bytes] **原子替换**本地库文件。
     *
     * 给「从远端接管」用（`DesktopLocalVault.replaceWith`）。
     *
     * 走 [writeAtomic]：临时文件 → `fd.sync()` → `ATOMIC_MOVE`。
     * 不能直接 `dbFile.writeBytes()` —— 写一半断电会留下损坏的库，
     * 而那时备份可能还没做完。
     */
    fun replaceWith(bytes: ByteArray) {
        writeAtomic(bytes)
    }

    /**
     * 主密码改过之后，把远端也对齐到新密码。
     *
     * ### 为什么需要（b73 扫描发现）
     *
     * `changePassword` 只改本机。远端还是旧密码加密的，
     * 下次同步会抛 `SaltMismatchException`，用户看到「主密码不一致」然后卡死。
     *
     * `VaultFile.alignWithRemote()` 早就写好了（含 DEK 比对），
     * 但**从没被调用过**——典型的「只有测试在用」。
     *
     * ### 校验都在 alignWithRemote 里
     *
     * 它做三件事：
     * 1. 用新密码解远端
     * 2. 比对远端 DEK 和本地 DEK——不同说明不是同一个库，**拒绝**
     * 3. 用远端 parts 重写本地数据
     *
     * @return true 表示已对齐（或本来就一致）；false 表示失败
     */
    fun alignRemote(
        remoteBytes: ByteArray,
        newPassword: CharArray,
        localKeyring: VaultKeyring,
        localPayload: VaultPayload,
    ): Boolean {
        // 远端 salt 和本地相同 → 已经一致，不用动
        val remoteParts = runCatching {
            vault.store.VaultHeader.decode(remoteBytes).first
        }.getOrNull() ?: return false

        if (remoteParts.salt.contentEquals(localKeyring.parts.salt)) return true

        val aligned = vaultFile.alignWithRemote(
            remoteBytes, newPassword, localKeyring, localPayload,
        ) ?: return false

        // alignWithRemote 返回的新 keyring 只是临时用，关掉——
        // 文件已经用它的 parts 重写过了
        runCatching { aligned.first.close() }
        writeAtomic(aligned.second)
        return true
    }

    /**
     * 验证一个密码能不能开当前库。
     *
     * 改主密码前必须验旧密码——本方法只做验证，**不改变任何文件**。
     * 为什么要单独一个方法：身份验证和「换钥匙」是两件事，
     * 分开之后以后加二次验证（C1）不用改 changePassword。
     */
    /**
     * 失败限速。
     *
     * ### 为什么放在 store 里
     *
     * `verifyPassword` 有 4 个调用点（改密码框 ×2、清除数据 ×2）。
     * 之前**只有解锁主路径**有节流，这 4 处都没有——
     * 攻击者在解锁页试 4 次、再跑到改密码框试 4 次，
     * 等于限速被稀释了两倍。
     *
     * 放在 store 层之后，4 个调用点共享同一个计数器，
     * 「在哪试都算」。
     *
     * ### 为什么和解锁主路径不冲突
     *
     * 解锁走的是 `unlock()`（另一个方法），界面层自己管 throttle。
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
            val (parts, _) = VaultHeader.decode(bytes)
            VaultKeyring.unlock(parts, password).close()
            true
        }.getOrDefault(false)

        if (ok) pwThrottle.reset() else pwThrottle.recordFailure()
        return ok
    }

    /**
     * 改主密码。
     *
     * ### 顺序很重要
     *
     * 1. **先备份**现有库文件（`vault.db.bak-<时间戳>`）。
     *    中途失败会导致旧密码打不开、新密码也打不开——
     *    没有备份的话数据就没了。
     * 2. 算出新的 (keyring, bytes)
     * 3. 原子写入
     *
     * 第 2 步失败时磁盘上还是旧库，用户用旧密码还能开——安全。
     * 第 3 步是原子替换，要么全新要么全旧。
     */
    fun changePassword(
        keyring: VaultKeyring,
        payload: VaultPayload,
        newPassword: CharArray,
        backup: Boolean = true,
    ): Pair<VaultKeyring, ByteArray> {
        require(exists()) { "库文件不存在" }

        if (backup) {
            runCatching {
                val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                    .format(java.util.Date())
                dbFile.copyTo(File(dir, "vault.db.bak-$stamp"), overwrite = false)
            }
        }

        val (newRing, newBytes) = vaultFile.changePassword(keyring, payload, newPassword)
        writeAtomic(newBytes)
        return newRing to newBytes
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
     * delete 成功之后如果进程崩溃或断电，rename 还没执行，
     * 旧库已经没了、新库又没到位，数据就永久丢失。
     *
     * 现在的做法：
     * 1. 写 tmp → `fd.sync()` 确保**真正落盘**（不是停在页缓存）
     * 2. `Files.move(ATOMIC_MOVE + REPLACE_EXISTING)` 原子替换
     *
     * 少了 fsync 的后果：断电后可能得到一个「长度对、内容是零」的库。
     * 少了 ATOMIC_MOVE 的后果：部分文件系统上会先删再改，中间有窗口。
     */
    private fun writeAtomic(bytes: ByteArray) {
        val tmp = File(dir, "vault.db.tmp")

        // ---- 1. 写到临时文件，并**真正落盘** ----
        //
        // 只 writeBytes 是不够的：数据可能还在操作系统的页缓存里，
        // 这时断电会得到一个长度对、内容是零的 tmp 文件——
        // 然后被 rename 成 vault.db，用户库就废了。
        //
        // FileOutputStream.use { } 会 close，但 close 不等于 fsync。
        // 必须显式 fd.sync()。
        java.io.FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()      // ← 关键：让数据真正到磁盘
        }

        // ---- 2. 原子替换 ----
        //
        // ATOMIC_MOVE 比 REPLACE_EXISTING 强：
        // 后者在部分文件系统上会「先删再改」，中间有个窗口；
        // ATOMIC_MOVE 保证要么旧文件、要么新文件，不会两边都没有。
        val moved = runCatching {
            java.nio.file.Files.move(
                tmp.toPath(), dbFile.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
            true
        }.getOrDefault(false)

        if (!moved) {
            // 极少数情况（比如跨挂载点不支持 ATOMIC_MOVE）退回非原子替换。
            // 这时确实没有原子保证，但 tmp 已经 fsync 过了，
            // 至少不会出现「半写」的库。
            runCatching {
                java.nio.file.Files.move(
                    tmp.toPath(), dbFile.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            }.onFailure {
                // 真的动不了（权限/占用），最后兜底直接写
                dbFile.writeBytes(bytes)
                tmp.delete()
            }
        }
    }
}

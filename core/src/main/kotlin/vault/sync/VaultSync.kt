package vault.sync

import vault.merge.VaultMerger
import vault.merge.VaultMergeOutcome
import vault.model.VaultPayload
import vault.store.VaultFile
import vault.store.VaultKeyring

/**
 * 同步结果。
 */
sealed class SyncResult {
    /** 本地没有变化，远端也没变化，什么都没做。 */
    data object NoChange : SyncResult()

    /** 从远端拉取并合并进本地。 */
    data class Pulled(val merged: VaultMergeOutcome, val remoteVersion: String?) : SyncResult()

    /** 把本地推到远端（远端为空或本地更新）。 */
    data class Pushed(val remoteVersion: String?) : SyncResult()

    /** 双向合并并推送。 */
    data class Merged(val outcome: VaultMergeOutcome, val remoteVersion: String?) : SyncResult()

    /** 别人正在写（423）。这次跳过，等下一轮。 */
    data object SkippedLocked : SyncResult()

    /**
     * 远端已更新成功，但**本地**写入失败。
     *
     * 数据没丢（远端有），下次同步会重新拉下来合并。
     * 但必须告诉用户：他看到的「同步失败」其实只是本地没保存，
     * 而不是同步没做成。
     */
    data class LocalWriteFailed(
        val underlying: SyncResult,
        val reason: String,
    ) : SyncResult()
}

/**
 * 同步配置。
 */
data class SyncConfig(
    /**
     * 库文件在 WebDAV 上的路径，例如 `/Passwords/vault.db`。
     *
     * **默认空串 = 未配置。** 原来这里写的是作者本人 NAS 上的路径，
     * 那既是隐私问题，也是功能错误——别人的服务器上没有那个目录。
     * 调用方必须显式给值（见 [forDirectory]）。
     */
    val vaultPath: String = "",

    /** 历史版本目录。默认空串，同上。 */
    val historyDir: String = "",

    /**
     * 互斥锁文件路径。**必须是一个独立文件，不能锁库文件本身。**
     *
     * 实测这台服务器的怪癖：给库文件加 LOCK 之后，
     * `MOVE tmp -> vault.db` 会返回 423，哪怕你就是持锁人。
     * 而锁一个独立的哨兵文件则完全正常：主文件不受影响，
     * 两台设备抢这把锁也能正确互斥（第二台 423）。
     */
    val lockPath: String = "",

    /** 保留几份历史版本。 */
    val keepHistory: Int = 5,

    /** 锁超时秒数。 */
    val lockTimeoutSeconds: Int = 600,

    /** 遇到 423 时的重试次数与间隔。 */
    val retryOnLocked: Int = 3,
    val retryDelaysMs: List<Long> = listOf(2_000, 5_000, 10_000),

    /** 临时文件后缀。 */
    val tmpSuffix: String = ".tmp",
) {

    companion object {
        /**
         * 从「目录名」构造三个路径。
         *
         * 用户只需要给出一个目录（比如 `Passwords`），其余三个文件名固定。
         * 这样界面里不用让用户填三个路径——填多了必然填错。
         *
         * @param directory 服务器上的目录，形如 `/Passwords` 或 `Passwords`。
         *                  会自动补前导斜杠、去掉尾部斜杠。
         */
        fun forDirectory(directory: String): SyncConfig {
            val dir = "/" + directory.trim().trim('/')
            return SyncConfig(
                vaultPath = "$dir/vault.db",
                historyDir = "$dir/history",
                lockPath = "$dir/.sync.lock",
            )
        }
    }
}

/**
 * 同步主流程。
 *
 * 严格按规格 6.2 实现，核心是：
 *
 * ```
 * LOCK → GET → 三方合并 → PUT 到 tmp → MOVE 覆盖 → UNLOCK
 * ```
 *
 * 为什么不用 `If-Match` 做乐观锁：**实测这台服务器完全忽略 If-Match**
 * （用根本不存在的假 ETag 发 PUT，服务器返回 201 并覆盖成功）。
 * 用它做并发保护会静默丢数据。
 *
 * 为什么先 PUT 到 tmp 再 MOVE：直接 PUT 覆盖正式文件时，中途断网
 * 会在服务器上留下半个损坏的库——下次同步可能连读都读不出来。
 * MOVE 在同文件系统内是原子的，最坏情况只留一个垃圾 tmp 文件。
 */
class VaultSync(
    private val client: WebDavClient,
    private val config: SyncConfig = SyncConfig(),
    private val file: VaultFile = VaultFile(),
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
) {

    private companion object {
        /**
         * 归档文件名用的时间戳格式。
         *
         * 提到这里是为了复用：`DateTimeFormatter` **是线程安全的**，
         * 不需要每次新建（原来每轮同步至少建两次）。
         *
         * 用 UTC 而不是本地时区：归档文件名要跨设备可比，
         * 两台设备在不同时区时本地时间会打架。
         */
        val STAMP_FORMAT: java.time.format.DateTimeFormatter =
            java.time.format.DateTimeFormatter
                .ofPattern("yyyyMMdd-HHmmss")
                .withZone(java.time.ZoneOffset.UTC)
    }


    /**
     * 执行一次同步。
     *
     * @param local      当前本地 payload
     * @param keyring    已解锁的 keyring（用于加解密）
     * @param writeLocal 把合并结果写回本地存储的回调
     */
    fun sync(
        local: VaultPayload,
        keyring: VaultKeyring,
        writeLocal: (VaultPayload) -> Unit,
    ): SyncResult = doSync(local, keyring, writeLocal)

    private fun doSync(
        local: VaultPayload,
        keyring: VaultKeyring,
        writeLocal: (VaultPayload) -> Unit,
    ): SyncResult {
        // 每次同步重置归档状态。默认 true（没归档需求时不算失败）。
        lastArchiveOk = true

        val path = config.vaultPath
        val tmpPath = path + config.tmpSuffix

        ensureDirectories()

        // 每次同步都清一次历史版本（S10）。
        //
        // 为什么不能只在 archiveOldVersion 里清：
        // 如果这台设备一直是"最新的那台"（远端没有比本地旧的内容），
        // 就永远不会归档，于是 history 永远不被清理——
        // 而恰恰是长期使用的那台设备最容易把 history 撑大。
        //
        // ### 为什么挪到抢锁之后
        //
        // 原来这行在 `lockSentinel()` 之前。两台设备并发同步时，
        // 会**在锁外同时删 history 里的文件**——一个删、另一个
        // 正在读，可能读到半个文件。
        //
        // 下面挪到了锁内。

        // 远端不存在？这时也要抢锁。
        //
        // 原来这里直接 put + move，理由是「没人在写一个不存在的文件」。
        // 但两台设备**同时首推**时：
        //   A stat → null，B stat → null（都还没推）
        //   A put tmp → move（成功）
        //   B put tmp → move（overwrite=false）→ 服务器回 412/409
        //
        // B 的用户看到「同步失败」，得再点一次才行。
        // 加锁之后，B 会等 A 释放，然后重新 stat 发现远端已存在，
        // 走正常的合并路径。
        val remoteStat = client.stat(path)

        // ---- 锁只抢一次，token 一路带下去 ----
        //
        // 原来的写法是「首推分支抢一把锁、发现远端已有就释放、
        // 然后主流程再抢一把」。这里有三个毛病：
        //
        // 1. 双重 UNLOCK：分支里显式解一次，finally 又解一次，
        //    第二次对已释放的锁回 409/412，被 runCatching 吞掉
        // 2. 竞态窗口：「释放」和「重新抢」之间锁是空的，
        //    另一台设备可能在这段窗口里抢先推送
        // 3. 最坏情况：这中间锁被长期占住，lockSentinel 的 3 次重试用尽，
        //    用户看到「别人正在同步，稍后再试」——本来不该失败
        //
        // 现在：首推分支拿到的 token 直接交给主流程，中间不释放。
        // 用可空变量接，避免 val 在 try/finally 里赋值时的初始化歧义。
        var handedOffToken: String? = null

        if (remoteStat == null) {
            ensureSentinelExists()
            val firstTok = client.lock(config.lockPath, config.lockTimeoutSeconds)
            var keepToken = false
            try {
                // 拿到锁之后再 stat 一次：等锁期间可能已经有别的设备推上去了
                val again = client.stat(path)
                if (again == null) {
                    // 确认远端还是空的，直接推
                    val bytes = file.write(keyring, local)
                    client.put(tmpPath, bytes)
                    client.move(tmpPath, path, lockToken = null, overwrite = false)
                    return SyncResult.Pushed(client.stat(path)?.etag)
                }
                // 远端已经有了：**不释放锁**，交给下面的主流程复用。
                handedOffToken = firstTok
                keepToken = true
            } finally {
                if (!keepToken) {
                    // 只有「没交出去」的路径才解锁（含上面 return 的那条）。
                    // 解锁失败不掩盖真正的异常。
                    runCatching { client.unlock(config.lockPath, firstTok) }
                }
            }
        }

        // 首推分支交出来的 token 优先；否则正常抢哨兵锁（拿不到就重试，用尽抛 423）。
        val token: String = handedOffToken ?: lockSentinel()

        try {
            // 历史清理放在锁内：避免两台设备在锁外同时删 history 里的文件
            runCatching { pruneHistory() }

            // 锁到手之后重新读一次远端：等锁期间可能已经变了
            //
            // ---- 下载**之前**先用 Content-Length 拦 ----
            //
            // 原来这里是「先 get() 再 checkSize()」，那正是我自己在
            // 说明里批评过的模式：`get()` 内部用
            // `BodyHandlers.ofByteArray()` / `resp.body?.bytes()`，
            // 一次性把整个响应读进堆——等拿到字节再查，内存已经吃掉了。
            //
            // 恶意服务器只要返回一个 500 MB 的响应，客户端就先 OOM，
            // 连「文件过大」这句提示都来不及打印。
            val remoteStatNow = client.stat(path)
            remoteStatNow?.contentLength?.let { len ->
                if (len > vault.store.VaultFile.MAX_VAULT_BYTES) {
                    throw WebDavException(
                        WebDavException.NETWORK_ERROR,
                        "远端库文件过大：$len 字节，上限 ${vault.store.VaultFile.MAX_VAULT_BYTES}。" +
                            "可能已损坏，或不是 PassNote 的库文件。",
                    )
                }
            }

            val remoteBytes = client.get(path)

            // 兜底再查一次：Content-Length 可能撒谎（恶意服务器可以不发或发假值）
            vault.store.VaultFile.checkSize(remoteBytes.size.toLong())
            val remote = file.read(path, remoteBytes, keyring)

            val outcome = VaultMerger.merge(local, remote)
            val merged = outcome.merged

            // 合并结果与远端一致？那就只更新本地，不用上传
            if (isSameContent(merged, remote)) {
                if (!isSameContent(merged, local)) {
                    // ---- 这条路径也要包 runCatching ----
                    //
                    // 原来只有下面「上传后写本地」那条包了，这条直接调
                    // `writeLocal(merged)`——本地写失败会**直接抛异常冒泡**，
                    // 上层只看到笼统的「同步失败」，
                    // 拿不到 LocalWriteFailed 那种「已从远端拉取但本地没保存」的准确提示。
                    //
                    // 同一个回调，两条路径必须同一个语义。
                    val pullWriteError = runCatching { writeLocal(merged) }.exceptionOrNull()
                    return if (pullWriteError != null) {
                        SyncResult.LocalWriteFailed(
                            underlying = SyncResult.Pulled(outcome, client.stat(path)?.etag),
                            reason = pullWriteError.message?.take(120)
                                ?: pullWriteError.javaClass.simpleName,
                        )
                    } else {
                        SyncResult.Pulled(outcome, client.stat(path)?.etag)
                    }
                }
                return SyncResult.NoChange
            }

            // 需要上传：先把旧版本存进 history，再原子替换
            lastArchiveOk = archiveOldVersion(path, remoteBytes)

            val mergedBytes = file.write(keyring, merged)
            client.put(tmpPath, mergedBytes)
            client.move(tmpPath, path, lockToken = null, overwrite = true)

            // 写本地放在上传之后（顺序不能反：反了的话上传失败会留下
            // 一个"本地已合并、远端没动"的状态，下台设备同步会再次冲突）。
            //
            // 但这里有个残留风险：**远端已经更新成功，本地写入失败**时，
            // 用户会看到「同步失败」——而他刚刚做的改动其实已经上去了。
            // 下次同步会重新拉取并合并，数据不会丢，只是白跑一趟。
            //
            // 所以这里不直接抛异常，而是吞掉并记录：让「远端已成功」这个
            // 事实能如实报给用户，而不是表现成整个同步失败。
            val localWriteError = runCatching { writeLocal(merged) }.exceptionOrNull()

            val finalStat = client.stat(path)
            val base = if (isSameContent(merged, local)) {
                SyncResult.Pushed(finalStat?.etag)
            } else {
                SyncResult.Merged(outcome, finalStat?.etag)
            }

            // 有本地写失败就把它挂到结果上，让界面能提示「请重新打开应用」
            return if (localWriteError != null) {
                SyncResult.LocalWriteFailed(
                    underlying = base,
                    reason = localWriteError.message?.take(120)
                        ?: localWriteError.javaClass.simpleName,
                )
            } else {
                base
            }
        } finally {
            // 无论如何都要解锁。忘了这一步，锁会挂满 600 秒，
            // 期间另一端所有操作都会 423。
            try {
                client.unlock(config.lockPath, token)
            } catch (_: WebDavException) {
                // 解锁失败不能掩盖真正的异常。服务器会在超时后自己释放。
            }
        }
    }

    /**
     * 抢哨兵锁，内部处理 423 重试。
     *
     * 为什么单独抽出来：锁冲突是**预期内**的正常情况（另一台设备正在同步），
     * 重试应该发生在这里，而不是让整个 sync 重来一遍。
     */
    private fun lockSentinel(): String {
        var attempt = 0
        while (true) {
            try {
                ensureSentinelExists()
                return client.lock(config.lockPath, config.lockTimeoutSeconds)
            } catch (e: WebDavException) {
                if (!e.isLocked || attempt >= config.retryOnLocked) throw e
                val delay = config.retryDelaysMs.getOrElse(attempt) { 10_000L }
                sleeper(delay)
                attempt++
            }
        }
    }

    /** 哨兵锁文件必须实际存在才能被 LOCK，不存在就先建一个空文件。 */
    private fun ensureSentinelExists() {
        if (client.stat(config.lockPath) == null) {
            runCatching { client.put(config.lockPath, ByteArray(0)) }
        }
    }

    /**
     * 把当前远端版本归档到 history 目录。
     *
     * 由客户端负责版本保留，不依赖 WebDAV 服务器自带的版本功能——
     * 不同服务器（群晖 / Nextcloud / 坚果云）支持程度差异太大。
     */
    /**
     * 上一次同步的「历史归档」成功了没。
     *
     * 由 [sync] 每次开头重置，[archiveOldVersion] 写入。
     * 调用方在同步结束后读一次，用于决定要不要提示
     * 「本次未生成历史备份」。
     *
     * ### 为什么要暴露这个
     *
     * 归档失败原来被完全吞掉（下面那个 catch）。同步本身是成功的，
     * 所以不抛异常是对的——但用户会以为「有 5 份备份兜底」，
     * 而实际上可能一份都没有。
     *
     * 用一个标志位而不是改 `SyncResult` 的原因：`SyncResult` 的
     * 每个分支都带自己的字段，加通用字段要改双端所有 `when`。
     * 这个标志位只多一个读写，改动面小得多。
     */
    var lastArchiveOk: Boolean = true
        private set

    /**
     * 归档旧版本。
     *
     * @return 归档是否成功（失败不影响主同步，但调用方要能知道）
     */
    private fun archiveOldVersion(path: String, oldBytes: ByteArray): Boolean {
        return try {
            client.makeDirectory(config.historyDir)
            val stamp = utcStamp()
            val archiveName = fileNameWithoutExt(path) + "-" + stamp + ".db"
            val archivePath = config.historyDir.trimEnd('/') + "/" + archiveName
            client.put(archivePath, oldBytes)
            pruneHistory()
            true
        } catch (_: WebDavException) {
            // 归档失败**不该阻断同步**——主库能同步成功比留备份更重要。
            // 但要让调用方知道，否则用户以为有备份而实际没有。
            false
        }
    }

    /**
     * 保留最近 [SyncConfig.keepHistory] 份，多的删掉。
     *
     * ### 为什么文件名排序就等于时间排序
     *
     * 归档名是 `<库名>-<yyyyMMdd-HHmmss>.db`，时间戳是**定宽**的
     * （年月日时分秒各补零），所以按字符串降序排 = 按时间从新到旧排。
     * 这样不用解析时间、不用信服务器的 Last-Modified
     * （那个字段在不同服务器上时区处理不一致）。
     *
     * ### 失败怎么办
     *
     * 整个清理过程**吞掉所有异常**。清理是「顺带做的事」，
     * 它失败了不该影响同步本身——主库能同步成功比留备份更重要。
     * 而且留多几份旧版本是安全的，删不掉只是占空间。
     */
    private fun pruneHistory() {
        val keep = config.keepHistory
        if (keep <= 0) return   // 0 或负数 = 不自动清理

        runCatching {
            val names = client.list(config.historyDir)
            if (names.size <= keep) return@runCatching

            // 只考虑 .db 文件，别误删服务器上别的东西
            val vaults = names
                .filter { it.endsWith(".db", ignoreCase = true) }
                .sortedDescending()   // 文件名定宽时间戳 → 字符串降序 = 新到旧

            val toDelete = vaults.drop(keep)
            toDelete.forEach { name ->
                runCatching {
                    val path = config.historyDir.trimEnd('/') + "/" + name
                    client.delete(path)
                }
            }
        }
    }

    private fun ensureDirectories() {
        runCatching { client.makeDirectory(parentOf(config.vaultPath)) }
        runCatching { client.makeDirectory(config.historyDir) }
    }

    private fun parentOf(path: String): String {
        val idx = path.lastIndexOf('/')
        return if (idx <= 0) "/" else path.substring(0, idx)
    }

    private fun fileNameWithoutExt(path: String): String {
        val name = path.substringAfterLast('/')
        return name.substringBeforeLast('.')
    }

    private fun utcStamp(): String = STAMP_FORMAT.format(java.time.Instant.now())

    /**
     * 判断两份 payload 内容是否相同（不看 updatedAt）。
     *
     * 用不着比 version——合并后版本号可能被规范化，
     * 真正决定「要不要上传」的是正文有没有变化。
     */
    private fun isSameContent(a: VaultPayload, b: VaultPayload): Boolean {
        if (a.passwords.size != b.passwords.size) return false
        if (a.otpEntries.size != b.otpEntries.size) return false

        val byIdA = a.passwords.associateBy { it.id }
        val byIdB = b.passwords.associateBy { it.id }
        if (byIdA.keys != byIdB.keys) return false
        for ((id, pa) in byIdA) {
            val pb = byIdB[id] ?: return false
            if (!VaultMerger.passwordContentEquals(pa, pb)) return false
            if (pa.version != pb.version) return false
        }

        val otpA = a.otpEntries.associateBy { it.id }
        val otpB = b.otpEntries.associateBy { it.id }
        if (otpA.keys != otpB.keys) return false
        for ((id, oa) in otpA) {
            val ob = otpB[id] ?: return false
            if (!VaultMerger.otpContentEquals(oa, ob)) return false
            if (oa.version != ob.version) return false
        }

        return true
    }
}

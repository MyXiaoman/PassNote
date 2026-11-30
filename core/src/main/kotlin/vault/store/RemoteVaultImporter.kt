package vault.store

import vault.crypto.Argon2Params
import vault.model.VaultPayload
import vault.sync.WebDavClient
import vault.sync.WebDavException
import vault.sync.WebDavClient as Client

/**
 * 「从远端接管一个已有的库」——双端共用。
 *
 * ### 为什么需要这个
 *
 * 同步的安全检查会拒绝 salt 不同的文件（`VaultFile.read` 里的
 * `SaltMismatchException`）——这是对的，否则两个不同的库会互相覆盖。
 *
 * 但它带来一个真实缺口：**第二台设备无法加入已有的库。**
 *
 * 具体表现：
 * ```
 * 手机建库（salt_A）→ 推上 NAS
 * 电脑建库（salt_B）→ 点同步 → 报「主密码不一致」
 * ```
 *
 * 用户会觉得莫名其妙：**明明两边密码一模一样。**
 * 他不知道「主密码相同」不等于「能解开对方的库」——
 * 每台设备建库时各生成一个随机 salt，派生的 KEK 完全不同。
 *
 * ### 这个类解决什么
 *
 * 第二台设备不建库，直接拿远端库的密码去解锁它，
 * 把 salt、wrapped_dek、密文**整体接管**过来。
 *
 * ### 关键：用的是远端库的密码
 *
 * 不是本机那个。界面上必须把这件事说清楚，
 * 否则用户会拿本地密码一直试。
 *
 * ### 为什么要抽成 core
 *
 * b68 之前这份逻辑只写在 `android/.../RemoteVaultImporter.kt`，
 * 桌面端连代码都没有；而安卓端那个**也没有任何按钮能触发**
 * （`showImportConfirm` 永远是 false）。
 *
 * 也就是说：写好了、带完整错误处理和备份，但从来没被执行过。
 *
 * 现在移到 core，两端共用同一套逻辑，平台差异通过
 * [LocalVault] 这个小接口注入。
 */
object RemoteVaultImporter {

    /**
     * 平台侧的本地库操作。
     *
     * 只需三个能力，不用把整个 store 搬进来：
     * - 本地库存在吗（决定要不要备份）
     * - 备份本地库（回滚余地）
     * - 用远端字节覆盖本地库（原子写）
     */
    interface LocalVault {
        /** 本地库文件存在吗。 */
        fun exists(): Boolean

        /**
         * 把当前本地库复制一份到**库文件自己所在的目录**，文件名带时间戳。
         *
         * ### 为什么没有目录参数（N4）
         *
         * 原来签名是 `backup(backupDir: File)`，但两端实现都改用
         * `store.dbFile.parentFile` 之后，这个参数就成了死代码——
         * 传进来的值被忽略，调用方却还在认真拼路径（桌面还拼错过一次）。
         *
         * 删掉参数，让「备份到哪」由实现自己决定，不会再传错。
         *
         * @return 备份文件的绝对路径；没有本地库或失败时返回 null
         */
        fun backup(): String?

        /**
         * 用 [bytes] **原子替换**本地库。
         *
         * 实现必须是「先写临时文件再 rename」——
         * 直接覆盖写一半断电会留下一个损坏的库。
         */
        fun replaceWith(bytes: ByteArray)
    }

    sealed class Result {
        /** 成功接管。 */
        data class Success(
            val keyring: VaultKeyring,
            val payload: VaultPayload,
            val backupPath: String?,
            val entryCount: Int,
        ) : Result()

        /** 远端没有库文件。 */
        data object NotFound : Result()

        /**
         * 用户中途取消（关掉了对话框）。
         *
         * **本地库没有任何改动**——中止检查在写盘之前。
         */
        data object Aborted : Result()

        /** 密码不对——最常见，要单独区分出来给明确提示。 */
        data class WrongPassword(val message: String) : Result()

        /** 网络 / 服务器错误。 */
        data class Failure(val message: String, val hint: String = "") : Result()
    }

    /**
     * 下载并接管远端库。
     *
     * @param client WebDAV 客户端
     * @param vaultPath 远端库路径（如 `/Passwords/vault.db`）
     * @param local 平台侧的本地库操作
     * @param remotePassword **远端库的**主密码（不是本地那个）
     */
    fun import(
        client: Client,
        vaultPath: String,
        local: LocalVault,
        remotePassword: CharArray,
        /**
         * 验密节流器（P6）。
         *
         * 传 null 表示不做节流（测试用）。生产环境两端都该传 store 里那个实例——
         * 否则接管框会成为全项目唯一一个可无限次试主密码的界面。
         */
        throttle: UnlockThrottle? = null,
        /**
         * 是否应该中止。**在替换本地库之前**调用一次。
         *
         * 给 UI 层用：用户点了「继续接管」后关掉对话框，
         * 应该什么都不写。
         *
         * 仅靠 UI 层守卫是不够的——那时 `replaceWith()` 已经执行完了，
         * 守卫只能挡住界面状态更新，挡不住磁盘上已经发生的覆盖。
         *
         * 默认 `null` 表示不检查（测试用）。
         */
        shouldAbort: (() -> Boolean)? = null,
    ): Result {
        // ---- 远端主密码用完必须擦 ----
        //
        // 调用方建了 CharArray 传进来，擦的责任放在这里，
        // 免得两端口径不一（b67 的确认框都有 finally { fill(0) }，这里原来漏了）。
        return try {
            importInternal(client, vaultPath, local, remotePassword, throttle, shouldAbort)
        } finally {
            remotePassword.fill('\u0000')
        }
    }

    private fun importInternal(
        client: Client,
        vaultPath: String,
        local: LocalVault,
        remotePassword: CharArray,
        throttle: UnlockThrottle?,
        shouldAbort: (() -> Boolean)?,
    ): Result {
        // ---- 1. 下载 ----
        //
        // **下载前**用 Content-Length 拦一次。
        //
        // 这一步不能放进 `runCatching` 里吞掉（b69 第一版就是这么错的）：
        // 那样超限的 throw 被吃掉，代码继续 `client.get()`，
        // 把整个响应读进堆——正是 b66 终验里 A2 修过的问题，原样复发。
        //
        // `stat` 本身失败（服务器不支持 / 网络抖动）不该阻断：
        // 拿不到 Content-Length 就用下面的 `checkSize` 兜底。
        val headStat = runCatching { client.stat(vaultPath) }.getOrNull()
        headStat?.contentLength?.let { len ->
            if (len > VaultFile.MAX_VAULT_BYTES) {
                // 直接返回，不下载
                return Result.Failure(
                    vault.i18n.AppStrings.of(vault.i18n.StringKey.RV_NOT_VAULT),
                    vault.i18n.AppStrings.of(vault.i18n.StringKey.RV_CORRUPTED),
                )
            }
        }

        val remoteBytes = try {
            client.get(vaultPath)
        } catch (e: WebDavException) {
            return when {
                e.isNotFound -> Result.NotFound

                e.status == WebDavException.NETWORK_ERROR ->
                    Result.Failure(
                        vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ERR_UNREACHABLE),
                        vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ERR_UNREACHABLE_HINT),
                    )

                e.isUnauthorized -> Result.Failure(
                    vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ERR_AUTH),
                    vault.i18n.AppStrings.of(vault.i18n.StringKey.RV_CHECK_PERM),
                )

                else -> {
                    // 不把 e.message 拼进界面或日志：可能带服务器响应体、内网路径。
                    // 走 StoreDiagnostics（默认关、只输出异常类名）。
                    StoreDiagnostics.trace(StoreEvent.PARSE_FAILED, e)
                    Result.Failure(vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_CHECK_WEBDAV))
                }
            }
        }

        if (remoteBytes.isEmpty()) return Result.NotFound

        // 大小兜底（Content-Length 可能撒谎）
        runCatching { VaultFile.checkSize(remoteBytes.size.toLong()) }.getOrElse {
            return Result.Failure(
                vault.i18n.AppStrings.of(vault.i18n.StringKey.RV_NOT_VAULT),
                vault.i18n.AppStrings.of(vault.i18n.StringKey.RV_CORRUPTED),
            )
        }

        // ---- 2. 用远端密码解锁 ----
        val parts = runCatching { VaultHeader.decode(remoteBytes).first }.getOrElse {
            return Result.Failure(
                vault.i18n.AppStrings.of(vault.i18n.StringKey.RV_NOT_VAULT),
                vault.i18n.AppStrings.of(vault.i18n.StringKey.RV_CORRUPTED),
            )
        }

        // ---- 冷却中直接拒绝，不做任何派生 ----
        //
        // 接管框是全项目第五个验密入口。b67 刚把限速下沉到
        // `verifyPassword` 并让四个对话框接住 `PasswordThrottledException`，
        // 这里是第五个——不接的话它就成了唯一能无限试主密码的界面。
        //
        // 每次尝试是一次 64 MiB Argon2，虽然慢，但没有次数上限。
        if (throttle != null && throttle.isCoolingDown()) {
            return Result.Failure(
                String.format(
                    vault.i18n.AppStrings.of(vault.i18n.StringKey.PW_THROTTLED),
                    throttle.remainingSeconds(),
                )
            )
        }

        val keyring = try {
            VaultKeyring.unlock(parts, remotePassword)
        } catch (e: IllegalArgumentException) {
            // ---- 参数/格式问题，不是密码错 ----
            //
            // `Kdf.argon2id` 的运行时堆检查抛的就是这个（恶意库头参数过大）。
            // 归成「密码不对」会让用户反复核对一个本来正确的密码。
            //
            // 注意这不违反取舍 #1（不区分「密码错」和「文件损坏」）——
            // 那条针对的是解锁界面；这里给的是中性的「文件可能损坏」，
            // 仍然不告诉攻击者「密码对了、文件坏了」这种信息。
            throttle?.recordFailure()
            return Result.Failure(
                vault.i18n.AppStrings.of(vault.i18n.StringKey.RV_NOT_VAULT),
                vault.i18n.AppStrings.of(vault.i18n.StringKey.RV_CORRUPTED),
            )
        } catch (e: Throwable) {
            // 密码不对是最常见的情况，单独给提示
            throttle?.recordFailure()
            return Result.WrongPassword(
                vault.i18n.AppStrings.of(vault.i18n.StringKey.RV_WRONG_PW)
            )
        }

        // 解锁成功 → 清零失败计数
        throttle?.reset()

        // ---- 3. 读出内容 ----
        //
        // 读出失败要**立刻关掉 keyring**——
        // 它持有解密后的 DEK，留在内存里等着被 GC 是不可接受的。
        val payload = try {
            VaultFile().read(
                vault.i18n.AppStrings.of(vault.i18n.StringKey.RV_REMOTE_FILE),
                remoteBytes,
                keyring,
            )
        } catch (e: Throwable) {
            keyring.close()
            return Result.Failure(
                vault.i18n.AppStrings.of(vault.i18n.StringKey.RV_UNLOCK_FAIL_GENERIC),
            )
        }

        // ---- 3.5 中止检查（在**任何磁盘写入之前**）----
        //
        // 用户可能在接管进行中点关闭。这时不该写盘——
        // 只靠 UI 层守卫的话，`replaceWith()` 已经执行完了，
        // 守卫只能挡界面更新，挡不住磁盘覆盖。
        //
        // 走到这里说明库已经解开、内容已读到——
        // 中止的话必须自己关 keyring，否则 DEK 留在堆里。
        if (shouldAbort != null && shouldAbort()) {
            keyring.close()
            return Result.Aborted
        }

        // ---- 4. 备份本地旧库 ----
        //
        // 不直接丢——给用户回滚的余地。
        val backupPath = if (local.exists()) {
            runCatching { local.backup() }.getOrNull()
        } else {
            null
        }

        // ---- 5. 覆盖本地 ----
        try {
            local.replaceWith(remoteBytes)
        } catch (e: Throwable) {
            keyring.close()
            // **不把 backupPath 拼进界面**：那是设备私有绝对路径，
            // 用户截图求助时会暴露包名和内部目录结构。
            return Result.Failure(
                vault.i18n.AppStrings.of(vault.i18n.StringKey.RV_WRITE_FAIL_GENERIC),
                vault.i18n.AppStrings.of(vault.i18n.StringKey.RV_BACKUP_HINT),
            )
        }

        return Result.Success(
            keyring = keyring,
            payload = payload,
            backupPath = backupPath,
            entryCount = payload.passwords.size + payload.otpEntries.size,
        )
    }

    /**
     * 生成带时间戳的备份文件名。
     *
     * 抽出来给两个平台的 [LocalVault.backup] 共用，
     * 避免各写一遍格式化（那是两套代码分叉的起点）。
     */
    fun backupFileName(nowMillis: Long = System.currentTimeMillis()): String {
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
            .withZone(java.time.ZoneOffset.UTC)
        return "vault.db.bak-" + fmt.format(java.time.Instant.ofEpochMilli(nowMillis))
    }
}

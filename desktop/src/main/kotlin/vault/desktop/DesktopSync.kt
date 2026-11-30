package vault.desktop

import vault.model.VaultPayload
import vault.store.VaultKeyring
import vault.sync.HttpWebDavClient
import vault.sync.SyncConfig
import vault.sync.VaultSync
import vault.sync.WebDavException
import java.io.File
import java.util.Properties

/**
 * 桌面端同步配置的本地存储。
 *
 * 位置：`%LOCALAPPDATA%\vault-desktop\sync.properties`
 *
 * 和安卓一样，WebDAV 密码**不能明文存**——它和主密码同级敏感
 * （拿到就能改你 NAS 上的文件）。这里用当前库的 DEK 加密后落盘，
 * 只有解锁状态才读得出来。
 *
 * 为什么桌面不用 DPAPI 而用 DEK：DPAPI 绑当前用户，好处是换用户解不开，
 * 但坏处是**同一个用户在另一台机器上也解不开**（如果你把配置拷过去）。
 * 用 DEK 则跟着库走：库在谁能解开，配置就在谁能解开，语义更一致。
 */
class DesktopSyncSettings(dir: File) {

    private val file = File(dir, "sync.properties").also { dir.mkdirs() }

    data class Config(
        /** 上次同步尝试的时间戳（毫秒）。0 = 从未同步过。 */
        val lastSyncAt: Long = 0L,
        /** 上次同步是否成功。 */
        val lastSyncOk: Boolean = false,
        /**
         * 上次同步时测到的「本机 - 服务器」秒数偏差。
         *
         * 只在同步成功后更新（失败时拿到的 Date 不可信）。
         * 0 表示没测过。
         */
        val clockSkewSeconds: Long = 0L,
        val url: String,
        val username: String,
        val password: String,
        val enabled: Boolean,
    ) {
        val isComplete: Boolean
            get() = url.isNotBlank() && username.isNotBlank() && password.isNotBlank()
    }

    private fun readProps(): Properties = Properties().apply {
        if (file.isFile) runCatching { file.inputStream().use { load(it) } }
    }

    /**
     * 只读「不需要 DEK 的那几个字段」。
     *
     * ### 为什么单独一个方法
     *
     * `load(dek)` 需要 DEK 是为了解 `pass_enc`（WebDAV 密码）。
     * 但 `clockSkewSeconds` / `lastSyncAt` 这些是**明文**存在 properties 里的，
     * 根本不需要 DEK。
     *
     * 原来调用方为了读一个 `clockSkewSeconds` 就得
     * `keyring.requireDek()` —— 那返回的是 DEK 的**副本**，
     * 用完不擦就留在堆上等 GC。为了读一个 Long 付出「多一份 DEK 副本」的
     * 代价，不值得。
     *
     * 这个方法不碰任何需要解密的字段，`password` 一律返回空串。
     */
    fun loadWithoutSecrets(): Config {
        val p = readProps()
        return Config(
            lastSyncAt = p.getProperty("lastSyncAt")?.toLongOrNull() ?: 0L,
            lastSyncOk = p.getProperty("lastSyncOk")?.toBooleanStrictOrNull() ?: false,
            clockSkewSeconds = p.getProperty("clockSkewSeconds")?.toLongOrNull() ?: 0L,
            url = p.getProperty("url", ""),
            username = p.getProperty("user", ""),
            // 不解密，也不返回密文——需要密码的场景请用 load(dek)
            password = "",
            enabled = p.getProperty("enabled", "false").toBoolean(),
        )
    }

    fun load(dek: ByteArray): Config {
        val p = readProps()
        val enc = p.getProperty("pass_enc")
        val pass = if (enc.isNullOrBlank()) "" else runCatching {
            String(
                vault.crypto.AesGcm.decrypt(dek, java.util.Base64.getDecoder().decode(enc)),
                Charsets.UTF_8,
            )
        }.getOrDefault("")
        return Config(
            lastSyncAt = p.getProperty("lastSyncAt")?.toLongOrNull() ?: 0L,
            lastSyncOk = p.getProperty("lastSyncOk")?.toBooleanStrictOrNull() ?: false,
            clockSkewSeconds = p.getProperty("clockSkewSeconds")?.toLongOrNull() ?: 0L,
            url = p.getProperty("url", ""),
            username = p.getProperty("user", ""),
            password = pass,
            enabled = p.getProperty("enabled", "false").toBoolean(),
        )
    }

    /**
     * 记录一次同步结果。
     *
     * 单独一个方法而不是塞进 save()：save 是「用户改配置」时调用的，
     * 而同步时间每次同步都要更新，两者频率差得远。
     */
    fun recordSyncResult(
        ok: Boolean,
        at: Long = System.currentTimeMillis(),
        /**
         * 这次测到的时钟偏差（秒）。传 null 表示没测到，保留原值。
         *
         * 失败时不覆盖：连接失败时拿到的 Date 可能来自代理或缓存，
         * 比没有更糟。
         */
        clockSkewSeconds: Long? = null,
    ) {
        runCatching {
            val p = readProps()
            p.setProperty("lastSyncAt", at.toString())
            p.setProperty("lastSyncOk", ok.toString())
            if (clockSkewSeconds != null) {
                p.setProperty("clockSkewSeconds", clockSkewSeconds.toString())
            }
            writeProps(p)
        }
    }

    private fun writeProps(p: Properties) {
        val out = java.io.ByteArrayOutputStream()
        p.store(out, "vault sync settings (password encrypted with DEK)")
        val bytes = out.toByteArray()
        val tmp = File(file.parentFile, "sync.properties.tmp")
        tmp.writeBytes(bytes)
        java.nio.file.Files.move(
            tmp.toPath(), file.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
        )
    }

    fun save(url: String, username: String, password: String, enabled: Boolean, dek: ByteArray) {
        val p = Properties()
        p.setProperty("url", url.trimEnd('/'))
        p.setProperty("user", username)
        p.setProperty("enabled", enabled.toString())
        if (password.isNotEmpty()) {
            val enc = vault.crypto.AesGcm.encrypt(dek, password.toByteArray(Charsets.UTF_8))
            p.setProperty("pass_enc", java.util.Base64.getEncoder().encodeToString(enc))
        }
        // 原子写入。直接写正式文件在程序运行期间会撞上「拒绝访问」——
        // 和 hello.bin 那次是同一个坑：自己持有句柄时覆盖会失败。
        val out = java.io.ByteArrayOutputStream()
        p.store(out, "vault sync settings (password encrypted with DEK)")
        val bytes = out.toByteArray()

        val tmp = File(file.parentFile, "sync.properties.tmp")
        tmp.writeBytes(bytes)
        val moved = runCatching {
            java.nio.file.Files.move(
                tmp.toPath(), file.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
            true
        }.getOrDefault(false)

        if (!moved) {
            // 退路：直接写，至少不丢配置
            runCatching { file.writeBytes(bytes) }
            tmp.delete()
        }
    }
}

/**
 * 同步结果，给 UI 展示用。
 */
sealed class DesktopSyncResult {
    data class Success(val message: String) : DesktopSyncResult()
    data class Failure(val reason: String, val hint: String = "") : DesktopSyncResult()
}

/**
 * 桌面端同步执行器。
 *
 * 逻辑全在 core 的 [VaultSync]（18 条单测 + 12 项真机验证），
 * 这里只负责：构造客户端、把异常翻译成人话、把合并结果交回调用方。
 */
object DesktopSyncRunner {

    fun run(
        baseUrl: String,
        username: String,
        password: String,
        payload: VaultPayload,
        keyring: VaultKeyring,
        certFingerprint: String?,
        onMerged: (VaultPayload) -> Unit,
        /** 同步设置（用于记录上次同步时间）。 */
        settings: DesktopSyncSettings? = null,
        /**
         * 用户是否已在界面上确认过「用 http:// 明文传凭据」的风险。
         *
         * 默认 false —— 逻辑层不能假设调用方做过检查。
         * 界面确认后传 true 才会放行（见 `SyncDialog`）。
         */
        allowInsecure: Boolean = false,
    ): DesktopSyncResult {
        val base = baseUrl.trim().trimEnd('/')
        if (base.isBlank()) return DesktopSyncResult.Failure(vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ADDR_EMPTY))

        // ---- 明文 HTTP 检查 ----
        //
        // `http://` 时 Basic Auth 凭据明文过网（base64 只是编码），
        // 抓包就能拿到账号密码，然后下载密文库回去离线爆破。
        //
        // ### 为什么是「默认拒绝 + 显式放行」而不是「一直拒绝」
        //
        // 取舍 #5 写的是「只警告不拒绝」——局域网里确实有人用
        // 无证书的老 NAS，硬拒绝会让这些用户完全无法使用。
        //
        // 但逻辑层也不能无条件放行（`run()` 是公共入口，
        // 将来可能有自动同步之类的调用方）。所以：
        //   allowInsecure = false（默认）→ 拒绝
        //   allowInsecure = true         → 放行（界面已确认过一次风险）
        //
        // 界面侧的确认在 `SyncDialog`：第一次点会弹警告，再点一次才传 true。
        //
        // 返回 Failure 而不是抛异常：同步失败是预期内的事，
        // 界面会把它显示成正常的结果消息。
        // 按 Level 分别处理，不能只用 `if (!allowInsecure)` 一刀切：
        // SyncUrlCheck.warning() 对 PLAINTEXT_HTTP 和 NOT_HTTP **都返回非 null**，
        // 那样用户确认一次 http 风险后，`smb://`、`ftp://`、畸形地址也一起放行了。
        when (vault.sync.SyncUrlCheck.check(base)) {
            vault.sync.SyncUrlCheck.Level.OK -> Unit

            vault.sync.SyncUrlCheck.Level.PLAINTEXT_HTTP ->
                // 只有这一种允许「确认后放行」
                if (!allowInsecure) {
                    return DesktopSyncResult.Failure(
                        vault.i18n.AppStrings.of(vault.i18n.StringKey.SYNC_HTTP_WARNING)
                    )
                }

            vault.sync.SyncUrlCheck.Level.NOT_HTTP ->
                // 不是 http/https 就始终拒绝，和 allowInsecure 无关
                return DesktopSyncResult.Failure(
                    vault.i18n.AppStrings.of(vault.i18n.StringKey.SYNC_NOT_HTTP_WARNING)
                )
        }

        return try {
            // HttpClient 的 baseUrl 只到「协议+主机+端口」，**不能带路径**。
            // 因为 urlOf() 是 baseUrl + path 直接拼字符串，如果 baseUrl
            // 里已经有 /Passwords，再拼 vaultPath（也含 /Passwords）
            // 就会变成 /Passwords/Passwords/...，服务器回 403。
            //
            // 用户填的地址是带目录的，所以要拆成两半用：
            //   origin  = https://<host>:<port>
            //   dirPath = <用户填的路径部分>
            val uri = java.net.URI(base)
            val origin = buildString {
                append(uri.scheme).append("://").append(uri.host)
                if (uri.port > 0) append(":").append(uri.port)
            }
            val dirPath = (uri.path ?: "/").trimEnd('/').ifBlank { "" }

            val client = HttpWebDavClient(
                baseUrl = origin,
                username = username,
                password = password,
                trustedCertSha256 = certFingerprint?.takeIf { it.isNotBlank() },
            )
            // 注意：SyncConfig 要的是**服务器相对路径**，不是完整 URL。
            // HttpWebDavClient 内部会用 baseUrl + path 拼出最终地址。
            // 如果这里传 "$base/vault.db"，会变成
            //   https://host/https://host/Passwords/vault.db
            // 服务器直接 403——这个坑我踩过一次，表现成「账号密码不对」，很有迷惑性。
            val cfg = SyncConfig(
                vaultPath = "$dirPath/vault.db",
                historyDir = "$dirPath/history",
                lockPath = "$dirPath/.sync.lock",
            )
            println("[vault] 同步路径 = ${cfg.vaultPath}")
            val syncer = VaultSync(client, cfg)
            val outcome = syncer.sync(payload, keyring, onMerged)

            // 顺手测一次时钟偏差：HEAD 一次，从 Date 头读服务器时间。
            //
            // 为什么同步完才测：这时候连接肯定是通的，拿到的 Date 才可信。
            // 单独为测时间发一次请求没必要——同步本来就做过 HEAD。
            val skew = runCatching {
                val st = client.stat(cfg.vaultPath)
                val serverMs = st?.serverTimeMillis ?: 0L
                if (serverMs > 0L) {
                    val localSec = System.currentTimeMillis() / 1000
                    localSec - serverMs / 1000
                } else {
                    null
                }
            }.getOrNull()

            // 记下这次成功的时间（含「无需改动」——那也是同步成功了）
            runCatching { settings?.recordSyncResult(true, clockSkewSeconds = skew) }

            // 归档失败时如实提示（第 49 条）。
            //
            // 同步本身是成功的，所以不加到结果文字里覆盖掉成功信息——
            // 而是**追加一句**，用户可以同时看到「同步成功」和「没备份」。
            val baseMsg = when (outcome) {
                    is vault.sync.SyncResult.NoChange -> vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_UP_TO_DATE)
                    is vault.sync.SyncResult.Pushed -> vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_PUSHED)
                    is vault.sync.SyncResult.Pulled -> vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_PULLED)
                    is vault.sync.SyncResult.Merged -> {
                        val n = outcome.outcome.conflictCount
                        if (n > 0) String.format(vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_MERGED_CONFLICT), n) else vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_MERGED)
                    }
                    is vault.sync.SyncResult.SkippedLocked -> vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_BUSY_RETRY)
                    // 远端成功、本地写失败：数据在远端，但本机没更新。
                    // 不能让用户以为整个同步坏了——他已经同步上去了，
                    // 只需要重新打开应用让本地刷新。
                    is vault.sync.SyncResult.LocalWriteFailed ->
                        String.format(vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_LOCAL_WRITE_FAIL), outcome.reason)
                }

            // 归档失败就追加一句。同步成功的信息保留在前面，
            // 用户能同时看到「同步成功」和「但没备份」。
            val fullMsg = if (!syncer.lastArchiveOk) {
                baseMsg + "\n" + vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ARCHIVE_FAILED)
            } else {
                baseMsg
            }

            DesktopSyncResult.Success(fullMsg)
        } catch (e: WebDavException) {
            // 失败也记时间——「上次失败在 10 分钟前」同样有用
            runCatching { settings?.recordSyncResult(false) }
            translate(e)
        } catch (e: vault.store.SaltMismatchException) {
            // 这个错误**不是故障**，是「另一台设备改了主密码」的正常状态。
            // 必须给出明确引导，否则用户看到「salt 不同」会以为库坏了。
            DesktopSyncResult.Failure(
                vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_REMOTE_PW_CHANGED),
                vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_REMOTE_PW_HINT),
            )
        } catch (e: Throwable) {
            runCatching { settings?.recordSyncResult(false) }
            // **不把 e.message 拼进界面**：里面可能是文件路径、
            // 服务器响应体、甚至内网信息。用户截图求助时全漏。
            // 界面只说「哪一类错 + 怎么修」，细节只写日志。
            println("[sync] 同步异常：${e.javaClass.simpleName}: ${e.message?.take(300)}")
            DesktopSyncResult.Failure(
                vault.i18n.AppStrings.of(vault.i18n.StringKey.SYNC_ERR_GENERIC),
                vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_CHECK_WEBDAV),
            )
        }
    }

    /** 把 WebDAV 异常翻译成用户能看懂的话 + 下一步该干什么。 */
    private fun translate(e: WebDavException): DesktopSyncResult = when {
        e.status == WebDavException.NETWORK_ERROR -> {
            val msg = e.message ?: ""
            when {
                msg.contains("certificate", ignoreCase = true) ||
                    msg.contains("PKIX", ignoreCase = true) ||
                    msg.contains("SSL", ignoreCase = true) ->
                    DesktopSyncResult.Failure(
                        vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ERR_CERT),
                        vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ERR_CERT_HINT_1) +
                            vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ERR_CERT_HINT_2),
                    )
                msg.contains("Connection refused", ignoreCase = true) ->
                    DesktopSyncResult.Failure(vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ERR_UNREACHABLE), vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ERR_UNREACHABLE_HINT))
                msg.contains("timed out", ignoreCase = true) ->
                    DesktopSyncResult.Failure(vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ERR_TIMEOUT), vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ERR_TIMEOUT_HINT))
                else -> {
                    // 同样是「不拼原文进界面」。这一支是最容易漏的——
                    // WebDavException.message 里可能带服务器响应体前 200 字符。
                    println("[sync] 网络异常：${msg.take(300)}")
                    DesktopSyncResult.Failure(
                        vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ERR_NETWORK_HINT2),
                        vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ERR_NETWORK_HINT),
                    )
                }
            }
        }
        e.isLocked -> DesktopSyncResult.Failure(vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ERR_LOCKED), vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ERR_LOCKED_HINT))
        e.isUnauthorized -> DesktopSyncResult.Failure(vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ERR_AUTH), vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ERR_AUTH_HINT))
        e.isNotFound -> DesktopSyncResult.Failure(
            vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ERR_NOT_FOUND),
            vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_ERR_DIR_HINT),
        )
        else -> {
            println("[sync] WebDAV 异常 ${e.status}: ${e.message?.take(300)}")
            DesktopSyncResult.Failure(
                vault.i18n.AppStrings.of(vault.i18n.StringKey.DS_CHECK_WEBDAV),
            )
        }
    }

    /**
     * 探测服务器证书指纹。
     *
     * 家庭 NAS 常用自签证书，用 IP 直连时 JDK 会因为证书里没有对应 SAN 而拒绝。
     * 与其关掉校验，不如让用户确认一次指纹，之后永远只信这张证书。
     */
    fun probeCertificate(host: String, port: Int): String? =
        runCatching { HttpWebDavClient.probeCertificateSha256(host, port) }.getOrNull()
}

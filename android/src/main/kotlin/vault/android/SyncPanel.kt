package vault.android

import vault.store.RemoteVaultImporter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

import vault.sync.SyncConfig
import vault.sync.VaultSync
import vault.sync.WebDavException
import vault.model.VaultPayload
import vault.store.VaultKeyring

/**
 * WebDAV 同步设置面板。
 *
 * 配置项存在本地（密码用 DEK 加密），同步逻辑全在 core 的 [VaultSync] 里——
 * 那边有 18 条单测 + 12 项真机验证，包括「带 If 头会 412」和
 * 「锁库文件会让 MOVE 失败」这两个实测坑。
 */
@Composable
fun SyncPanel(
    settings: SyncSettings,
    keyring: VaultKeyring,
    payload: VaultPayload,
    store: VaultDiskStore,
    onSynced: (VaultPayload) -> Unit,
    /** 接管远端库成功后回调（新的 keyring + 数据 + 备份路径）。 */
    onImported: (VaultKeyring, VaultPayload, String?) -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
) {

    val s = LocalStrings.current
    val c = LocalAndroidColors.current

    // 后台线程 → 主线程的投递点。
    // 这个 Composable 没有 Activity 参数，所以不能用 activity.runOnUiThread。
    val mainHandler = remember {
        android.os.Handler(android.os.Looper.getMainLooper())
    }

    // 后台同步线程的存活标记。面板销毁时置 false，
    // 线程回来就不写状态了（那个 Composable 已经不在了）。
    val syncAlive = remember { java.util.concurrent.atomic.AtomicBoolean(true) }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { syncAlive.set(false) }
    }
    // 注意：这里**不能**用 `remember { keyring.requireDek() }` 缓存 dek。
    // 接管远端库之后 keyring 会被替换成新的，缓存的那个 dek 就失效了；
    // 后续 settings.save(..., dek) 会抛异常，而 Compose 的事件回调
    // 不会把异常显示出来，表现就是「点按钮完全没反应」——这个坑我踩过。
    //
    // 改为每次现取，用完立刻擦干净。
    fun currentDek(): ByteArray = keyring.requireDek()

    val saved = remember {
        val d = currentDek()
        try { settings.load(d) } finally { d.fill(0) }
    }
    var url by remember { mutableStateOf(saved.url) }
    var user by remember { mutableStateOf(saved.username) }
    var pass by remember { mutableStateOf(saved.password) }
    var showPass by remember { mutableStateOf(false) }
    // 证书指纹：自签证书必填，否则系统 TrustManager 会拒绝连接。
    // 从 saved 恢复，这样配一次就不用再输。
    var fingerprint by remember { mutableStateOf(saved.certFingerprint) }
    var enabled by remember { mutableStateOf(saved.enabled) }

    // http:// 警告的二次确认。
    // 第一次点「保存并同步」时如果是 http，先弹确认，不直接存。
    var httpWarningShown by remember { mutableStateOf(false) }

    var syncing by remember { mutableStateOf(false) }
    var resultMsg by remember { mutableStateOf<String?>(null) }
    var resultOk by remember { mutableStateOf(false) }

    // 「从远端接管」的确认流程。
    // passOfRemote 单独一个输入：接管用的是**远端那台设备**的主密码，
    // 和上面 WebDAV 的密码不是一回事，混用会让人一直失败。
    var showImportConfirm by remember { mutableStateOf(false) }
    var passOfRemote by remember { mutableStateOf("") }

    val canSave = url.isNotBlank() && user.isNotBlank() && pass.isNotBlank()

    /**
     * 能不能点「从远端接管」。
     *
     * 和桌面端同名同义：地址/账号/密码都填了、且不在同步中。
     * 必须在 [canSave] 之后声明——Kotlin 按声明顺序初始化。
     */
    val canTakeover = canSave && !syncing

    // 接管确认框（独立一层，不在主对话框里嵌套）
    if (showImportConfirm) {
        ImportConfirmDialog(
            remotePassword = passOfRemote,
            onRemotePasswordChange = { passOfRemote = it },
            onCancel = { showImportConfirm = false },
            onConfirm = {
                showImportConfirm = false
                syncing = true
                resultMsg = null
                Thread {
                    val r = runCatching {
                        // ---- 和桌面一致：接管也必须过 http 检查（P3）----
                        //
                        // 同步主路径有这套保护，接管是**独立的下载路径**，
                        // 不拦的话攻击者只要诱导用户点另一个按钮就能绕过。
                        when (vault.sync.SyncUrlCheck.check(url.trim())) {
                            vault.sync.SyncUrlCheck.Level.OK -> Unit

                            vault.sync.SyncUrlCheck.Level.PLAINTEXT_HTTP -> {
                                val warn = s.of(vault.i18n.StringKey.SYNC_HTTP_WARNING)
                                return@runCatching RemoteVaultImporter.Result.Failure(warn)
                            }

                            vault.sync.SyncUrlCheck.Level.NOT_HTTP -> {
                                val warn = s.of(vault.i18n.StringKey.SYNC_NOT_HTTP_WARNING)
                                return@runCatching RemoteVaultImporter.Result.Failure(warn)
                            }
                        }

                        val base = url.trimEnd('/')
                        val uri = java.net.URI(base)
                        val origin = buildString {
                            append(uri.scheme).append("://").append(uri.host)
                            if (uri.port > 0) append(":").append(uri.port)
                        }
                        val dirPath = (uri.path ?: "/").trimEnd('/')
                        val client = AndroidWebDavClient(
                            baseUrl = origin,
                            username = user,
                            password = pass,
                            trustedCertSha256 = fingerprint.takeIf { it.isNotBlank() },
                        )

                        // 用 core 版（两端共用），平台差异通过 AndroidLocalVault 注入
                        RemoteVaultImporter.import(
                            client = client,
                            vaultPath = "$dirPath/vault.db",
                            local = AndroidLocalVault(store),
                            remotePassword = passOfRemote.toCharArray(),
                            // 用户关掉面板就中止——在写盘之前（N1）
                            shouldAbort = { !syncAlive.get() },
                            // 和 verifyPassword 共用同一个限速器（P6）
                            throttle = store.pwThrottle,
                        )
                    }.getOrElse {
                        // ---- 不把 e.message 拼进界面 ----
                        //
                        // 这里捕获的是整段 runCatching 里的任何异常：
                        // `URISyntaxException`（含内网地址和路径）、
                        // `WebDavException`（含服务器响应体前 200 字符）、
                        // NPE（含设备私有路径）。
                        //
                        // 桌面端一直用固定文案，双端行为要一致。
                        // 要诊断就走 StoreDiagnostics（默认关、只输出类名）。
                        vault.store.StoreDiagnostics.trace(
                            vault.store.StoreEvent.PARSE_FAILED, it,
                        )
                        RemoteVaultImporter.Result.Failure(
                            s.of(vault.i18n.StringKey.SP_IMPORT_FAILED_GENERIC)
                        )
                    }

                    // ---- 回到 UI 线程再动状态 ----
                    //
                    // 上面整段 `Thread {}` 里**不能直接写** syncing / resultOk /
                    // resultMsg —— Compose 的 MutableState 不是线程安全的。
                    //
                    // 而且 `onImported(...)` 会替换 keyring 和 payload，
                    // 那是整个界面依赖的核心状态，更必须在 UI 线程做。
                    mainHandler.post {
                        if (!syncAlive.get()) {
                            // 面板已销毁。**必须关掉 keyring**（N1）——
                            // Success 里那个持有远端库 DEK。
                            if (r is RemoteVaultImporter.Result.Success) {
                                runCatching { r.keyring.close() }
                            }
                            return@post
                        }

                        syncing = false
                        when (r) {
                            is RemoteVaultImporter.Result.Success -> {
                                resultOk = true
                                resultMsg = String.format(s.of(vault.i18n.StringKey.SP_IMPORT_OK), r.entryCount)
                                // sync.properties 里的 WebDAV 密码是用**旧 dek** 加密的。
                                // 接管换了 keyring，旧密文就再也解不开了——
                                // 表现是下次打开同步面板密码框是空的，得重填一次。
                                // 这里用新 dek 把刚才填的凭据重新加密存一遍。
                                // 失败必须告知（同桌面）
                                val rewrapErr = runCatching {
                                    val newDek = r.keyring.requireDek()
                                    try {
                                        settings.save(url, user, pass, enabled, newDek, fingerprint)
                                    } finally {
                                        newDek.fill(0)
                                    }
                                }.exceptionOrNull()
                                if (rewrapErr != null) {
                                    resultMsg = resultMsg + "\n" +
                                        s.of(vault.i18n.StringKey.SP_IMPORT_REWRAP_FAILED)
                                }
                                onImported(r.keyring, r.payload, r.backupPath)
                            }
                            is RemoteVaultImporter.Result.Aborted -> {
                                // 用户中途取消，本地库没动过
                                resultOk = false
                                resultMsg = null
                            }
                            is RemoteVaultImporter.Result.NotFound -> {
                                resultOk = false
                                resultMsg = s.of(vault.i18n.StringKey.SP_NO_REMOTE_VAULT)
                            }
                            is RemoteVaultImporter.Result.WrongPassword -> {
                                resultOk = false
                                resultMsg = r.message
                            }
                            is RemoteVaultImporter.Result.Failure -> {
                                resultOk = false
                                resultMsg = r.message + if (r.hint.isNotBlank()) "\n${r.hint}" else ""
                            }
                        }
                        onToast(resultMsg ?: "")
                    }
                }.start()
            },
        )
    }

    AlertDialog(
        onDismissRequest = { if (!syncing) onDismiss() },
        containerColor = c.surface,
        title = { Text(s.of(vault.i18n.StringKey.SYNC_TITLE), color = c.fg(1f), fontSize = 16.sp) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    s.of(vault.i18n.StringKey.SP_ADDR_HINT),
                    color = c.fg(0.4f), fontSize = 11.sp,
                )

                // 上次同步时间（和桌面端一致）。
                // 放最上面：用户打开面板第一件想知道的就是「上次同步是什么时候」。
                if (saved.lastSyncAt > 0) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        (if (saved.lastSyncOk) s.of(vault.i18n.StringKey.SP_LAST_SYNC) else s.of(vault.i18n.StringKey.SP_LAST_SYNC_FAILED)) +
                            vault.clock.RelativeTime.format(saved.lastSyncAt),
                        color = if (saved.lastSyncOk) c.fg(0.35f) else c.warning,
                        fontSize = 11.sp,
                    )
                }
                Spacer(Modifier.height(10.dp))

                OutlinedTextField(
                    value = url, onValueChange = { url = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(s.of(vault.i18n.StringKey.SYNC_ADDRESS), fontSize = 12.sp) },
                    placeholder = { Text(s.of(vault.i18n.StringKey.SD_ADDR_PLACEHOLDER), fontSize = 11.sp, color = c.fg(0.25f)) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = syncFieldColors(),
                )
                Spacer(Modifier.height(8.dp))

                OutlinedTextField(
                    value = user, onValueChange = { user = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(s.of(vault.i18n.StringKey.SYNC_USERNAME), fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = syncFieldColors(),
                )
                Spacer(Modifier.height(8.dp))

                OutlinedTextField(
                    value = pass, onValueChange = { pass = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(s.of(vault.i18n.StringKey.TAB_PASSWORDS), fontSize = 12.sp) },
                    singleLine = true,
                    visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                    shape = RoundedCornerShape(12.dp),
                    colors = syncFieldColors(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { showPass = !showPass }) {
                        Text(
                            if (showPass) s.of(vault.i18n.StringKey.PW_HIDE)
                            else s.of(vault.i18n.StringKey.PW_SHOW),
                            color = c.accent, fontSize = 11.sp,
                        )
                    }
                }

                // 证书指纹（可选，自签证书才需要）。
                //
                // 桌面端有「探测」按钮能自动取，安卓没有对应实现——
                // 这里只给输入框，指纹从桌面端拷过来。文案写清楚，
                // 免得用户以为按钮丢了。
                OutlinedTextField(
                    value = fingerprint, onValueChange = { fingerprint = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(s.of(vault.i18n.StringKey.SD_FP_LABEL), fontSize = 12.sp) },
                    placeholder = { Text(s.of(vault.i18n.StringKey.SP_FP_FROM_DESKTOP), fontSize = 11.sp, color = c.fg(0.25f)) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = syncFieldColors(),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    s.of(vault.i18n.StringKey.SP_FP_HINT) +
                        s.of(vault.i18n.StringKey.SP_FP_NOTE),
                    color = c.fg(0.25f), fontSize = 10.sp,
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    vault.shared.VaultSwitch(
                        checked = enabled,
                        onCheckedChange = { enabled = it },
                        accent = c.accent,
                        background = c.background,
                        offTrack = c.fg(0.12f),
                        offThumb = c.fg(0.45f),
                        disabledTrack = c.fg(0.06f),
                        disabledThumb = c.fg(0.2f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(s.of(vault.i18n.StringKey.SYNC_ENABLE_AUTO), color = c.fg(0.7f), fontSize = 13.sp)
                }

                if (resultMsg != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        resultMsg!!,
                        color = if (resultOk) c.success else c.danger,
                        fontSize = 12.sp,
                    )
                }

                Spacer(Modifier.height(6.dp))
                Text(
                    s.of(vault.i18n.StringKey.SD_ADDR_FOOTNOTE),
                    color = c.fg(0.25f), fontSize = 10.sp,
                )

                // 注意：这里不要再往里塞内容了。
                // 之前我在这个 Column 里加「从远端接管」的入口，把内容撑长，
                // 结果整个 confirmButton 区域被挤出可点范围——表现是
                // 「保存并同步」和「关闭」都点不动，但 enabled 明明还是 true。
                // 接管入口改放到下面的独立对话框，由外面的按钮触发。
            }
        },
        confirmButton = {
            Row {
                TextButton(
                    onClick = {
                        // ---- 明文 HTTP 检查（第 3 条）----
                        //
                        // 用户填 http:// 时，WebDAV 的 Basic Auth 凭据是
                        // 明文过网的（base64 只是编码），抓包就能拿到账号密码，
                        // 然后下载密文库回去离线爆破。
                        //
                        // 不硬拒绝（局域网内确实有人用），但**必须让他知道**。
                        // 第一次点先拦下来显示警告，再点一次才真正保存。
                        val httpWarn = vault.sync.SyncUrlCheck.warning(url)
                        if (httpWarn != null && !httpWarningShown) {
                            httpWarningShown = true
                            resultOk = false
                            resultMsg = httpWarn
                            onToast(httpWarn)
                            // 不往下走，等用户再点一次
                            return@TextButton
                        }

                        // 先保存配置（现取 dek，用完立刻擦掉）。
                        val saveErr = runCatching {
                            val d = currentDek()
                            try { settings.save(url, user, pass, enabled, d, fingerprint) } finally { d.fill(0) }
                        }.exceptionOrNull()

                        if (saveErr != null) {
                            resultOk = false
                            resultMsg = String.format(s.of(vault.i18n.StringKey.SP_SAVE_FAILED), saveErr.message?.take(200))
                            android.util.Log.e("VaultSync", "保存配置失败", saveErr)
                        } else {
                        // 再立刻跑一次同步
                        syncing = true
                        resultMsg = null
                        Thread {
                            // 后台线程**只做纯计算**，结果通过这几个变量带回 UI 线程。
                            // Compose 的 MutableState 不是线程安全的，
                            // 后台写会丢更新、或在重组时抛异常、或界面不刷新。
                            var outcomeOk = false
                            var outcomeMsg = ""
                            var mergedToSave: vault.model.VaultPayload? = null

                            runCatching {
                                val base = url.trimEnd('/')
                                // baseUrl 只能到「协议+主机+端口」，不能带路径。
                                // 因为 AndroidWebDavClient.urlOf() 是 base + path 直拼，
                                // 如果 base 里已经有 /Passwords，再拼 vaultPath
                                // （也含 /Passwords）就会变成
                                //   /Passwords/Passwords/...
                                // 服务器回 403，而界面上会误报成「账号密码不对」。
                                val uri = java.net.URI(base)
                                val origin = buildString {
                                    append(uri.scheme).append("://").append(uri.host)
                                    if (uri.port > 0) append(":").append(uri.port)
                                }
                                val dirPath = (uri.path ?: "/").trimEnd('/')

                                val client = AndroidWebDavClient(
                                    baseUrl = origin,
                                    username = user,
                                    password = pass,
                                    trustedCertSha256 = fingerprint.takeIf { it.isNotBlank() },
                                )
                                val cfg = SyncConfig(
                                    vaultPath = "$dirPath/vault.db",
                                    historyDir = "$dirPath/history",
                                    lockPath = "$dirPath/.sync.lock",
                                )
                                val syncer = VaultSync(client, cfg)
                                val outcome = syncer.sync(payload, keyring) { merged ->
                                    // **不要**在这里调 onSynced —— 它内部会 save()，
                                    // 而 save() 会 toast，都是 UI 操作。
                                    // 先攒起来，回到 UI 线程再落盘。
                                    mergedToSave = merged
                                }
                                // 顺手测一次时钟偏差（和桌面端同一策略：
                                // 同步完连接肯定是通的，这时 HEAD 拿到的
                                // Date 才可信）。
                                val skew = runCatching {
                                    val st = client.stat("$dirPath/vault.db")
                                    val serverMs = st?.serverTimeMillis ?: 0L
                                    if (serverMs > 0L) {
                                        System.currentTimeMillis() / 1000 - serverMs / 1000
                                    } else {
                                        null
                                    }
                                }.getOrNull()

                                // 记下同步时间（成功）
                                settings.recordSyncResult(true, clockSkewSeconds = skew)
                                // 和桌面端一致：分类说清楚，不要只显示类型名。
                                // 特别是 LocalWriteFailed —— 远端已经成功，
                                // 只是本地没存上，不能让用户以为同步没做成。
                                outcomeOk = outcome !is vault.sync.SyncResult.SkippedLocked &&
                                    outcome !is vault.sync.SyncResult.LocalWriteFailed
                                outcomeMsg = when (outcome) {
                                    is vault.sync.SyncResult.NoChange -> s.of(vault.i18n.StringKey.DS_UP_TO_DATE)
                                    is vault.sync.SyncResult.Pushed -> s.of(vault.i18n.StringKey.DS_PUSHED)
                                    is vault.sync.SyncResult.Pulled -> s.of(vault.i18n.StringKey.DS_PULLED)
                                    is vault.sync.SyncResult.Merged -> {
                                        val n = outcome.outcome.conflictCount
                                        if (n > 0) String.format(s.of(vault.i18n.StringKey.DS_MERGED_CONFLICT), n) else s.of(vault.i18n.StringKey.DS_MERGED)
                                    }
                                    is vault.sync.SyncResult.SkippedLocked -> s.of(vault.i18n.StringKey.DS_BUSY_RETRY)
                                    is vault.sync.SyncResult.LocalWriteFailed ->
                                        String.format(s.of(vault.i18n.StringKey.DS_LOCAL_WRITE_FAIL), outcome.reason)
                                }

                                // 归档失败时追加提示（第 49 条）。
                                // 同步本身成功，所以不覆盖结果文字，只追加一句。
                                if (!syncer.lastArchiveOk) {
                                    outcomeMsg = outcomeMsg + "\n" +
                                        s.of(vault.i18n.StringKey.DS_ARCHIVE_FAILED)
                                }
                            }.getOrElse { e ->
                                // 失败也记——「上次失败在 10 分钟前」同样有用
                                settings.recordSyncResult(false)
                                outcomeOk = false
                                when (e) {
                                    // 不是故障：另一台设备改了主密码。
                                    // 要给明确引导，否则用户看到 salt 会以为库坏了。
                                    is vault.store.SaltMismatchException ->
                                        s.of(vault.i18n.StringKey.DS_REMOTE_PW_CHANGED) + "\n" +
                                            s.of(vault.i18n.StringKey.DS_REMOTE_PW_HINT)
                                    is WebDavException -> {
                                        // 注意：**不要把 e.message 直接拼进界面**。
                                        //
                                        // WebDavException.message 里可能包含
                                        // 服务器响应体前 200 字符（见 HttpWebDavClient），
                                        // 那可能是 HTML 报错页、内网路径、甚至
                                        // 别人服务器上的信息。用户截图求助时全漏了。
                                        //
                                        // 界面只显示「哪一类错 + 怎么修」，
                                        // 详细内容写日志。
                                        when {
                                            e.status == WebDavException.NETWORK_ERROR ->
                                                s.of(vault.i18n.StringKey.DS_ERR_NETWORK_HINT)
                                            e.isLocked -> s.of(vault.i18n.StringKey.DS_ERR_LOCKED_HINT)
                                            e.isUnauthorized -> s.of(vault.i18n.StringKey.DS_ERR_AUTH_HINT)
                                            e.isNotFound -> s.of(vault.i18n.StringKey.DS_ERR_DIR_HINT)
                                            else -> s.of(vault.i18n.StringKey.DS_CHECK_WEBDAV)
                                        }
                                    }
                                    else -> s.of(vault.i18n.StringKey.DS_CHECK_WEBDAV)
                                }
                            }
                            // ---- 回到 UI 线程再动状态 ----
                            // 后台线程不能直接写 Compose 状态：
                            // 会丢更新、或重组时抛异常、或界面不刷新。
                            mainHandler.post {
                                if (!syncAlive.get()) return@post   // 面板已关闭

                                // 合并结果落盘。save() 内部会 toast，
                                // 必须在 UI 线程——现在就是。
                                mergedToSave?.let { onSynced(it) }

                                syncing = false
                                // 用类型判断，不匹配字符串前缀。
                                // 原来写的是 r.startsWith("同步完成")，而 r 实际是
                                // 「远端已是最新」「已上传到远端」这些——永远不成立，
                                // 所以成功也标红。
                                resultOk = outcomeOk
                                resultMsg = outcomeMsg
                                onToast(outcomeMsg)
                            }
                        }.start()
                        }
                    },
                    enabled = canSave && !syncing,
                ) {
                    Text(
                        if (syncing) s.of(vault.i18n.StringKey.SD_SYNCING) else s.of(vault.i18n.StringKey.SD_SAVE_AND_SYNC),
                        color = if (canSave && !syncing) c.accent else c.fg(0.25f),
                    )
                }
                // ---- 从远端接管 ----
                //
                // 这是 b68 补的入口。原来 `ImportConfirmDialog` 和
                // `RemoteVaultImporter` 都写好了，但 `showImportConfirm`
                // **永远不会有地方设为 true**——功能存在却不可达。
                //
                // 现在挂在这里：填好地址/账号/密码后，如果远端已经有一个
                // 别的设备建的库（salt 不同），用这个入口接管。
                //
                // 禁用条件和解锁页一致：地址、账号、密码都得填。
                TextButton(
                    onClick = {
                        passOfRemote = ""
                        showImportConfirm = true
                    },
                    enabled = canTakeover,
                ) {
                    Text(
                        s.of(vault.i18n.StringKey.SYNC_TAKEOVER_BUTTON),
                        color = if (canTakeover) c.accent else c.fg(0.25f),
                    )
                }

                TextButton(onClick = onDismiss, enabled = !syncing) {
                    Text(s.of(vault.i18n.StringKey.COMMON_CLOSE), color = c.fg(0.6f))
                }
            }
        },
    )
}

/**
 * 「从远端接管」的二次确认。
 *
 * 这个操作会**覆盖本地库**，所以必须让用户明确知道：
 *   1. 会用远端那台设备的密码，不是本机的
 *   2. 本地库会先备份，但界面上最终只有远端的
 */
@Composable
private fun ImportConfirmDialog(
    remotePassword: String,
    onRemotePasswordChange: (String) -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {

    val s = LocalStrings.current
    val c = LocalAndroidColors.current
    var showPw by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = c.surface,
        title = { Text(s.of(vault.i18n.StringKey.SP_IMPORT_TITLE), color = c.fg(1f), fontSize = 16.sp) },
        text = {
            Column {
                Text(
                    s.of(vault.i18n.StringKey.SP_IMPORT_STEP_1),
                    color = c.fg(0.5f), fontSize = 12.sp,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    s.of(vault.i18n.StringKey.SP_IMPORT_STEP_2),
                    color = c.fg(0.75f), fontSize = 12.sp,
                )
                Text(
                    s.of(vault.i18n.StringKey.SP_IMPORT_STEP_3),
                    color = c.fg(0.75f), fontSize = 12.sp,
                )
                Text(
                    s.of(vault.i18n.StringKey.SP_IMPORT_STEP_4),
                    color = c.fg(0.75f), fontSize = 12.sp,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = remotePassword,
                    onValueChange = onRemotePasswordChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(s.of(vault.i18n.StringKey.SP_IMPORT_PW_LABEL), fontSize = 12.sp) },
                    singleLine = true,
                    visualTransformation =
                        if (showPw) VisualTransformation.None else PasswordVisualTransformation(),
                    shape = RoundedCornerShape(12.dp),
                    colors = syncFieldColors(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { showPw = !showPw }) {
                        Text(
                            if (showPw) s.of(vault.i18n.StringKey.PW_HIDE)
                            else s.of(vault.i18n.StringKey.PW_SHOW),
                            color = c.accent, fontSize = 11.sp,
                        )
                    }
                }
                Text(
                    s.of(vault.i18n.StringKey.SP_IMPORT_HINT),
                    color = c.danger, fontSize = 11.sp,
                )
            }
        },
        confirmButton = {
            // 字号显式写 13.sp，和桌面端一致——
            // 不写会用 Material 默认值，两端对不齐。
            TextButton(onClick = onConfirm, enabled = remotePassword.isNotBlank()) {
                Text(
                    s.of(vault.i18n.StringKey.SP_IMPORT_CONTINUE),
                    color = if (remotePassword.isNotBlank()) c.success
                    else c.fg(0.3f),
                    fontSize = 13.sp,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text(
                    s.of(vault.i18n.StringKey.COMMON_CANCEL),
                    color = c.fg(0.6f),
                    fontSize = 13.sp,
                )
            }
        },
    )
}

@Composable
private fun syncFieldColors(): androidx.compose.material3.TextFieldColors {
    val c = LocalAndroidColors.current
    return OutlinedTextFieldDefaults.colors(
    focusedTextColor = c.fg(1f),
    unfocusedTextColor = c.fg(1f),
    focusedBorderColor = c.accent,
    unfocusedBorderColor = c.fg(0.12f),
    focusedLabelColor = c.accent,
        unfocusedLabelColor = c.fg(0.4f),
    )
}

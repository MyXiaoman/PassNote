package vault.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vault.model.VaultPayload
import vault.store.VaultKeyring

/**
 * 桌面端同步设置面板。
 *
 * 用独立窗口（Dialog）而不是内嵌页面——设置项少，弹出来比切页面顺手。
 */
@Composable
fun SyncDialog(
    settings: DesktopSyncSettings,
    keyring: VaultKeyring,
    payload: VaultPayload,
    onMerged: (VaultPayload) -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
    /**
     * 「从远端接管」成功后回调。
     *
     * 交出新 keyring 和 payload —— 接管换掉的是**整个库**，
     * 不只是数据，所以 keyring 必须一起换。
     *
     * 为什么不复用 onMerged：那个只更新 payload，keyring 不变。
     * 接管是把本机库整个替换成远端那个，连 DEK 都换了。
     */
    /**
     * 接管成功后的回调。
     *
     * **非空必需**（和安卓端一致）。原来写成可空 + 默认 null，
     * 导致「有 onImported 才显示按钮」这种隐式分支，
     * 两端语义不一致（P12）。
     */
    onImported: (VaultKeyring, VaultPayload, String?) -> Unit,
    /**
     * 本地库操作（备份 + 原子替换）。
     *
     * **非空必需**（和安卓端一致）。原来写成可空 + 默认 null，
     * 于是有个「localVault == null 就隐藏按钮」的隐式分支，
     * 两端语义不一致（P15）。
     */
    localVault: vault.store.RemoteVaultImporter.LocalVault,
    /**
     * 验密限速器。传 store 里那个 `pwThrottle`，和 `verifyPassword` 共用。
     *
     * 不共用的话，接管框会成为唯一能无限试主密码的入口（P6）。
     */
    throttle: vault.store.UnlockThrottle,
) {

    val s = LocalStrings.current
    val c = LocalVaultColors.current
    val dek = remember { keyring.requireDek() }
    DisposableEffect(Unit) { onDispose { dek.fill(0) } }

    val saved = remember { settings.load(dek) }
    var url by remember { mutableStateOf(saved.url) }
    var user by remember { mutableStateOf(saved.username) }
    var pass by remember { mutableStateOf(saved.password) }
    var showPass by remember { mutableStateOf(false) }
    var enabled by remember { mutableStateOf(saved.enabled) }
    var fingerprint by remember { mutableStateOf("") }

    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<DesktopSyncResult?>(null) }

    /**
     * 用户已确认过风险的**那个地址**（不是「确认过」这个布尔）。
     *
     * ### 为什么记地址而不是布尔（N3）
     *
     * 原来是一个 `Boolean`。于是：
     * ```
     * 1. 地址填 http://nas1.local → 确认风险
     * 2. 改成 http://nas2.local
     * 3. 点同步 → **不再警告**，直接明文发出去
     * ```
     * 用户对 A 地址确认的风险，被算到了 B 地址头上。
     *
     * 现在记的是「确认时那个 URL」。地址一变（`!=`），就当作没确认过。
     *
     * 为什么不在逻辑层直接拒绝：局域网里确实有人用无证书的老 NAS
     * （取舍 #5），硬拒绝等于让这些用户完全用不了。
     */
    var insecureConfirmedUrl by remember { mutableStateOf<String?>(null) }

    /**
     * 当前地址是否已确认过。
     *
     * 用**函数**而不是 `val ... get()`：Compose 里 `by remember` 委托的属性
     * 和自定义 getter 放在一起会让编译器搞不清初始化顺序
     * （实测报 `Variable 'insecureConfirmed' must be initialized`）。
     *
     * 注意 `url.trimEnd('/')` 归一化——加不加尾部斜杠是同一个地址，
     * 不该因为多打了个 `/` 就要重新确认一遍。
     */
    fun insecureConfirmedNow(): Boolean =
        insecureConfirmedUrl != null && insecureConfirmedUrl == url.trimEnd('/')

    // ---- 从远端接管 ----
    var showTakeover by remember { mutableStateOf(false) }

    /**
     * 对话框是否还活着。
     *
     * 接管是后台线程跑的，完成后要把 keyring 和 payload 整个换掉。
     * 如果用户中途关了窗口，那个 `onDone` **不该再执行**——
     * 否则他点了「关闭」，后台却把库接管了，界面上没有任何痕迹。
     *
     * 安卓端一直有等价守卫（`syncAlive`），桌面端原来漏了。
     */
    val takeoverAlive = remember { java.util.concurrent.atomic.AtomicBoolean(true) }
    DisposableEffect(Unit) { onDispose { takeoverAlive.set(false) } }
    var remotePassword by remember { mutableStateOf("") }

    val canRun = url.isNotBlank() && user.isNotBlank() && pass.isNotBlank() && !running

    /**
     * 能不能显示「从远端接管」按钮。
     *
     * 三个条件：地址/账号/密码都填了、不在同步中、有本地库操作接口。
     *
     * 必须定义在 [canRun] **之后**——Kotlin 顶层属性按声明顺序初始化。
     */
    val canTakeover = canRun

    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = { Text(s.of(vault.i18n.StringKey.SYNC_TITLE), color = c.fg(1f), fontSize = 16.sp) },
        text = {
            Column(Modifier.width(460.dp).verticalScroll(rememberScrollState())) {
                Text(
                    s.of(vault.i18n.StringKey.SP_ADDR_HINT),
                    color = c.fg(0.45f), fontSize = 11.sp,
                )

                // 上次同步时间。
                // 放在最上面而不是底部：用户打开这个对话框，第一个想知道的就是
                // 「我上次同步是什么时候」——这决定了要不要现在同步。
                if (saved.lastSyncAt > 0) {
                    Spacer(Modifier.height(6.dp))
                    val ago = vault.clock.RelativeTime.format(saved.lastSyncAt)
                    Text(
                        (if (saved.lastSyncOk) s.of(vault.i18n.StringKey.SP_LAST_SYNC) + ago
                         else s.of(vault.i18n.StringKey.SP_LAST_SYNC_FAILED) + ago),
                        color = if (saved.lastSyncOk) c.fg(0.4f) else c.warning,
                        fontSize = 11.sp,
                    )
                }
                Spacer(Modifier.height(12.dp))

                OutlinedTextField(
                    value = url, onValueChange = { url = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(s.of(vault.i18n.StringKey.SD_ADDR_TO_DIR), fontSize = 12.sp) },
                    placeholder = { Text(s.of(vault.i18n.StringKey.SD_ADDR_PLACEHOLDER), fontSize = 11.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = syncColors(),
                )
                Spacer(Modifier.height(8.dp))

                OutlinedTextField(
                    value = user, onValueChange = { user = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(s.of(vault.i18n.StringKey.SYNC_USERNAME), fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = syncColors(),
                )
                Spacer(Modifier.height(8.dp))

                OutlinedTextField(
                    value = pass, onValueChange = { pass = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(s.of(vault.i18n.StringKey.TAB_PASSWORDS), fontSize = 12.sp) },
                    singleLine = true,
                    visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                    shape = RoundedCornerShape(12.dp),
                    colors = syncColors(),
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

                OutlinedTextField(
                    value = fingerprint, onValueChange = { fingerprint = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(s.of(vault.i18n.StringKey.SD_FP_LABEL), fontSize = 12.sp) },
                    placeholder = { Text(s.of(vault.i18n.StringKey.SD_FP_PROBE_HINT), fontSize = 11.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = syncColors(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = {
                        val hostPort = runCatching {
                            val u = java.net.URI(url.trim())
                            val h = u.host ?: return@runCatching null
                            val p = if (u.port > 0) u.port else if (u.scheme == "https") 443 else 80
                            h to p
                        }.getOrNull()
                        if (hostPort == null) {
                            onToast(s.of(vault.i18n.StringKey.SD_ADDR_PARSE_FAIL))
                        } else {
                            val fp = DesktopSyncRunner.probeCertificate(hostPort.first, hostPort.second)
                            if (fp == null) {
                                onToast(s.of(vault.i18n.StringKey.SD_PROBE_FAIL))
                            } else {
                                fingerprint = fp
                                onToast(s.of(vault.i18n.StringKey.SD_PROBE_OK))
                            }
                        }
                    }) {
                        Text(s.of(vault.i18n.StringKey.SD_PROBE), color = c.success, fontSize = 11.sp)
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = enabled,
                        onCheckedChange = { enabled = it },
                        colors = CheckboxDefaults.colors(checkedColor = c.accent),
                    )
                    Text(s.of(vault.i18n.StringKey.SD_AUTO_SYNC), color = c.fg(0.7f), fontSize = 13.sp)
                }

                // 和安卓端一致的底部说明。
                //
                // 这句话是踩过坑才加的：地址如果填到 vault.db，
                // 客户端会把路径拼两遍变成 .../vault.db/vault.db，
                // 服务器回 403，表现成「账号密码不对」，特别有迷惑性。
                Spacer(Modifier.height(6.dp))
                Text(
                    s.of(vault.i18n.StringKey.SD_ADDR_FOOTNOTE),
                    color = c.fg(0.25f), fontSize = 10.sp,
                )

                result?.let { r ->
                    Spacer(Modifier.height(10.dp))
                    when (r) {
                        is DesktopSyncResult.Success -> {
                            Text(r.message, color = c.success, fontSize = 12.sp)
                        }
                        is DesktopSyncResult.Failure -> {
                            Text(r.reason, color = c.danger, fontSize = 12.sp)
                            if (r.hint.isNotBlank()) {
                                Spacer(Modifier.height(3.dp))
                                Text(r.hint, color = c.fg(0.45f), fontSize = 11.sp)
                            }
                        }
                    }
                }

                if (running) {
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            color = c.accent,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(s.of(vault.i18n.StringKey.SYNC_IN_PROGRESS), color = c.fg(0.6f), fontSize = 12.sp)
                    }
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(
                    onClick = {
                        // ---- 明文 http 的二次确认 ----
                        //
                        // 第一次点：如果是 http://，只弹警告并记下「已提醒」，
                        // 不执行同步。用户再点一次才真的走。
                        //
                        // 为什么不在 SyncUrlCheck 里直接拒绝：
                        // 局域网里确实有人用无证书的老 NAS（取舍 #5），
                        // 硬拒绝等于让这些用户完全用不了。
                        val httpWarn = vault.sync.SyncUrlCheck.warning(url)
                        if (httpWarn != null && !insecureConfirmedNow()) {
                            insecureConfirmedUrl = url.trimEnd('/')
                            onToast(httpWarn)
                            return@TextButton
                        }

                        settings.save(url, user, pass, enabled, dek)
                        running = true
                        result = null
                        Thread {
                            val r = DesktopSyncRunner.run(
                                baseUrl = url,
                                username = user,
                                password = pass,
                                payload = payload,
                                keyring = keyring,
                                certFingerprint = fingerprint,
                                onMerged = onMerged,
                                settings = settings,
                                // 界面已经确认过风险（或本来就是 https）
                                allowInsecure = insecureConfirmedNow(),
                            )

                            // ---- 回到 UI 线程再动状态 ----
                            //
                            // 上面整段 Thread 里**不能直接写** running / result
                            // —— Compose 的 MutableState 不是线程安全的。
                            // 而且 onToast 会触发父级重组，更必须在 UI 线程。
                            //
                            // b47 修过安卓的同一问题，桌面端当时漏了。
                            //
                            // Compose Desktop 的 UI 线程就是 AWT 事件线程，
                            // 所以用 SwingUtilities.invokeLater 投递。
                            javax.swing.SwingUtilities.invokeLater {
                                running = false
                                result = r
                                when (r) {
                                    is DesktopSyncResult.Success -> onToast(r.message)
                                    is DesktopSyncResult.Failure -> onToast(r.reason)
                                }
                            }
                        }.apply {
                            isDaemon = true
                            name = "desktop-sync"
                        }.start()
                    },
                    enabled = canRun,
                ) {
                    Text(
                        if (running) s.of(vault.i18n.StringKey.SD_SYNCING) else s.of(vault.i18n.StringKey.SD_SAVE_AND_SYNC),
                        color = if (canRun) c.accent else c.fg(0.25f),
                    )
                }
                // ---- 从远端接管 ----
                //
                // 和安卓端同一个位置（「关闭」左边）、同一个条件
                // （地址/账号/密码都填了才可点）、同一组文案。
                TextButton(
                    onClick = {
                        remotePassword = ""
                        showTakeover = true
                    },
                    enabled = canTakeover,
                ) {
                    Text(
                        s.of(vault.i18n.StringKey.SYNC_TAKEOVER_BUTTON),
                        color = if (canTakeover) c.accent else c.fg(0.25f),
                    )
                }

                TextButton(onClick = onDismiss, enabled = !running) {
                    Text(s.of(vault.i18n.StringKey.COMMON_CLOSE), color = c.fg(0.6f))
                }
            }
        },
    )

    // ---- 从远端接管的确认框 ----
    //
    // 独立一层，不在主对话框里嵌套——和安卓端一致。
    if (showTakeover) {
        TakeoverConfirmDialog(
            remotePassword = remotePassword,
            onRemotePasswordChange = { remotePassword = it },
            onCancel = {
                showTakeover = false
                remotePassword = ""
            },
            onConfirm = {
                showTakeover = false
                // 进入「进行中」：禁用「保存并同步」和「关闭」，
                // 避免另一个同步任务同时读写 vault.db
                running = true
                runTakeover(
                    url = url,
                    user = user,
                    pass = pass,
                    fingerprint = fingerprint,
                    remotePassword = remotePassword,
                    local = localVault,
                    // 接管按钮没走「保存并同步」那次确认，
                    // 所以这里必须重新问一次
                    allowInsecure = insecureConfirmedNow(),
                    alive = takeoverAlive,
                    throttle = throttle,
                    onDone = onDone@{ r ->
                        // 面板已销毁就什么都不做——用户点了关闭，
                        // 不该在后台把库换掉
                        //
                        // 用显式标签 `onDone@`：Kotlin 不支持
                        // 对具名参数 lambda 用 `return@参数名`。
                        if (!takeoverAlive.get()) {
                            // 面板已销毁。**必须关掉 keyring**——
                            // Success 里那个持有远端库 DEK，
                            // 不交给 onImported 就得自己擦。
                            if (r is vault.store.RemoteVaultImporter.Result.Success) {
                                runCatching { r.keyring.close() }
                            }
                            return@onDone
                        }

                        remotePassword = ""
                        running = false
                        when (r) {
                            is vault.store.RemoteVaultImporter.Result.Success -> {
                                // 接管换了整个库：keyring 和 payload 都要换。
                                //
                                // 不能只调 onMerged(payload)——那个不换 keyring，
                                // 而接管的 DEK 已经是远端那个了，
                                // 继续用旧 keyring 会读不了库。
                                //
                                // 顺手把 sync.properties 里的 WebDAV 密码
                                // 用**新 dek** 重新加密存一遍：
                                // 旧密文是用旧 dek 加的，接管后解不开了。
                                // 用新 DEK 重新加密 WebDAV 凭据。
                                //
                                // 失败必须告知用户——不说的话，
                                // 他下次打开同步面板发现密码框空了，
                                // 会以为「接管把同步配置弄坏了」。
                                val rewrapErr = runCatching {
                                    val newDek = r.keyring.requireDek()
                                    try {
                                        settings.save(url, user, pass, enabled, newDek)
                                    } finally {
                                        newDek.fill(0)
                                    }
                                }.exceptionOrNull()
                                if (rewrapErr != null) {
                                    onToast(
                                        s.of(vault.i18n.StringKey.SP_IMPORT_REWRAP_FAILED)
                                    )
                                }
                                onImported(r.keyring, r.payload, r.backupPath)
                                result = DesktopSyncResult.Success(
                                    String.format(
                                        s.of(vault.i18n.StringKey.SP_IMPORT_OK),
                                        r.entryCount,
                                    )
                                )
                                onToast(
                                    String.format(
                                        s.of(vault.i18n.StringKey.SP_IMPORT_OK),
                                        r.entryCount,
                                    )
                                )
                            }
                            is vault.store.RemoteVaultImporter.Result.Aborted -> {
                                // 用户中途取消，本地库没动过。
                                // 不提示（他自己点的取消，不需要解释）。
                                result = null
                            }
                            is vault.store.RemoteVaultImporter.Result.NotFound -> {
                                result = DesktopSyncResult.Failure(
                                    s.of(vault.i18n.StringKey.SP_NO_REMOTE_VAULT)
                                )
                            }
                            is vault.store.RemoteVaultImporter.Result.WrongPassword -> {
                                result = DesktopSyncResult.Failure(
                                    s.of(vault.i18n.StringKey.SP_IMPORT_WRONG_PW)
                                )
                            }
                            is vault.store.RemoteVaultImporter.Result.Failure -> {
                                result = DesktopSyncResult.Failure(
                                    r.message + if (r.hint.isNotBlank()) "\n${r.hint}" else ""
                                )
                            }
                        }
                    },
                )
            },
        )
    }
}

/**
 * 执行接管。**必须跑在后台线程**，结果用 `SwingUtilities.invokeLater`
 * 回 UI 线程。
 *
 * @param remotePassword 远端库的主密码（不是本机的）
 * @param local 平台侧本地库操作（备份 + 原子替换）
 * @param onDone 回 UI 线程后的回调
 */
private fun runTakeover(
    url: String,
    user: String,
    pass: String,
    fingerprint: String,
    remotePassword: String,
    local: vault.store.RemoteVaultImporter.LocalVault,
    /** 用户是否已确认过用 http:// 明文传凭据。 */
    allowInsecure: Boolean,
    /** 对话框是否还活着；false 表示用户已关闭，不该再写盘。 */
    alive: java.util.concurrent.atomic.AtomicBoolean,
    /** 验密限速器（和 verifyPassword 共用同一个实例）。 */
    throttle: vault.store.UnlockThrottle,
    onDone: (vault.store.RemoteVaultImporter.Result) -> Unit,
) {
    // ---- 接管也必须过 http 检查 ----
    //
    // 同步主路径有这套保护，接管是一条**独立的下载路径**，
    // 不拦的话攻击者只要诱导用户点另一个按钮就能绕过。
    //
    // `NOT_HTTP` 始终拒绝；`PLAINTEXT_HTTP` 要 allowInsecure。
    when (vault.sync.SyncUrlCheck.check(url.trim())) {
        vault.sync.SyncUrlCheck.Level.OK -> Unit
        vault.sync.SyncUrlCheck.Level.PLAINTEXT_HTTP -> if (!allowInsecure) {
            onDone(
                vault.store.RemoteVaultImporter.Result.Failure(
                    vault.i18n.AppStrings.of(vault.i18n.StringKey.SYNC_HTTP_WARNING),
                )
            )
            return
        }
        vault.sync.SyncUrlCheck.Level.NOT_HTTP -> {
            onDone(
                vault.store.RemoteVaultImporter.Result.Failure(
                    vault.i18n.AppStrings.of(vault.i18n.StringKey.SYNC_NOT_HTTP_WARNING),
                )
            )
            return
        }
    }

    Thread {
        val r = runCatching {
            val base = url.trimEnd('/')
            val uri = java.net.URI(base)
            val origin = buildString {
                append(uri.scheme).append("://").append(uri.host)
                if (uri.port > 0) append(":").append(uri.port)
            }
            val dirPath = (uri.path ?: "/").trimEnd('/')

            val client = vault.sync.HttpWebDavClient(
                baseUrl = origin,
                username = user,
                password = pass,
                trustedCertSha256 = fingerprint.takeIf { it.isNotBlank() },
            )

            vault.store.RemoteVaultImporter.import(
                client = client,
                vaultPath = "$dirPath/vault.db",
                local = local,
                remotePassword = remotePassword.toCharArray(),
                // 用户关掉对话框就中止——在写盘之前，不是之后
                shouldAbort = { !alive.get() },
                throttle = throttle,
            )
        }.getOrElse {
            vault.store.RemoteVaultImporter.Result.Failure(
                vault.i18n.AppStrings.of(vault.i18n.StringKey.SP_IMPORT_FAILED_GENERIC),
            )
        }

        javax.swing.SwingUtilities.invokeLater { onDone(r) }
    }.apply {
        isDaemon = true
        name = "desktop-takeover"
    }.start()
}

@Composable
private fun syncColors(): androidx.compose.material.TextFieldColors {
    val c = LocalVaultColors.current
    return TextFieldDefaults.outlinedTextFieldColors(
        textColor = c.fg(1f),
        focusedBorderColor = c.accent,
        unfocusedBorderColor = c.fg(0.12f),
        focusedLabelColor = c.accent,
        unfocusedLabelColor = c.fg(0.4f),
    )
}

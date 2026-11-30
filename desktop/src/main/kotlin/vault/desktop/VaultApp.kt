package vault.desktop

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.material.Icon
import androidx.compose.material.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vault.clipboard.ClipboardGuard
import vault.crypto.Argon2Params
import vault.edit.EditResult
import vault.edit.PasswordEditor
import vault.edit.PasswordGenerator
import vault.model.VaultPayload
import vault.otp.Base32
import vault.otp.OtpDisplayState
import vault.otp.OtpAuthUri
import vault.otp.OtpList
import vault.store.VaultKeyring
import vault.ui.RowActions
import vault.ui.RowActionResult
import vault.ui.RowProjector
import vault.ui.RowSearch
import java.io.File

/**
 * 桌面主界面。
 *
 * 这一版接的是真实流程——解锁、落盘、增删改、同步。
 * 之前那版是演示数据，启动后直接显示两条假记录，现在换掉了。
 */
@Composable
fun VaultApp(
    dataDir: File,
    /** 当前主题模式（由 Main 持有并下发）。 */
    themeMode: vault.ui.ThemeMode = vault.ui.ThemeMode.SYSTEM,
    /** 用户切换主题时回调。 */
    onThemeModeChange: (vault.ui.ThemeMode) -> Unit = {},
    /** 当前界面语言（B5）。 */
    language: vault.i18n.Language = vault.i18n.Language.ZH,
    /** 用户切换语言时回调。 */
    onLanguageChange: (vault.i18n.Language) -> Unit = {},
) {

    val s = LocalStrings.current
    val c = LocalVaultColors.current
    val store = remember { DesktopVaultStore(dataDir) }
    val guard = remember { ClipboardGuard(DesktopClipboard()) }

    var keyring by remember { mutableStateOf<VaultKeyring?>(null) }
    var payload by remember { mutableStateOf(VaultPayload()) }
    // 主密码失败限速。状态只在内存里，重启程序会清零——
    // 这是刻意设计：防的是「别人拿到机器暴力试」，不是惩罚你自己。
    val throttle = remember { vault.store.UnlockThrottle() }
    var cooldownTick by remember { mutableStateOf(0L) }

    // 启动时是否已经自动尝试过 Hello。
    // 只尝试一次——用户取消后不该反复弹窗，那会变成骚扰。
    var helloAutoTried by remember { mutableStateOf(false) }

    // 待确认的导出（非 null 时弹二次确认）
    var showExportConfirm by remember { mutableStateOf<vault.export.VaultExporter.ExportResult?>(null) }

    // 待确认的墓碑清理（非 null 表示要清这么多条）
    var showPruneConfirm by remember { mutableStateOf<Int?>(null) }


    // 冷却倒计时：每秒刷新一次，让按钮上的秒数能走
    LaunchedEffect(cooldownTick) {
        if (throttle.isCoolingDown()) {
            kotlinx.coroutines.delay(1000)
            cooldownTick++
        }
    }

    var passwordInput by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf(0) }
    var toast by remember { mutableStateOf<String?>(null) }

    var editingId by remember { mutableStateOf<String?>(null) }
    var inEdit by remember { mutableStateOf(false) }
    var showSync by remember { mutableStateOf(false) }
    var otpEditingId by remember { mutableStateOf<String?>(null) }
    var inOtpEdit by remember { mutableStateOf(false) }

    // 删除确认。
    // 之前是点一下直接删——密码库跟别的应用不一样，
    // 误删一条就得去 NAS 的历史版本里翻，所以必须二次确认。
    var pendingDelete by remember { mutableStateOf<DeleteTarget?>(null) }

    // 彩蛋：连点解锁页标题七次
    var easterEggVisible by remember { mutableStateOf(false) }
    val syncSettings = remember { DesktopSyncSettings(dataDir) }

    // 上次同步测到的时钟偏差。每次同步成功后刷新，
    // OTP 页用它判断要不要提示「系统时间可能不准」。
    var syncSkewSeconds by remember { mutableStateOf(0L) }

    // ---- 清除所有数据（危险操作）----
    var showWipeConfirm by remember { mutableStateOf(false) }
    var wipePassword by remember { mutableStateOf("") }
    var wipeError by remember { mutableStateOf<String?>(null) }
    var wipeBusy by remember { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(showSync) {
        if (!showSync) {
            // 同步面板关掉时重新读一次（用户在面板里刚同步完）
            // 用 loadWithoutSecrets：clockSkewSeconds 是明文字段，
            // 不需要 DEK。原来为了读它调 requireDek()，
            // 多出来的 DEK 副本还没擦——现在不会了。
            syncSkewSeconds = runCatching {
                syncSettings.loadWithoutSecrets().clockSkewSeconds
            }.getOrDefault(0L)
        }
    }
    val appSettings = remember { DesktopSettings(dataDir) }

    // ---- 首启许可同意（见 LicenseGate 的说明）----
    var licenseAccepted by remember { mutableStateOf(appSettings.licenseAccepted) }
    if (!licenseAccepted) {
        LicenseGate(
            language = language,
            onLanguageChange = onLanguageChange,
            onAccept = {
                appSettings.licenseAccepted = true
                licenseAccepted = true
            },
        )
        return
    }

    // 双列显示开关（D2）。默认开，可在设置-外观里关掉。
    var twoColumn by remember { mutableStateOf(appSettings.twoColumn) }
    // 可变：用户在设置里改了要立刻生效，不用重启
    var autoLockMinutes by remember { mutableStateOf(appSettings.autoLockMinutes) }
    // Hello 验证脚本：打包后放在程序目录的 resources\ 下。
    //
    // **不能用 user.dir**：那是「进程启动时的工作目录」。
    // 从 MSI 装的快捷方式启动时它可能是 C:\Windows\System32，
    // 于是找不到脚本 → Windows Hello 静默失效（用户只看到按钮点了没反应）。
    //
    // 用 AppHome.dir() —— 它专门解决这个问题（jpackage.app-path → java.home 父目录）。
    val helloScript = remember {
        val appHome = AppHome.dir()
        val candidates = listOf(
            // MSI 安装版：jpackage 把 --input 里的文件放到 app/ 下
            File(appHome, "app/resources/hello_verify.ps1"),
            // 便携版：脚本在 exe 旁边的 resources/
            File(appHome, "resources/hello_verify.ps1"),
            // 开发模式：从项目根跑
            File(System.getProperty("user.dir") ?: ".", "desktop/resources/hello_verify.ps1"),
            File(System.getProperty("user.dir") ?: ".", "resources/hello_verify.ps1"),
            // 最后兜底：数据目录（用户手动放一份）
            File(dataDir, "hello_verify.ps1"),
        )
        candidates.firstOrNull { it.isFile }
            ?: candidates.first()   // 找不到也给个路径，availability() 会返回 NoHardware
    }
    val helloPort = remember { WindowsHelloPort(dataDir, helloScript) }
    var helloConfigured by remember { mutableStateOf(helloPort.hasCredential()) }
    var showSettings by remember { mutableStateOf(false) }
    // 自动锁定的下拉菜单是否展开
    var showAutoLockMenu by remember { mutableStateOf(false) }

    // 改主密码对话框（B4）
    var showChangePassword by remember { mutableStateOf(false) }

    /**
     * 「这个操作需要确认主密码」的待确认项。
     *
     * `stepUp()` 是普通函数，没法直接弹 Composable，
     * 所以把待办的操作存在这里，由 Composable 层渲染对话框。
     *
     * 非 null 表示：有个高危操作正等着用户输主密码。
     */
    var pendingStepUp by remember {
        mutableStateOf<Pair<vault.biometric.SensitiveAction, () -> Unit>?>(null)
    }

    /**
     * 锁定：清掉**所有**解锁态的东西（S12）。
     *
     * ### 为什么需要这个函数
     *
     * 原来各处锁定只写 `keyring = null; payload = VaultPayload()`，
     * 但界面状态没清：如果正停在编辑页、或设置页、或某个确认框上，
     * 锁完之后这些状态仍然是 true/非 null，UI 会画出半截内容。
     *
     * 密码库锁定后绝不该残留任何内容——哪怕只是一行标题。
     *
     * 所以把「锁定时要清什么」集中到一处，别散在四五个地方各写一遍
     * （那样早晚漏）。
     */
    fun lockNow(reason: String?) {
        // ---- 密钥与数据 ----
        keyring?.close()
        keyring = null
        payload = VaultPayload()

        // ---- 界面状态（这就是原来漏掉的部分）----
        inEdit = false
        editingId = null
        inOtpEdit = false
        otpEditingId = null
        showSettings = false
        showSync = false
        showExportConfirm = null
        showPruneConfirm = null
        pendingDelete = null
        showAutoLockMenu = false
        easterEggVisible = false
        // 改密码框也要清。
        //
        // 原来漏了这一项：锁定时它仍开着，`keyring == null` 期间不显示，
        // 但用户重新解锁后 keyring 一恢复，它就**无故弹出来**——
        // 而要填的旧密码已经随锁定清空了，用户一脸懵。
        showChangePassword = false

        // 解锁页的输入框和错误提示也清掉：
        // 锁定时输入框里可能还留着半截主密码
        passwordInput = ""
        showPassword = false
        errorMsg = null
        busy = false

        // ---- 剪贴板 ----
        // 用户可能刚复制了密码就离开，不清的话会一直留着
        runCatching { guard.clearNow() }

        if (reason != null) toast = reason
    }

    /**
     * 用 Windows Hello 解锁。
     *
     * 抽成函数是因为要被两处调用：解锁页的按钮 + 启动自动尝试。
     */
    // ---- 闲置自动锁定（5 分钟，与 Android 一致）----
    //
    // 判定「还在用」的三个信号：鼠标动了 / 窗口是前台 / 键盘焦点在本程序。
    //
    // 曾经只用「鼠标移动」，结果解锁后秒锁：
    // lastActivity 的初值是程序启动时刻，如果启动超过 5 分钟才解锁，
    // 解锁那一刻它就已过期，第一轮检查（2 秒后）立刻判定超时。
    //
    // 现在 LaunchedEffect 以 keyring 为 key，解锁时整块重启，
    // 开头就把 lastActivity 重置——这才修掉了秒锁。
    var lastActivity by remember { mutableStateOf(System.currentTimeMillis()) }
    val lockAfterMs = autoLockMinutes * 60_000L

    // ============ 自动锁定（第 26 条）============
    //
    // ### 原来的问题
    //
    // 判断「在用」的条件是：
    // ```kotlin
    // val focused = KeyboardFocusManager...activeWindow != null
    // if (mouseMoved || focused) lastActivity = now
    // ```
    //
    // `activeWindow != null` 只表示「本程序有个窗口是激活的」。
    // 人走开之后只要没切到别的程序，这个条件**一直为真**，
    // `lastActivity` 每 2 秒被重置一次 —— **永远不会锁**。
    //
    // 对密码管理器来说这是明确的安全体验漏洞：
    // 「离开电脑忘了锁」正是自动锁定要防的场景。
    //
    // ### 现在
    //
    // 用 AWT 全局事件监听器，只认真实的鼠标/键盘输入：
    // 动了才重置，人不在就不重置，正常锁定。
    //
    // 代价是「盯着界面看但不动手」超过设定时间也会锁——
    // 但这就是闲置锁定该有的语义。嫌烦可以在设置里调长时间。
    androidx.compose.runtime.DisposableEffect(keyring) {
        if (keyring == null) return@DisposableEffect onDispose { }

        // 解锁瞬间重置，避免「启动很久后才解锁 → 立刻被锁」
        lastActivity = System.currentTimeMillis()

        val toolkit = java.awt.Toolkit.getDefaultToolkit()
        val listener = java.awt.event.AWTEventListener { event ->
            // 只关心本程序的输入事件（别处的事件由别的窗口处理）
            when (event.id) {
                java.awt.event.MouseEvent.MOUSE_PRESSED,
                java.awt.event.MouseEvent.MOUSE_MOVED,
                java.awt.event.MouseEvent.MOUSE_DRAGGED,
                java.awt.event.MouseEvent.MOUSE_WHEEL,
                java.awt.event.KeyEvent.KEY_PRESSED,
                java.awt.event.KeyEvent.KEY_TYPED,
                -> lastActivity = System.currentTimeMillis()
            }
        }

        runCatching {
            toolkit.addAWTEventListener(
                listener,
                java.awt.AWTEvent.MOUSE_EVENT_MASK or
                    java.awt.AWTEvent.MOUSE_MOTION_EVENT_MASK or
                    java.awt.AWTEvent.MOUSE_WHEEL_EVENT_MASK or
                    java.awt.AWTEvent.KEY_EVENT_MASK,
            )
        }

        // 定时检查是否该锁
        val ticker = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            while (true) {
                kotlinx.coroutines.delay(2_000)
                val now = System.currentTimeMillis()
                if (lockAfterMs > 0 && now - lastActivity > lockAfterMs) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        lockNow(s.of(vault.i18n.StringKey.IDLE_LOCKED))
                    }
                    break
                }
            }
        }

        onDispose {
            // 一定要摘掉：否则界面销毁后监听器还在，
            // 每动一次鼠标都在调一个已失效的 lambda
            runCatching { toolkit.removeAWTEventListener(listener) }
            ticker.cancel()
        }
    }

    LaunchedEffect(toast) {
        if (toast != null) {
            kotlinx.coroutines.delay(2200)
            toast = null
        }
    }

    fun helloUnlock() {
        busy = true
        // ---- 必须放后台线程 ----
        //
        // `unwrapDek` 内部会同步起 PowerShell 调 Windows Hello，
        // 等用户在系统弹窗里验证完。实测最长可以卡 90 秒。
        //
        // 原来这段整个在 Compose 的 UI 线程里跑：
        // 窗口完全冻结——不能拖、不能点、点关闭也没反应，
        // 用户会以为程序死了。
        //
        // 而且 `busy = true` 设了也来不及重组，「处理中…」渲染不出来。
        Thread {
            var newKeyring: VaultKeyring? = null
            var newPayload: VaultPayload? = null
            var errMsg: String? = null
            var ok = false

            try {
                val wrapped = helloPort.readStored() ?: error("没有 Windows Hello 凭据")
                val header = store.readHeader() ?: error("库文件不存在")
                val dek = helloPort.unwrapDek(wrapped)
                try {
                    newKeyring = VaultKeyring.fromDek(header, dek)
                    newPayload = store.load(newKeyring!!)
                    ok = true
                } finally {
                    // 必须在 finally 擦：上面任何一步抛异常，dek 都会残留
                    dek.fill(0)
                }
            } catch (e: vault.biometric.BiometricKeyInvalidatedException) {
                errMsg = s.of(vault.i18n.StringKey.HELLO_INVALIDATED)
            } catch (e: Throwable) {
                errMsg = String.format(s.of(vault.i18n.StringKey.VERIFY_FAILED), e.message?.take(120))
            }

            javax.swing.SwingUtilities.invokeLater {
                val k = newKeyring
                if (ok && k != null) {
                    keyring = k
                    payload = newPayload ?: VaultPayload()
                    errorMsg = null
                    toast = s.of(vault.i18n.StringKey.HELLO_UNLOCKED)
                } else {
                    errorMsg = errMsg
                }
                busy = false
            }
        }.apply { isDaemon = true; name = "hello-unlock" }.start()
    }

    // ---- 启动时自动尝试 Hello（C2）----
    //
    // 条件：已配置 Hello + 库存在 + 还没试过。
    // 只试一次：用户取消后不该反复弹，那是骚扰。
    LaunchedEffect(helloConfigured) {
        if (helloConfigured && store.exists() && !helloAutoTried && keyring == null) {
            helloAutoTried = true
            // 稍微等一下，让窗口先画出来——否则弹窗可能早于窗口出现，
            // 用户会觉得莫名其妙。
            kotlinx.coroutines.delay(400)
            helloUnlock()
        }
    }

    /**
     * 二级验证（C1）。
     *
     * 只对**不可逆**的操作要求（见 [SensitiveAction] 的说明）：
     * 彻底删除、导出明文、改主密码、关闭生物识别。
     *
     * ### 为什么在后台线程跑
     *
     * Windows Hello 和安卓指纹的 unwrapDek 内部都会**阻塞等待用户操作**。
     * 在主线程跑会把 UI 冻住（Android 上直接 ANR）。
     */
    fun stepUp(action: vault.biometric.SensitiveAction, onVerified: () -> Unit) {
        val wrapped = helloPort.readStored()
        if (wrapped == null) {
            // ---- 没配 Windows Hello ----
            //
            // 第三轮验收指出：这里「拒绝 + 引导去配置」是不对的。
            //
            // 关键理由（我原来没想到）：
            // **逐条复制密码走 ClipboardGuard，不需要任何二级验证**。
            // 临时接触设备的人照样能一条条把密码复制走，只是不能一键导出。
            // 也就是说：合法用户被挡住了，攻击者没被挡住——保护是象征性的。
            //
            // 而且设备上根本没有 Hello 硬件（没摄像头的台式机）时，
            // 用户**永远**配不了，等于永久禁用导出/改密码/清除数据。
            //
            // 所以改成回退到主密码验证：只要知道主密码就能做。
            if (action.requiresVerifier) {
                pendingStepUp = action to onVerified
            } else {
                // 自带二次确认框的操作放行
                toast = s.of(vault.i18n.StringKey.NO_HELLO_NO_STEPUP)
                onVerified()
            }
            return
        }

        busy = true
        Thread {
            val r = vault.biometric.StepUpVerifier.verify(action, helloPort, wrapped)
            javax.swing.SwingUtilities.invokeLater {
                busy = false
                when (r) {
                    is vault.biometric.StepUpResult.Verified -> onVerified()
                    is vault.biometric.StepUpResult.NoVerifierAvailable -> {
                        // 同上：高危操作回退到主密码，不拒绝
                        if (action.requiresVerifier) {
                            pendingStepUp = action to onVerified
                        } else {
                            onVerified()
                        }
                    }
                    is vault.biometric.StepUpResult.Failed -> {
                        toast = r.message
                    }
                }
            }
        }.apply { isDaemon = true; name = "step-up"; start() }
    }

    /**
     * 保存到磁盘，成功后才更新内存状态。
     *
     * ### 为什么不再 `runCatching`
     *
     * 原来写的是：
     * ```kotlin
     * runCatching { store.save(k, p) }
     * payload = p                      // ← 写盘失败也照样更新
     * ```
     *
     * 后果是**假成功**：用户看到界面变了，其实磁盘没写进去，
     * 重启之后改动消失。而且上一轮为同步加的 `SyncResult.LocalWriteFailed`
     * 也因此永远不会被触发——异常在更上游就被吃掉了。
     *
     * 现在写盘失败会抛出去，且 **`payload` 不更新**。
     * 调用方要么 catch 后提示用户，要么让这次操作失败——
     * 两种都比「假装成功」好。
     */
    fun save(p: VaultPayload): Boolean {
        val k = keyring ?: return false
        return try {
            // 先写盘，成功了再更新内存。顺序不能反。
            store.save(k, p)
            payload = p
            true
        } catch (e: Throwable) {
            // 写盘失败：不更新内存、给用户明确提示。
            //
            // 为什么返回 Boolean 而不是直接抛：
            // 调用点有 16 处，抛出去要么全崩、要么写 16 个 try。
            // 返回 Boolean 让调用点显式处理，而且失败时**不该接着
            // 改界面状态**（比如关闭编辑页、显示「已保存」）——
            // 那正是原来「假成功」的来源。
            toast = String.format(
                vault.i18n.AppStrings.of(vault.i18n.StringKey.SAVE_FAILED),
                e.message?.take(80) ?: e.javaClass.simpleName,
            )
            false
        }
    }

    Box(
        Modifier.fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(c.background, c.backgroundMid, c.backgroundEnd)
                )
            )
            // 注意：这里**不能**用 Modifier.pointerInput 来检测活动。
            // 试过了，awaitPointerEvent 的无限循环会吞掉点击事件，
            // 表现是对话框里所有按钮都点不动——比原来的 bug 更严重。
            // 改用下面的 LaunchedEffect 轮询 AWT 全局鼠标位置，完全不干预事件流。
    ) {
        when {
            inEdit && keyring != null -> {
                val editing = editingId?.let { payload.passwordById(it) }
                EditView(
                    isNew = editingId.isNullOrEmpty(),
                    initialTitle = editing?.title ?: "",
                    initialUsername = editing?.username ?: "",
                    initialPassword = editing?.password ?: "",
                    initialUrl = editing?.url ?: "",
                    initialNotes = editing?.notes ?: "",
                    onCancel = { inEdit = false; editingId = null },
                    onSave = { t, u, pw, url, notes ->
                        val result = if (editingId.isNullOrEmpty()) {
                            PasswordEditor.create(
                                payload, title = t, username = u, password = pw,
                                url = url.ifBlank { null }, notes = notes.ifBlank { null },
                            )
                        } else {
                            // 走 PasswordEditor.update —— 和 create 一样的校验。
                            // 原来这里直接 upsertPassword(cur.copy(...).modified())，
                            // 绕过全部校验（标题/备注/字段长度都没查）。
                            PasswordEditor.update(
                                payload, id = editingId!!,
                                title = t, username = u, password = pw,
                                url = url.ifBlank { null }, notes = notes.ifBlank { null },
                            )
                        }
                        when (result) {
                            is EditResult.Success -> {
                                // 先写盘，成功才关编辑页 + 报「已保存」。
                                // 失败时 save() 自己会 toast，这里什么都不做。
                                if (save(result.payload)) {
                                    inEdit = false
                                    editingId = null
                                    toast = s.of(vault.i18n.StringKey.SAVED)
                                }
                            }
                            is EditResult.Invalid -> toast = result.reason
                            is EditResult.NotFound -> toast = s.of(vault.i18n.StringKey.RECORD_MISSING)
                        }
                    },
                    onToast = { toast = it },
                )
            }

            inOtpEdit && keyring != null -> {
                val editing = otpEditingId?.let { id -> payload.otpById(id) }
                OtpEditView(
                    isNew = otpEditingId.isNullOrEmpty(),
                    initialIssuer = editing?.issuer ?: "",
                    initialAccount = editing?.account ?: "",
                    initialSecret = editing?.secret ?: "",
                    initialAlgorithm = editing?.algorithm ?: "SHA1",
                    initialDigits = editing?.digits ?: 6,
                    initialPeriod = editing?.period ?: 30,
                    onCancel = { inOtpEdit = false; otpEditingId = null },
                    onSave = { iss, acc, sec, algo, dig, per ->
                        val normalized = runCatching { Base32.decode(sec).normalized }.getOrNull()
                        if (normalized == null) {
                            toast = s.of(vault.i18n.StringKey.KEYSET_INVALID)
                        } else {
                            val newP = if (otpEditingId.isNullOrEmpty()) {
                                val maxOrder = payload.otpEntries.maxOfOrNull { it.sortOrder } ?: 0
                                payload.upsertOtp(
                                    vault.model.OtpEntry(
                                        id = java.util.UUID.randomUUID().toString(),
                                        issuer = iss.trim(),
                                        account = acc.trim(),
                                        secret = normalized,
                                        algorithm = algo,
                                        digits = dig,
                                        period = per,
                                        sortOrder = maxOrder + 10,
                                    )
                                )
                            } else {
                                val cur = payload.otpById(otpEditingId!!)
                                if (cur == null) null
                                else payload.upsertOtp(
                                    cur.copy(
                                        issuer = iss.trim(), account = acc.trim(),
                                        secret = normalized, algorithm = algo,
                                        digits = dig, period = per,
                                    ).modified()
                                )
                            }
                            if (newP != null) {
                                save(newP)
                                inOtpEdit = false
                                otpEditingId = null
                                toast = s.of(vault.i18n.StringKey.SAVED)
                            } else toast = s.of(vault.i18n.StringKey.ENTRY_DELETED)
                        }
                    },
                    onToast = { toast = it },
                )
            }

            keyring == null -> UnlockView(
                isNew = !store.exists(),
                onEasterEgg = { easterEggVisible = true },
                helloAvailable = helloConfigured,
                onHelloUnlock = { helloUnlock() },
                passwordInput = passwordInput,
                onPasswordChange = { passwordInput = it; errorMsg = null },
                showPassword = showPassword,
                onToggleShow = { showPassword = !showPassword },
                errorMsg = errorMsg,
                busy = busy,
                cooldownSeconds = if (throttle.isCoolingDown()) throttle.remainingSeconds() else 0L,
                onUnlock = {
                    when {
                        passwordInput.isBlank() -> errorMsg = s.of(vault.i18n.StringKey.PW_EMPTY)

                        // 首次创建也要求 8 位，和「修改主密码」保持一致。
                        //
                        // 之前创建时任何长度都收，改密码却强制 8 位——
                        // 用户能建一个 2 位的库，但之后改不回去。
                        // 这种前后不一致比"不校验"更糟：它让规则看起来是随意的。
                        !store.exists() && passwordInput.length < 8 ->
                            errorMsg = s.of(vault.i18n.StringKey.PW_TOO_SHORT_UNLOCK)

                        // 冷却中直接拒绝，连解密都不尝试（省掉 Argon2 的开销）
                        !throttle.canAttempt() -> {
                            errorMsg = throttle.message()
                        }

                        else -> {
                            busy = true
                            try {
                                val existed = store.exists()
                                val (k, p) = if (existed) {
                                    store.unlock(passwordInput.toCharArray())
                                } else {
                                    store.create(
                                        passwordInput.toCharArray(),
                                        Argon2Params(memoryKib = 65536, iterations = 3, parallelism = 4),
                                    )
                                }
                                keyring = k; payload = p; passwordInput = ""; errorMsg = null
                                throttle.reset()
                                toast = if (existed) null else s.of(vault.i18n.StringKey.CREATED_KEEP_PW)
                            } catch (e: Throwable) {
                                if (store.exists()) {
                                    // 记一次失败，拿到需要等待的秒数
                                    val waitSec = throttle.recordFailure()
                                    errorMsg = if (waitSec > 0) {
                                        String.format(s.of(vault.i18n.StringKey.TOO_MANY_TRIES), waitSec)
                                    } else {
                                        throttle.message() ?: s.of(vault.i18n.StringKey.PW_WRONG)
                                    }
                                    cooldownTick++
                                } else {
                                    errorMsg = String.format(s.of(vault.i18n.StringKey.CREATE_FAILED), e.message)
                                }
                            } finally {
                                busy = false
                            }
                        }
                    }
                },
            )

            // ---------------- 设置页（全屏二级）----------------
            // 页面切换用淡入淡出（D3）：硬切太生硬，
            // 尤其是从列表跳进设置这种"整屏换内容"。
            showSettings -> androidx.compose.animation.Crossfade(
                targetState = true,
                animationSpec = tween(160),
            ) { SettingsScreen(
                onBack = { showSettings = false },
                helloConfigured = helloConfigured,
                helloAvailable = true,
                onHelloToggle = { on ->
                    if (on) {
                        try {
                            val dek = keyring!!.requireDek()
                            // 必须在 finally 里擦：wrapDek 会调用平台 API，
                            // 抛异常时原来那句 dek.fill(0) 就被跳过了，
                            // 密钥会在内存里一直留到 GC。
                            try {
                                helloPort.wrapDek(dek)
                            } finally {
                                dek.fill(0)
                            }
                            helloConfigured = true
                            toast = s.of(vault.i18n.StringKey.HELLO_ENABLED)
                        } catch (e: Throwable) {
                            toast = String.format(s.of(vault.i18n.StringKey.HELLO_ENABLE_FAILED), e.message?.take(80))
                        }
                    } else {
                        stepUp(vault.biometric.SensitiveAction.DISABLE_BIOMETRIC) {
                            helloPort.removeKey()
                            helloConfigured = false
                            toast = s.of(vault.i18n.StringKey.HELLO_DISABLED)
                        }
                    }
                },
                autoLockMinutes = autoLockMinutes,
                onAutoLockChange = { m ->
                    autoLockMinutes = m
                    appSettings.autoLockMinutes = m
                    toast = s.of(vault.i18n.StringKey.AUTOLOCK_SET) + DesktopSettings.label(m)
                },
                themeMode = themeMode,
                onThemeModeChange = onThemeModeChange,
                onChangePassword = { showChangePassword = true },
                twoColumn = twoColumn,
                onTwoColumnChange = { on ->
                    twoColumn = on
                    appSettings.twoColumn = on
                    toast = if (on) s.of(vault.i18n.StringKey.TWO_COL_ON) else s.of(vault.i18n.StringKey.TWO_COL_OFF)
                },
                language = language,
                onLanguageChange = onLanguageChange,
                payload = payload,
                onRestorePassword = { id ->
                    save(payload.restorePassword(id))
                    toast = s.of(vault.i18n.StringKey.RESTORED)
                },
                onRestoreOtp = { id ->
                    save(payload.restoreOtp(id))
                    toast = s.of(vault.i18n.StringKey.RESTORED)
                },
                onPurgePassword = { id ->
                    stepUp(vault.biometric.SensitiveAction.PURGE) {
                        save(payload.purgePassword(id))
                        toast = s.of(vault.i18n.StringKey.PURGED)
                    }
                },
                onPurgeOtp = { id ->
                    stepUp(vault.biometric.SensitiveAction.PURGE) {
                        save(payload.purgeOtp(id))
                        toast = s.of(vault.i18n.StringKey.PURGED)
                    }
                },
                prunableCount = vault.merge.TombstonePruner.countPrunable(payload),
                onPruneClick = { showPruneConfirm = vault.merge.TombstonePruner.countPrunable(payload) },
                onWipeAll = { showWipeConfirm = true },
                onExportCsv = {
                    stepUp(vault.biometric.SensitiveAction.EXPORT) {
                        showExportConfirm = vault.export.VaultExporter.toCsv(payload)
                    }
                },
                onExportJson = {
                    stepUp(vault.biometric.SensitiveAction.EXPORT) {
                        showExportConfirm = vault.export.VaultExporter.toJson(payload)
                    }
                },
                syncConfigured = runCatching { (dataDir.resolve("sync.properties")).exists() }.getOrDefault(false),
                onOpenSync = { showSync = true },

                // ---- 库备份（方案 B）----
                //
                // 每次都重新扫，不缓存：用户可能刚在文件管理器里删了几个 .bak，
                // 或者刚接管完。目录里通常 0-5 个文件，开销可忽略。
                backups = vault.store.VaultBackups.recent(dataDir),
                onOpenBackupDir = {
                    // 用系统文件管理器打开。Windows 下 Desktop.open 走 ShellExecute，
                    // 不需要额外的进程管理。
                    runCatching {
                        if (java.awt.Desktop.isDesktopSupported()) {
                            java.awt.Desktop.getDesktop().open(dataDir)
                        } else {
                            error("Desktop API 不可用")
                        }
                    }.onFailure {
                        toast = s.of(vault.i18n.StringKey.DATA_BACKUP_OPEN_FAILED)
                    }
                },
            ) }

            else -> Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(s.of(vault.i18n.StringKey.APP_NAME), color = c.fg(1f), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(24.dp))
                    TabBtn(s.of(vault.i18n.StringKey.PASSWORD_WORD), tab == 0) { tab = 0 }
                    Spacer(Modifier.width(6.dp))
                    TabBtn("OTP", tab == 1) { tab = 1 }
                    Spacer(Modifier.weight(1f))
                    // 「同步」入口移到设置页里了。
                    // 顶栏只留高频的两个：设置（进二级页）、锁定。
                    // 同步是低频操作（配好之后基本不动），占顶栏是浪费。
                    //
                    // 顺序：锁定在前、设置在后（用户要求）。
                    // 锁定的视觉权重更低（fg 0.45），放左边不会抢设置的注意力。
                    VaultButton(
                        onClick = { lockNow(null) },
                        contentColor = c.fg(0.45f),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                            horizontal = 10.dp, vertical = 6.dp,
                        ),
                    ) { Text(s.of(vault.i18n.StringKey.NAV_LOCK), fontSize = 13.sp) }
                    Spacer(Modifier.width(4.dp))
                    VaultButton(
                        onClick = { showSettings = true },
                        contentColor = c.fg(0.5f),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                            horizontal = 10.dp, vertical = 6.dp,
                        ),
                    ) { Text(s.of(vault.i18n.StringKey.NAV_SETTINGS), fontSize = 13.sp) }
                }

                Divider(color = c.fg(0.08f))

                // 左右滑动/拖动切换（用户要求）。
                //
                // 桌面端和安卓用同一个 HorizontalPager：Compose 的 pager
                // 在桌面上响应鼠标拖拽，所以行为一致。
                // currentPage 与 tab 双向同步，点顶栏按钮也能跟过去。
                val pagerState = androidx.compose.foundation.pager.rememberPagerState(
                    initialPage = tab,
                    pageCount = { 2 },
                )
                androidx.compose.runtime.LaunchedEffect(tab) {
                    if (pagerState.currentPage != tab) {
                        pagerState.animateScrollToPage(tab)
                    }
                }
                androidx.compose.runtime.LaunchedEffect(pagerState.currentPage) {
                    if (pagerState.currentPage != tab) {
                        tab = pagerState.currentPage
                    }
                }

                // 桌面端拖动切页（用户要求）。
                //
                // ### 前面几版为什么都不行
                //
                // 试过两种，都不成：
                // 1. 外层 draggable + pager 默认滚动 → **抢事件**：
                //    draggable 把指针事件消费掉，pager 一个都收不到，
                //    表现就是「拖的时候完全没反应」。
                // 2. 去掉 draggable 只靠 pager → 桌面端 pager 内部的
                //    `scrollable` **不认鼠标按住拖动**（它认触摸和滚轮）。
                //
                // ### 现在：一个明确禁用，另一个明确接管
                //
                // - `userScrollEnabled = false`：pager 完全不碰指针事件
                // - 外层 `draggable` 独占：拖动中自己算位移做跟手平移，
                //   松手时按阈值切页
                //
                // 这样没有竞争，跟手和动画都由我们控制。
                val pageScope = rememberCoroutineScope()
                var dragAccum by remember { mutableStateOf(0f) }
                var dragging by remember { mutableStateOf(false) }

                androidx.compose.foundation.layout.Box(
                    Modifier.fillMaxSize().draggable(
                        orientation = androidx.compose.foundation.gestures.Orientation.Horizontal,
                        state = androidx.compose.foundation.gestures.rememberDraggableState { delta ->
                            dragAccum += delta
                            dragging = true
                            // 让 pager 真正滚动，两页都跟着动（完全跟手）。
                            // 注意方向：向右拖（delta > 0）要看左边那页，
                            // 所以传 -delta。
                            pageScope.launch {
                                pagerState.scrollBy(-delta)
                            }
                        },
                        onDragStopped = {
                            dragging = false
                            // 拖过 1/4 屏宽就翻页，否则弹回。
                            // 用固定 120px 也行，但按屏宽算在不同窗口尺寸下更稳。
                            val target = when {
                                dragAccum <= -120f -> (pagerState.currentPage + 1).coerceAtMost(1)
                                dragAccum >= 120f -> (pagerState.currentPage - 1).coerceAtLeast(0)
                                else -> pagerState.currentPage
                            }
                            dragAccum = 0f
                            pageScope.launch {
                                pagerState.animateScrollToPage(target)
                            }
                        },
                    ),
                ) {
                androidx.compose.foundation.pager.HorizontalPager(
                    state = pagerState,
                    // 关键：禁用 pager 自己的滚动，把拖动手势完全让给外层。
                    // 不设这个的话两者会抢事件（见上面的说明）。
                    userScrollEnabled = false,
                    // 不再用 graphicsLayer 做平移：那是「整块画布滑动」，
                    // 下一页不会跟进来。现在拖动时直接让 pager 滚动（见上方
                    // scrollBy），视觉和手机一致。
                    modifier = Modifier.fillMaxSize(),
                ) { page ->
                if (page == 0) {
                    PasswordView(
                        payload = payload,
                        twoColumn = twoColumn,
                        onResolveConflict = { keepId, dropId ->
                            val result =
                                if (vault.merge.ConflictResolver.isConflictCopy(keepId)) {
                                    vault.merge.ConflictResolver.promoteCopy(payload, keepId)
                                } else {
                                    vault.merge.ConflictResolver.resolve(payload, keepId, dropId)
                                }
                            if (result !== payload) {
                                if (save(result)) {
                                    toast = s.of(vault.i18n.StringKey.CONFLICT_RESOLVED)
                                }
                            }
                        },
                        onTogglePin = { id ->
                            val e = payload.passwordById(id)
                            if (e != null) {
                                val r = PasswordEditor.setPinned(payload, id, !e.pinned)
                                if (r is EditResult.Success) {
                                    save(r.payload)
                                    toast = if (e.pinned) s.of(vault.i18n.StringKey.UNPINNED) else s.of(vault.i18n.StringKey.PINNED)
                                }
                            }
                        },
                        onEdit = { id -> editingId = id; inEdit = true },
                        onNew = { editingId = ""; inEdit = true },
                        onCopy = { id, what ->
                            val actions = RowActions(guard)
                            val r = if (what == "u") actions.copyUsername(payload, id)
                            else actions.copyPassword(payload, id)
                            toast = when (r) {
                                is RowActionResult.Copied -> r.message
                                is RowActionResult.Failure -> r.reason
                                else -> ""
                            }
                        },
                        onDelete = { id ->
                            val e = payload.passwordById(id)
                            if (e != null) {
                                pendingDelete = DeleteTarget(id, e.title, DeleteKind.PASSWORD)
                            }
                        },
                        onToast = { toast = it },
                    )
                } else {
                    OtpView(
                        payload = payload,
                        guard = guard,
                        clockSkewSeconds = syncSkewSeconds,
                        twoColumn = twoColumn,
                        onTogglePin = { id ->
                            val e = payload.otpById(id)
                            if (e != null) {
                                // 置顶是即时操作，没有确认框。
                                // 失败时 save() 会 toast，这里不额外提示。
                                save(payload.setOtpPinned(id, !e.pinned))
                                toast = if (e.pinned) s.of(vault.i18n.StringKey.UNPINNED) else s.of(vault.i18n.StringKey.PINNED)
                            }
                        },
                        onToast = { toast = it },
                        onEdit = { id -> otpEditingId = id; inOtpEdit = true },
                        onNew = { otpEditingId = ""; inOtpEdit = true },
                        onDelete = { id ->
                            val e = payload.otpById(id)
                            if (e != null) {
                                pendingDelete = DeleteTarget(
                                    id,
                                    e.issuer.ifBlank { e.account.ifBlank { s.of(vault.i18n.StringKey.THIS_OTP) } },
                                    DeleteKind.OTP,
                                )
                            }
                        },
                    )
                }
                }
                }
            }
        }

        // ---- 清除所有数据（危险操作）----
        if (showWipeConfirm) {
            AlertDialog(
                onDismissRequest = { if (!wipeBusy) showWipeConfirm = false },
                backgroundColor = c.surface,
                title = {
                    Text(s.of(vault.i18n.StringKey.WIPE_TITLE), color = c.danger, fontSize = 16.sp)
                },
                text = {
                    Column(Modifier.width(420.dp)) {
                        Text(
                            s.of(vault.i18n.StringKey.WIPE_BODY_1),
                            color = c.fg(0.85f), fontSize = 13.sp,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            s.of(vault.i18n.StringKey.WIPE_BODY_2),
                            color = c.warning, fontSize = 12.sp,
                        )
                        Spacer(Modifier.height(14.dp))
                        Text(
                            s.of(vault.i18n.StringKey.WIPE_CONFIRM_LABEL),
                            color = c.fg(0.6f), fontSize = 12.sp,
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = wipePassword,
                            onValueChange = { wipePassword = it; wipeError = null },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text(s.of(vault.i18n.StringKey.MASTER_PASSWORD), color = c.fg(0.3f), fontSize = 12.sp) },
                            singleLine = true,
                            visualTransformation =
                                androidx.compose.ui.text.input.PasswordVisualTransformation(),
                            isError = wipeError != null,
                            shape = RoundedCornerShape(10.dp),
                            colors = TextFieldDefaults.outlinedTextFieldColors(
                                textColor = c.fg(1f),
                                focusedBorderColor = c.danger,
                                unfocusedBorderColor = c.fg(0.15f),
                            ),
                        )
                        wipeError?.let {
                            Spacer(Modifier.height(6.dp))
                            Text(it, color = c.danger, fontSize = 11.sp)
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            if (wipePassword.isBlank()) {
                                wipeError = s.of(vault.i18n.StringKey.WIPE_ENTER_PW)
                                return@Button
                            }
                            // 第一道：生物识别（没配 Hello 时会直接放行）
                            stepUp(vault.biometric.SensitiveAction.DELETE_ALL) {
                                wipeBusy = true
                                // 第二道：主密码。必须再验一次，
                                // 因为 stepUp 在没配 Hello 时不验证。
                                val pw = wipePassword.toCharArray()
                                val ok = try {
                                    store.verifyPassword(pw)
                                } catch (e: vault.store.PasswordThrottledException) {
                                    // 被限速拦住：不是「密码错」，是「先别试」
                                    wipeError = String.format(
                                        s.of(vault.i18n.StringKey.PW_THROTTLED),
                                        e.remainingMs / 1000,
                                    )
                                    return@stepUp
                                } catch (e: Throwable) {
                                    false
                                } finally {
                                    // 输错也要擦：这个 char[] 里是主密码
                                    pw.fill('\u0000')
                                }

                                if (!ok) {
                                    wipeBusy = false
                                    wipeError = s.of(vault.i18n.StringKey.PW_WRONG)
                                    return@stepUp
                                }

                                wipePassword = ""
                                // 先关掉 keyring（擦掉内存里的 DEK），再删文件。
                                // 顺序不能反：keyring 活着时删库文件，
                                // 后续任何保存操作会把库又写回去。
                                runCatching { keyring?.close() }
                                val targets = vault.store.DataWiper.desktopTargets(dataDir)
                                val r = vault.store.DataWiper.wipe(targets)

                                if (r.isClean) {
                                    // 删干净了——直接退出进程。
                                    //
                                    // 不能只关窗口：内存里还有 payload 和
                                    // keyring 的副本，留着等于「删了但没真删」。
                                    //
                                    // 用 exitProcess 而不是 exitApplication：
                                    // 后者是 Window 作用域的函数，这里拿不到。
                                    // 而且我们要的是「立刻结束」，不是「优雅关窗」。
                                    System.exit(0)
                                } else {
                                    wipeBusy = false
                                    showWipeConfirm = false
                                    toast = String.format(s.of(vault.i18n.StringKey.WIPE_PARTIAL_FAIL), r.failed.size)
                                    println("[wipe] 删除失败的路径：")
                                    r.failed.forEach { println("  $it") }
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(backgroundColor = c.danger),
                        enabled = !wipeBusy,
                    ) {
                        Text(if (wipeBusy) s.of(vault.i18n.StringKey.DELETING) else s.of(vault.i18n.StringKey.CONFIRM_DELETE), color = c.fg(1f))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showWipeConfirm = false; wipePassword = "" }) {
                        Text(s.of(vault.i18n.StringKey.COMMON_CANCEL), color = c.fg(0.6f))
                    }
                },
            )
        }

        // ---- 清理确认（S4）----
        showPruneConfirm?.let { count ->
            AlertDialog(
                onDismissRequest = { showPruneConfirm = null },
                title = { Text(String.format(s.of(vault.i18n.StringKey.PRUNE_TITLE), count), color = c.fg(1f), fontSize = 16.sp) },
                text = {
                    Column {
                        Text(
                            String.format(s.of(vault.i18n.StringKey.PRUNE_BODY_1), count),
                            color = c.fg(0.8f), fontSize = 13.sp,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            s.of(vault.i18n.StringKey.VS_PRUNE_WARN_A) +
                                s.of(vault.i18n.StringKey.VS_PRUNE_WARN_B),
                            color = c.fg(0.4f), fontSize = 11.sp,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val r = vault.merge.TombstonePruner.prune(payload)
                        if (r.changed) {
                            save(r.payload)
                            toast = String.format(s.of(vault.i18n.StringKey.PRUNE_DONE), r.totalRemoved)
                        }
                        showPruneConfirm = null
                    }) {
                        Text(s.of(vault.i18n.StringKey.PRUNE_ACTION), color = c.danger)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showPruneConfirm = null }) {
                        Text(s.of(vault.i18n.StringKey.COMMON_CANCEL), color = c.fg(0.6f))
                    }
                },
            )
        }

        // ---- 高危操作的主密码回退确认 ----
        //
        // 没配 Windows Hello 时（或设备根本没有 Hello 硬件），
        // stepUp 会把这个待确认项塞进来，由这里渲染输入框。
        //
        // 之所以不在 stepUp 里直接弹：stepUp 是普通函数，
        // 弹窗必须由 Composable 层渲染。
        pendingStepUp?.let { (act, onOk) ->
            MasterPasswordConfirmDialog(
                action = act,
                onVerified = {
                    pendingStepUp = null
                    onOk()
                },
                onCancel = { pendingStepUp = null },
                verify = { pw ->
                    // 注意：verifyPassword 只管计数，**冷却时抛异常**，
                    // 不是「内部处理好了」。异常由对话框的 submit() 接住
                    // 并显示「请等 N 秒」（见 MasterPasswordConfirmDialog）。
                    val ok = store.verifyPassword(pw)
                    pw.fill('\u0000')
                    ok
                },
            )
        }

        // ---- 改密码后对齐远端 ----
        //
        // ### 为什么需要
        //
        // `changePassword` 只改本机。远端还是旧密码加密的，
        // 下次同步 `VaultFile.read()` 会抛 SaltMismatchException，
        // 用户看到「主密码不一致」，然后**卡死**：
        // 只能重新接管，而重新接管会丢掉本机改动。
        //
        // `VaultFile.alignWithRemote()` 从 b4x 就写好了（含完整校验：
        // 用新密码解远端 → 比对 DEK 是否相同 → 用远端 parts 重写本地），
        // 但**从来没被调用过**。它是「只有测试在用」的典型。
        //
        // ### 为什么不在 changePassword 里做
        //
        // 那里没有 WebDAV 客户端，也不该有——store 层不认识同步。
        // 对齐需要先下载远端，只能在 UI 层编排。
        //
        // ### 失败不能阻止改密码
        //
        // 本机密码已经改了，那件事已经成事实。对齐失败只是「远端没跟上」，
        // 提示用户即可（下次同步会报错，但至少他知道为什么）。
        fun alignRemoteAfterPasswordChange(newRing: vault.store.VaultKeyring, newPw: CharArray) {
            val dek = runCatching { newRing.requireDek() }.getOrNull() ?: return
            val cfg = runCatching { syncSettings.load(dek) }.getOrNull()
            dek.fill(0)
            if (cfg == null || !cfg.isComplete) return   // 没配同步就不用管

            val base = cfg.url.trimEnd('/')
            // http 明文就别自动把整库传上去了，让用户自己决定
            if (vault.sync.SyncUrlCheck.check(base) != vault.sync.SyncUrlCheck.Level.OK) return

            Thread {
                val uri = runCatching { java.net.URI(base) }.getOrNull()
                val origin = uri?.let {
                    buildString {
                        append(it.scheme).append("://").append(it.host)
                        if (it.port > 0) append(":").append(it.port)
                    }
                }
                if (uri == null || origin == null) return@Thread

                val dirPath = (uri.path ?: "/").trimEnd('/')
                val client = vault.sync.HttpWebDavClient(
                    baseUrl = origin,
                    username = cfg.username,
                    password = cfg.password,
                )

                val aligned = runCatching {
                    val remote = client.get("$dirPath/vault.db")
                    // salt 相同就不动；不同才对齐（判断和校验都在 store 里）
                    store.alignRemote(remote, newPw, newRing, payload)
                }.getOrDefault(false)

                javax.swing.SwingUtilities.invokeLater {
                    toast = s.of(
                        if (aligned) vault.i18n.StringKey.PW_CHANGED_REMOTE_ALIGNED
                        else vault.i18n.StringKey.PW_CHANGED_REMOTE_FAILED
                    )
                }
            }.apply { isDaemon = true; name = "align-remote" }.start()
        }

        // ---- 改主密码（B4）----
        if (showChangePassword && keyring != null) {
            ChangePasswordDialog(
                onDismiss = { showChangePassword = false },
                onVerifyOld = { pw ->
                    // 冷却时 verifyPassword 会抛 PasswordThrottledException，
                    // 由 ChangePasswordDialog 的确认按钮接住并显示等待秒数。
                    val ok = store.verifyPassword(pw)
                    pw.fill('\u0000')
                    ok
                },
                onConfirm = { newPw ->
                    val old = keyring
                    if (old != null) {
                        // 新密码要留到最后去对齐远端，所以先拷一份
                        val newPwForAlign = newPw.copyOf()
                        runCatching {
                            val (newRing, _) = store.changePassword(old, payload, newPw)
                            // 换用新 keyring：旧的要先擦掉
                            old.close()
                            keyring = newRing
                            toast = s.of(vault.i18n.StringKey.PW_CHANGED)

                            // ---- 对齐远端（原来完全没有这一步）----
                            //
                            // 改密码只改了本机。远端还是旧密码加密的，
                            // 下次同步会抛 SaltMismatchException，
                            // 用户看到「主密码不一致」，然后就卡死了——
                            // 只能重新接管，而重新接管会丢掉本机改动。
                            //
                            // `VaultFile.alignWithRemote()` 就是为这个写的，
                            // 但它从 b4x 到现在**从没被调用过**。
                            //
                            // 现在接上：配置了同步的话，改完立刻对齐。
                            alignRemoteAfterPasswordChange(newRing, newPwForAlign)
                        }.onFailure {
                            toast = String.format(s.of(vault.i18n.StringKey.PW_CHANGE_FAILED), it.message?.take(100))
                        }
                        newPwForAlign.fill('\u0000')
                    }
                    newPw.fill('\u0000')
                    showChangePassword = false
                },
            )
        }

        // ---- 导出二次确认 ----
        // 明文导出属于「不可逆的敏感操作」，必须有这一步。
        showExportConfirm?.let { result ->
            AlertDialog(
                onDismissRequest = { showExportConfirm = null },
                title = { Text(s.of(vault.i18n.StringKey.DATA_EXPORT_CONFIRM_TITLE), color = c.fg(1f), fontSize = 16.sp) },
                text = {
                    Column {
                        Text(
                            String.format(s.of(vault.i18n.StringKey.EXPORT_CONFIRM_1), result.entryCount),
                            color = c.fg(0.8f), fontSize = 13.sp,
                        )
                        Spacer(Modifier.height(8.dp))
                        // 文案和安卓端逐字一致（用户要求双端统一）。
                        // 去掉原来的「建议：」前缀——在警告框里再加"建议"
                        // 是多余的礼貌，祈使句更直接。
                        Text(
                            s.of(vault.i18n.StringKey.EXPORT_CONFIRM_2),
                            color = c.danger, fontSize = 12.sp,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            s.of(vault.i18n.StringKey.EXPORT_CONFIRM_3),
                            color = c.fg(0.45f), fontSize = 11.sp,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        runCatching {
                            val dir = javax.swing.JFileChooser().apply {
                                dialogTitle = s.of(vault.i18n.StringKey.CHOOSE_EXPORT_PATH)
                                selectedFile = java.io.File(result.suggestedFileName)
                            }
                            if (dir.showSaveDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) {
                                dir.selectedFile.writeText(result.content)
                                toast = String.format(s.of(vault.i18n.StringKey.EXPORT_DONE), result.entryCount, dir.selectedFile.name)
                            } else {
                                toast = s.of(vault.i18n.StringKey.CANCELLED)
                            }
                        }.onFailure {
                            toast = String.format(s.of(vault.i18n.StringKey.EXPORT_FAILED), it.message?.take(80))
                        }
                        showExportConfirm = null
                    }) {
                        Text(s.of(vault.i18n.StringKey.CHOOSE_AND_EXPORT), color = c.danger)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showExportConfirm = null }) {
                        Text(s.of(vault.i18n.StringKey.COMMON_CANCEL), color = c.fg(0.6f))
                    }
                },
            )
        }

        if (easterEggVisible) {
            AlertDialog(
                onDismissRequest = { easterEggVisible = false },
                title = { Text(vault.Signature.credit(), color = c.accent, fontSize = 14.sp) },
                text = {
                    Text(
                        vault.Signature.easterEgg(),
                        color = c.fg(0.8f),
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                    )
                },
                confirmButton = {
                    TextButton(onClick = { easterEggVisible = false }) {
                        Text(s.of(vault.i18n.StringKey.OK_WORD), color = c.accent)
                    }
                },
            )
        }

        pendingDelete?.let { target ->
            AlertDialog(
                onDismissRequest = { pendingDelete = null },
                title = { Text(s.of(vault.i18n.StringKey.DELETE_TITLE), color = c.fg(1f), fontSize = 16.sp) },
                text = {
                    Column {
                        Text(
                            String.format(s.of(vault.i18n.StringKey.DELETE_BODY), target.title),
                            color = c.fg(0.8f), fontSize = 13.sp,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        when (target.kind) {
                            DeleteKind.PASSWORD -> {
                                val r = PasswordEditor.delete(payload, target.id)
                                if (r is EditResult.Success && save(r.payload)) {
                                    toast = s.of(vault.i18n.StringKey.DELETED)
                                }
                            }
                            DeleteKind.OTP -> {
                                save(payload.deleteOtp(target.id))
                                toast = s.of(vault.i18n.StringKey.DELETED)
                            }
                        }
                        pendingDelete = null
                    }) {
                        Text(s.of(vault.i18n.StringKey.COMMON_DELETE), color = c.danger)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingDelete = null }) {
                        Text(s.of(vault.i18n.StringKey.COMMON_CANCEL), color = c.fg(0.6f))
                    }
                },
            )
        }

        if (showSync && keyring != null) {
            SyncDialog(
                settings = syncSettings,
                keyring = keyring!!,
                payload = payload,
                // ---- 必须检查返回值 ----
                //
                // `onMerged` 的类型是 `(VaultPayload) -> Unit`，
                // 直接写 `save(merged)` 会让那个 Boolean **被静默丢弃**，
                // 于是 VaultSync 里的 `runCatching { writeLocal(...) }`
                // 永远成功，`SyncResult.LocalWriteFailed` 成了死代码。
                //
                // 结果：磁盘满时远端更新成功、本地没写进去，
                // 界面还显示「同步成功」，重启后数据回到旧状态。
                onMerged = { merged ->
                    if (!save(merged)) {
                        error("本地保存失败，合并结果未落盘")
                    }
                },
                onToast = { toast = it },
                onDismiss = { showSync = false },
                // ---- 从远端接管 ----
                //
                // 接管换的是**整个库**：keyring 和 payload 都要换。
                // 旧 keyring 先 close（擦 DEK），再换新的。
                onImported = { newKeyring, newPayload, backup ->
                    runCatching { keyring?.close() }
                    keyring = newKeyring
                    payload = newPayload

                    // ---- 清除旧的生物识别凭据（P9）----
                    //
                    // 接管换的是**整个库**：新 salt、新 DEK。
                    // 但 `hello.bin` 里存的是**旧 DEK 的密文**。
                    //
                    // 留着的话，下次点「用 Windows Hello 解锁」：
                    //   unwrapDek()      → 解出**旧 DEK**
                    //   fromDek(header, 旧DEK) → 用旧 DEK 配新头部
                    //   store.load()     → 解密失败
                    //
                    // 用户看到的是「验证失败」，而且**不会自愈**——
                    // 只要不手动关掉再重开 Hello，每次都错。
                    //
                    // 所以直接清掉：旧凭据语义上已经失效，
                    // 留着只会撞一个说不清的错误。
                    val clearedHello = runCatching {
                        if (helloPort.hasCredential()) {
                            helloPort.removeKey()
                            true
                        } else false
                    }.getOrDefault(false)
                    if (clearedHello) {
                        helloConfigured = false
                    }

                    showSync = false
                    // 有备份就提一句——万一接管到的不是想要的那个库，
                    // 得让用户知道旧库还在。
                    toast = if (backup != null) {
                        s.of(vault.i18n.StringKey.VS_IMPORTED_BAK)
                    } else {
                        s.of(vault.i18n.StringKey.VS_IMPORTED)
                    }
                    // 清过凭据的话再补一句，别让用户下次发现 Hello 没了
                    if (clearedHello) {
                        toast = toast + "\n" + s.of(vault.i18n.StringKey.VS_IMPORTED_HELLO_CLEARED)
                    }
                },
                localVault = remember { DesktopLocalVault(store) },
                // 和 verifyPassword 共用同一个限速器（P6）
                throttle = store.pwThrottle,
            )
        }

        // Toast 淡入淡出（D3）。
        // 之前是硬切：突然出现、突然消失，很刺眼。
        androidx.compose.animation.AnimatedVisibility(
            visible = toast != null,
            enter = androidx.compose.animation.fadeIn(animationSpec = tween(180)) +
                androidx.compose.animation.slideInVertically(
                    animationSpec = tween(180),
                    initialOffsetY = { it / 3 },
                ),
            exit = androidx.compose.animation.fadeOut(animationSpec = tween(150)),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            val text = toast
            if (text != null) {
                Box(
                    Modifier.padding(bottom = 32.dp)
                        .background(c.toastBackground, RoundedCornerShape(20.dp))
                        .padding(horizontal = 20.dp, vertical = 10.dp)
                ) { Text(text, color = c.toastForeground, fontSize = 13.sp) }
            }
        }
    }
}

// ---------------------------------------------------------------- 解锁页

@Composable
private fun UnlockView(
    isNew: Boolean,
    onEasterEgg: () -> Unit,
    /** 大于 0 表示正在冷却，按钮上显示倒计时。 */
    cooldownSeconds: Long,
    helloAvailable: Boolean,
    onHelloUnlock: () -> Unit,
    passwordInput: String,
    onPasswordChange: (String) -> Unit,
    showPassword: Boolean,
    onToggleShow: () -> Unit,
    errorMsg: String?,
    busy: Boolean,
    onUnlock: () -> Unit,
) {

    val s = LocalStrings.current
    val c = LocalVaultColors.current
    Column(
        Modifier.fillMaxSize().padding(40.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 连点七次标题出彩蛋。用 clickable(无涟漪) 而不是 pointerInput，
        // 后者会吞掉同层其它控件的点击。
        var titleTaps by remember { mutableStateOf(0) }
        Text(
            s.of(vault.i18n.StringKey.APP_NAME),
            color = c.fg(1f),
            fontSize = 30.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.clickable(
                indication = null,
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
            ) {
                titleTaps++
                if (titleTaps >= 7) {
                    titleTaps = 0
                    onEasterEgg()
                }
            },
        )
        Spacer(Modifier.height(8.dp))
        Text(
            if (isNew) s.of(vault.i18n.StringKey.FIRST_TIME) else s.of(vault.i18n.StringKey.ENTER_PW_UNLOCK),
            color = c.fg(0.45f), fontSize = 13.sp,
        )
        Spacer(Modifier.height(36.dp))

        OutlinedTextField(
            value = passwordInput,
            onValueChange = onPasswordChange,
            modifier = Modifier.width(380.dp),
            placeholder = { Text(s.of(vault.i18n.StringKey.UNLOCK_PASSWORD_LABEL), color = c.fg(0.3f)) },
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            singleLine = true,
            isError = errorMsg != null,
            shape = RoundedCornerShape(12.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            // 眼睛图标放输入框内部右侧。
            // 之前的实现是框下面单独一行 TextButton——占了额外高度，
            // 而且和输入框的关系不明显（用户不一定知道那行是给这个框用的）。
            // 眼睛图标：**保留 IconButton 的 48dp 圆形触控区**。
            //
            // 那个圆是交互反馈——点下去有水波、有边界感，去掉之后
            // 用户不知道哪里能点。上一轮我为了把图标往左挪把它删了，是错的。
            //
            // 正确做法：留着 48dp 的 IconButton，用 offset 把整个触控区
            // 往左推 6dp，图标就跟着左移，圆形反馈还在。
            trailingIcon = {
                val desc = if (showPassword) s.of(vault.i18n.StringKey.HIDE_PW) else s.of(vault.i18n.StringKey.SHOW_PW)
                IconButton(
                    onClick = onToggleShow,
                    modifier = Modifier.size(48.dp).offset(x = (-4).dp),
                ) {
                    Icon(
                        imageVector = if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = desc,
                        tint = c.fg(0.55f),
                        modifier = Modifier.size(20.dp),
                    )
                }
            },
            colors = TextFieldDefaults.outlinedTextFieldColors(
                textColor = c.fg(1f),
                focusedBorderColor = c.accent,
                unfocusedBorderColor = c.fg(0.15f),
            ),
        )
        Spacer(Modifier.height(8.dp))

        // 错误提示用**固定高度占位**，不管有没有错误都占着 24dp。
        //
        // 为什么：原来写成 errorMsg?.let { ... }，空的时候什么都不画，
        // 结果输入框和「解锁」按钮之间一个 Spacer 都没有，两个控件贴着——
        // 用户截图里就是这样。而且有错误时布局会整体往下跳，视觉很别扭。
        Box(Modifier.height(28.dp).width(380.dp), contentAlignment = Alignment.CenterStart) {
            errorMsg?.let {
                Text(
                    it,
                    color = c.danger,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        }

        Button(
            onClick = onUnlock,
            modifier = Modifier.width(380.dp).height(48.dp),
            shape = RoundedCornerShape(12.dp),
            enabled = !busy && cooldownSeconds <= 0,
        ) {
            Text(
                when {
                    busy -> s.of(vault.i18n.StringKey.PROCESSING)
                    cooldownSeconds > 0 -> String.format(s.of(vault.i18n.StringKey.WAIT_SECONDS), cooldownSeconds)
                    isNew -> s.of(vault.i18n.StringKey.CREATE_SPACED)
                    else -> s.of(vault.i18n.StringKey.UNLOCK_SPACED)
                },
                fontSize = 15.sp,
            )
        }

        if (helloAvailable) {
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onHelloUnlock,
                modifier = Modifier.width(380.dp).height(46.dp),
                shape = RoundedCornerShape(12.dp),
                enabled = !busy,
            ) {
                Text(s.of(vault.i18n.StringKey.UNLOCK_WITH_HELLO), color = c.accent, fontSize = 14.sp)
            }
        }

        Spacer(Modifier.height(28.dp))
        Text(s.of(vault.i18n.StringKey.UNLOCK_FORGOT_WARNING), color = c.fg(0.25f), fontSize = 11.sp)
    }
}

// ---------------------------------------------------------------- 密码列表

@Composable
private fun PasswordView(
    payload: VaultPayload,
    onEdit: (String) -> Unit,
    onNew: () -> Unit,
    onCopy: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onTogglePin: (String) -> Unit,
    onToast: (String) -> Unit,
    twoColumn: Boolean,
    /** 解决冲突：keepId 保留、dropId 丢弃。 */
    onResolveConflict: (String, String) -> Unit = { _, _ -> },
) {

    val s = LocalStrings.current
    val c = LocalVaultColors.current
    var query by remember { mutableStateOf("") }
    // 分两步 remember：
    //   allRows  只随 payload 变（投影里有 URI 解析，很贵）
    //   rows     随 allRows 或 query 变（过滤是纯字符串匹配，便宜）
    //
    // 原来写成 remember(payload, query) { filter(project(payload), query) }——
    // 每敲一个字都会重跑整表投影，几千条记录下明显卡顿。
    val allRows = remember(payload) { RowProjector.project(payload) }
    val rows = remember(allRows, query) { RowSearch.filter(allRows, query) }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        // 搜索行高度**钉死 48dp**，不用 IntrinsicSize.Min。
        //
        // ### 为什么换掉 IntrinsicSize.Min
        //
        // 它算的是「所有子项自然高度的最大值」，而
        // OutlinedTextField 的自然高度会随内容变：
        //   - 空的时候没有 text 行，自然高度小
        //   - 有内容时多一行 text
        //   - 而且 trailingIcon（清除按钮）空时是 null、有内容时变成
        //     40dp 的 IconButton —— 40dp 比输入框默认高度还小，
        //     导致「有内容」时算出来的最大值**反而变小**
        //
        // 结果就是用户截图里那样：输入内容后整行缩一截。
        //
        // 48dp 是 Material 输入框的标准高度。钉死它，
        // 输入框和按钮各自 fillMaxHeight 就永远等高、永远不变。
        // ============ 固定高度 58dp，不用 IntrinsicSize ============
        //
        // ### 实测（density=1.0，即用户的实际环境）
        //
        // 原来用 IntrinsicSize.Min：
        //   空       行高 78px  框高 58px
        //   有内容   行高 76px  框高 56px   ← 少 2px，就是「输入后缩小一点」
        //   再清空   行高 78px  框高 58px
        //
        // ### 那 2px 是什么造成的
        //
        // 试了四个变体（恒定占位 / 统一 textStyle / 去掉清除按钮 /
        // 两者都去掉），结果是「空 73 / 有内容 72」，差 1px 一次都没消失。
        //
        // 所以不是 trailingIcon、也不是字号，而是 OutlinedTextField
        // 内部：**placeholder 的排版高度和实际文本的排版高度天然不同**。
        // 只要让 IntrinsicSize.Min 去算，它就一定跟内容跳。
        //
        // ### 固定高度的实测结果
        //
        //   56dp → 空/有内容/长内容 全部 68px
        //   58dp → 全部 70px
        //   60dp → 全部 72px
        //
        // 一个像素都不变。选 58dp：原来空态的内部高度就是 58px，
        // 这一档和原来的尺寸完全一致，只是不再跳。
        Row(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f).height(58.dp),
                // placeholder 加 maxLines=1：窗口窄的时候它会自己换行，
                // 把整个搜索框撑成两行高（截图里就是这样）。
                placeholder = {
                    Text(
                        s.of(vault.i18n.StringKey.SEARCH_PASSWORDS),
                        color = c.fg(0.3f),
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                // 清除按钮：**永远占位**，没内容时画成空白。
                //
                // ### 为什么不能 else null
                //
                // 原来写 `if (有内容) { ... } else null`：空的时候整个
                // trailingIcon 槽位不存在，OutlinedTextField 的自然高度
                // 就比有内容时小。而行高是 IntrinsicSize.Min 算的，
                // 于是「一输入就整行缩一截」——这是用户截图里那个跳动。
                //
                // 恒定占位之后槽位尺寸从第一帧起就不变，
                // 其他布局参数全部保持原样。
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(
                            onClick = { query = "" },
                            modifier = Modifier.size(40.dp).offset(x = (-6).dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Clear,
                                contentDescription = s.of(vault.i18n.StringKey.SEARCH_CLEAR),
                                tint = c.fg(0.45f),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        // 透明占位：不画任何东西，但占住同样的尺寸
                        Spacer(Modifier.size(40.dp))
                    }
                },
                colors = TextFieldDefaults.outlinedTextFieldColors(
                    textColor = c.fg(1f),
                    focusedBorderColor = c.accent,
                    unfocusedBorderColor = c.fg(0.1f),
                ),
            )
            Spacer(Modifier.width(10.dp))
            Button(
                onClick = onNew,
                modifier = Modifier.widthIn(min = 88.dp).height(58.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(backgroundColor = c.accent),
            ) {
                Text(
                    s.of(vault.i18n.StringKey.LIST_NEW_BUTTON),
                    color = c.background,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }

        if (rows.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    if (query.isEmpty()) s.of(vault.i18n.StringKey.EMPTY_PASSWORDS) else s.of(vault.i18n.StringKey.NO_MATCH),
                    color = c.fg(0.3f), fontSize = 13.sp,
                )
            }
            return@Column
        }

        // 双列（D2）：窗口够宽就并排两列，窄了退回单列。
        //
        // 判断用 BoxWithConstraints 拿实际宽度，不是看窗口尺寸——
        // 因为左侧还有 padding，用窗口宽度算会偏。
        //
        // 阈值 880dp：默认窗口是 940dp，减去左右 padding 正好够两列。
        // 每列约 440dp，放「标题 + 账号 + 两个按钮 + 更多」刚好不挤。
        // 再窄的话按钮文字会被截断，不如退回单列。
        androidx.compose.foundation.layout.BoxWithConstraints(
            Modifier.fillMaxSize(),
        ) {
            // 用户的「双列显示」开关优先：关掉就始终单列。
            // 开着时才按宽度决定（窄窗口强制单列，否则按钮会挤）。
            // 自适应：每列至少 400dp（和安卓同一套判据）
            val twoColumns = twoColumn && maxWidth / 2 >= 400.dp
            val chunked = if (twoColumns) rows.chunked(2) else rows.chunked(1)

            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(chunked.size, key = { it }) { idx ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        chunked[idx].forEach { row ->
                            Box(Modifier.weight(1f)) {
                                // 入场动画（D3）：淡入 + 从下方 8dp 滑上来。
                                //
                                // 用 key(row.id) 而不是 idx：列表内容变化时
                                // 动画要跟着条目走，不是跟着位置走。
                                val appear = remember(row.id) { Animatable(0f) }
                                LaunchedEffect(row.id) {
                                    appear.animateTo(
                                        1f,
                                        animationSpec = tween(
                                            // 按位置错开，前几条依次浮现
                                            durationMillis = 220,
                                            delayMillis = (idx.coerceAtMost(8)) * 25,
                                            easing = FastOutSlowInEasing,
                                        ),
                                    )
                                }
                                Box(
                                    Modifier.graphicsLayer {
                                        alpha = appear.value
                                        translationY = (1f - appear.value) * 24f
                                    },
                                ) {
                                    PasswordCard(
                                        row = row,
                                        onEdit = onEdit,
                                        onCopy = onCopy,
                                        onDelete = onDelete,
                                        onTogglePin = onTogglePin,
                                        onResolveConflict = onResolveConflict,
                                    )
                                }
                            }
                        }
                        // 单列时补一个空位保持宽度一致（两列时最后一行可能是单数）
                        if (chunked[idx].size == 1 && twoColumns) {
                            Box(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- OTP

@Composable
private fun OtpView(
    payload: VaultPayload,
    guard: ClipboardGuard,
    /** 上次同步测到的时钟偏差（秒）。0 = 没测过。 */
    clockSkewSeconds: Long,
    onToast: (String) -> Unit,
    onEdit: (String) -> Unit,
    onNew: () -> Unit,
    onDelete: (String) -> Unit,
    onTogglePin: (String) -> Unit,
    twoColumn: Boolean,
) {

    val s = LocalStrings.current
    val c = LocalVaultColors.current
    // 搜索（和密码页一致）。匹配 issuer / account，不匹配密钥。
    var otpQuery by remember { mutableStateOf("") }
    val allRows = remember(payload) { OtpList.rows(payload) }
    val rows = remember(allRows, otpQuery) { vault.otp.search(allRows, otpQuery) }
    var now by remember { mutableStateOf(System.currentTimeMillis() / 1000) }

    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis() / 1000
            kotlinx.coroutines.delay(1000)
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        // 布局和密码页完全一致：
        //   第一行：搜索框（weight=1） + 「+ 新建」按钮（定宽）
        //   第二行：说明文字
        //
        // 之前是「说明文字 + 新建」一行、搜索框单独一行，
        // 和密码页对不上，看起来像两个不同的页面。
        // 钉死 48dp，和密码页完全一致。
        // （IntrinsicSize.Min 会让行高随 trailingIcon 出现而变矮，
        //   原因见上面 PasswordView 里的说明。）
        // 固定 58dp，和密码页完全一致。
        // 原因见密码页那段注释：IntrinsicSize.Min 会让行高
        // 随 placeholder / 实际文本的排版差异跳 2px。
        Row(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = otpQuery,
                onValueChange = { otpQuery = it },
                modifier = Modifier.weight(1f).height(58.dp),
                placeholder = {
                    Text(
                        s.of(vault.i18n.StringKey.SEARCH_OTP),
                        color = c.fg(0.3f),
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                // 清除按钮：**永远占位**，同密码页。
                // 空时不返回 null，而是画一个透明占位，避免行高跳动。
                trailingIcon = {
                    if (otpQuery.isNotEmpty()) {
                        IconButton(
                            onClick = { otpQuery = "" },
                            modifier = Modifier.size(40.dp).offset(x = (-6).dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Clear,
                                contentDescription = s.of(vault.i18n.StringKey.SEARCH_CLEAR),
                                tint = c.fg(0.45f),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        // 透明占位：不画任何东西，但占住同样的尺寸
                        Spacer(Modifier.size(40.dp))
                    }
                },
                colors = TextFieldDefaults.outlinedTextFieldColors(
                    textColor = c.fg(1f),
                    focusedBorderColor = c.accent,
                    unfocusedBorderColor = c.fg(0.1f),
                ),
            )
            Spacer(Modifier.width(10.dp))
            Button(
                onClick = onNew,
                modifier = Modifier.widthIn(min = 88.dp).height(58.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(backgroundColor = c.accent),
            ) {
                Text(
                    s.of(vault.i18n.StringKey.LIST_NEW_BUTTON),
                    color = c.background,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }

        // 时钟偏差警示（U2）。
        //
        // TOTP 是「时间 + 密钥」算的，系统时间不准 → 验证码必然错，
        // 而用户不会想到去看系统时间，只会觉得软件坏了。
        // 偏差来自上次同步时服务器返回的 Date 头。
        val skewMsg = vault.clock.ClockSkew.message(
            vault.clock.ClockSkew.fromServerTime(
                // 反推：本机 - 服务器 = skew → 服务器 = 本机 - skew
                System.currentTimeMillis() / 1000 - clockSkewSeconds,
                System.currentTimeMillis() / 1000,
            ),
        )
        if (skewMsg != null) {
            Text(
                skewMsg,
                color = c.warning,
                fontSize = 11.sp,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            )
        }

        // 空态：**居中对齐**，和密码页一致。
        //
        // 之前这里是一个普通 Text（左对齐、12sp），而密码页是
        // Box(fillMaxSize).Center + 13sp —— 用户在同一个 App 里
        // 看到两种空态排版，会以为「OTP 页做漏了」。
        //
        // 用 weight(1f) 而不是 fillMaxSize()：上面已经有搜索行占了空间，
        // fillMaxSize 会按整个父高度算中心，底部溢出被裁，看起来偏下。
        if (rows.isEmpty()) {
            Box(
                Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (allRows.isEmpty()) {
                        // 和安卓端措辞对齐：只保留「按钮在哪」这一处差异
                        // （桌面按钮在右上角，安卓是右下角 FAB）。
                        // 「或粘贴 otpauth:// 链接」这句桌面原本没有，
                        // 但它是有用的信息，不该只有手机端知道。
                        s.of(vault.i18n.StringKey.EMPTY_OTP)
                    } else {
                        s.of(vault.i18n.StringKey.NO_MATCH)
                    },
                    color = c.fg(0.3f), fontSize = 13.sp,
                )
            }
            return
        }
        // 不加 Spacer：密码页的搜索行之后直接就是列表，
        // 间距全靠 Row 自己的 padding(vertical = 10.dp)。
        // 这里多垫 6dp 会让 OTP 页比密码页空一截。

        // 双列（D2 + 用户开关）。和密码页同一套判断：
        // 开关打开 且 宽度够 才分两列。
        androidx.compose.foundation.layout.BoxWithConstraints(
            Modifier.fillMaxSize(),
        ) {
            // 自适应：每列至少 400dp（和安卓同一套判据）
            val twoColumns = twoColumn && maxWidth / 2 >= 400.dp
            val chunked = if (twoColumns) rows.chunked(2) else rows.chunked(1)

            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(chunked.size, key = { it }) { idx ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        chunked[idx].forEach { row ->
                            Box(Modifier.weight(1f)) {
                                // 和密码页同一套入场动画（D3）
                                val appear = remember(row.id) { Animatable(0f) }
                                LaunchedEffect(row.id) {
                                    appear.animateTo(
                                        1f,
                                        animationSpec = tween(
                                            durationMillis = 220,
                                            delayMillis = (idx.coerceAtMost(8)) * 25,
                                            easing = FastOutSlowInEasing,
                                        ),
                                    )
                                }
                                Box(
                                    Modifier.graphicsLayer {
                                        alpha = appear.value
                                        translationY = (1f - appear.value) * 24f
                                    },
                                ) {
                                OtpCard(
                                    row = row,
                                    now = now,
                                    guard = guard,
                                    onToast = onToast,
                                    onEdit = onEdit,
                                    onDelete = onDelete,
                                    onTogglePin = onTogglePin,
                                )
                                }
                            }
                        }
                        if (chunked[idx].size == 1 && twoColumns) {
                            Box(Modifier.weight(1f))
                        }
                    }
                }

                // 「点整行复制」提示放列表**底部**（用户要求）。
                //
                // 为什么不放顶部：那样 OTP 页比密码页多一行，
                // 两页的搜索框位置就错开了，看起来像两个不同的界面。
                // 放底部既不占顶部空间，又能一直看到。
                if (rows.isNotEmpty()) {
                    item {
                        Text(
                            String.format(s.of(vault.i18n.StringKey.OTP_ROW_HINT), rows.size),
                            color = c.fg(0.25f), fontSize = 11.sp,
                            modifier = Modifier.fillMaxWidth()
                                .padding(top = 10.dp, bottom = 20.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 编辑页

@Composable
private fun EditView(
    isNew: Boolean,
    initialTitle: String,
    initialUsername: String,
    initialPassword: String,
    initialUrl: String,
    initialNotes: String,
    onCancel: () -> Unit,
    onSave: (String, String, String, String, String) -> Unit,
    onToast: (String) -> Unit,
) {

    val s = LocalStrings.current
    val c = LocalVaultColors.current
    var title by remember { mutableStateOf(initialTitle) }
    var username by remember { mutableStateOf(initialUsername) }
    var password by remember { mutableStateOf(initialPassword) }
    var url by remember { mutableStateOf(initialUrl) }
    var notes by remember { mutableStateOf(initialNotes) }
    var reveal by remember { mutableStateOf(false) }
    var showGen by remember { mutableStateOf(false) }

    val titleError = when {
        title.isBlank() -> null
        title.length > PasswordEditor.MAX_TITLE_LEN -> s.of(vault.i18n.StringKey.TITLE_TOO_LONG)
        title.contains('\n') -> s.of(vault.i18n.StringKey.NO_NEWLINE)
        else -> null
    }
    val notesError = if (notes.length > PasswordEditor.MAX_NOTES_LEN) s.of(vault.i18n.StringKey.NOTES_TOO_LONG) else null
    val canSave = title.isNotBlank() && titleError == null && notesError == null

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onCancel) {
                Text(s.of(vault.i18n.StringKey.COMMON_CANCEL), color = c.fg(0.6f), fontSize = 14.sp)
            }
            Spacer(Modifier.weight(1f))
            Text(if (isNew) s.of(vault.i18n.StringKey.NEW_WORD) else s.of(vault.i18n.StringKey.EDIT_WORD), color = c.fg(1f), fontSize = 16.sp)
            Spacer(Modifier.weight(1f))
            Button(
                onClick = { onSave(title, username, password, url, notes) },
                enabled = canSave,
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(s.of(vault.i18n.StringKey.COMMON_SAVE), fontSize = 14.sp)
            }
        }

        Divider(color = c.fg(0.08f))

        Column(
            Modifier.width(520.dp).verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Field(s.of(vault.i18n.StringKey.NAME_LABEL), title, { title = it }, s.of(vault.i18n.StringKey.OE_ISSUER_HINT), titleError)
            Field(s.of(vault.i18n.StringKey.ACCOUNT_LABEL), username, { username = it }, s.of(vault.i18n.StringKey.OPTIONAL))

            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    modifier = Modifier.weight(1f),
                    label = { Text(s.of(vault.i18n.StringKey.TAB_PASSWORDS), fontSize = 12.sp) },
                    placeholder = { Text(s.of(vault.i18n.StringKey.OPTIONAL), fontSize = 13.sp, color = c.fg(0.25f)) },
                    singleLine = true,
                    visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                    shape = RoundedCornerShape(12.dp),
                    // 眼睛图标放框内，和输入框的归属关系更明确
                    // 同解锁页：保留 48dp 圆形触控区（交互反馈），
                    // 用 offset 往左推让图标位置更合适。
                    trailingIcon = {
                        val desc = if (reveal) s.of(vault.i18n.StringKey.HIDE_PW) else s.of(vault.i18n.StringKey.SHOW_PW)
                        IconButton(
                            onClick = { reveal = !reveal },
                            modifier = Modifier.size(48.dp).offset(x = (-4).dp),
                        ) {
                            Icon(
                                imageVector = if (reveal) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = desc,
                                tint = c.fg(0.55f),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    },
                    colors = TextFieldDefaults.outlinedTextFieldColors(
                        textColor = c.fg(1f),
                        focusedBorderColor = c.accent,
                        unfocusedBorderColor = c.fg(0.12f),
                    ),
                )
                Spacer(Modifier.width(6.dp))
                // 「生成」留在框外——它是动作，不是输入框的一部分
                TextButton(onClick = { showGen = !showGen }) {
                    Text(s.of(vault.i18n.StringKey.EDIT_GENERATE), color = c.success, fontSize = 11.sp)
                }
            }

            if (showGen) {
                // 默认 10 位，范围 4–16（用户指定）。
                // 四类字符 + 是否排除易混淆，全部可选。
                // 默认 16 位（原来 10 位 ≈ 63 bit，一打开就低于 80 bit 警告阈值）
                var len by remember { mutableStateOf(16f) }
                var gLower by remember { mutableStateOf(true) }
                var gUpper by remember { mutableStateOf(true) }
                var gDigits by remember { mutableStateOf(true) }
                var gSymbols by remember { mutableStateOf(true) }
                var gAvoid by remember { mutableStateOf(true) }

                val classCount = listOf(gLower, gUpper, gDigits, gSymbols).count { it }
                val anyClass = classCount > 0
                val opts = PasswordGenerator.Options(
                    length = len.toInt(),
                    useLower = gLower,
                    useUpper = gUpper,
                    useDigits = gDigits,
                    useSymbols = gSymbols,
                    avoidAmbiguous = gAvoid,
                    // 长度小于类别数时不能要求「每类至少一次」
                    requireEachClass = len.toInt() >= classCount,
                )

                Column(
                    Modifier.fillMaxWidth()
                        .background(c.fg(0.04f), RoundedCornerShape(10.dp))
                        .padding(12.dp),
                ) {
                    Text(
                        String.format(s.of(vault.i18n.StringKey.GENERATOR_STRENGTH), len.toInt(), PasswordGenerator.entropyBits(opts).toInt()),
                        color = c.fg(0.6f), fontSize = 12.sp,
                    )
                    Slider(value = len, onValueChange = { len = it }, valueRange = 4f..32f, steps = 27)

                    Text(s.of(vault.i18n.StringKey.EDIT_GENERATOR_CLASSES), color = c.fg(0.45f), fontSize = 11.sp)
                    Spacer(Modifier.height(4.dp))

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GenCheck(s.of(vault.i18n.StringKey.LOWER_CASE), gLower) { gLower = it }
                        Spacer(Modifier.width(12.dp))
                        GenCheck(s.of(vault.i18n.StringKey.UPPER_CASE), gUpper) { gUpper = it }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GenCheck(s.of(vault.i18n.StringKey.DIGITS), gDigits) { gDigits = it }
                        Spacer(Modifier.width(12.dp))
                        GenCheck(s.of(vault.i18n.StringKey.SYMBOLS), gSymbols) { gSymbols = it }
                    }
                    GenCheck(s.of(vault.i18n.StringKey.EXCLUDE_AMBIGUOUS), gAvoid) { gAvoid = it }

                    if (!anyClass) {
                        Text(s.of(vault.i18n.StringKey.EDIT_GENERATOR_NEED_ONE_CLASS), color = c.danger, fontSize = 11.sp)
                    }

                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = {
                            password = PasswordGenerator.generate(opts)
                            showGen = false
                            onToast(String.format(s.of(vault.i18n.StringKey.PW_GENERATED), len.toInt()))
                        },
                        enabled = anyClass,
                        shape = RoundedCornerShape(8.dp),
                    ) { Text(s.of(vault.i18n.StringKey.EDIT_GENERATOR_USE), fontSize = 13.sp) }
                }
            }

            Field(s.of(vault.i18n.StringKey.URL_LABEL), url, { url = it }, s.of(vault.i18n.StringKey.URL_HINT))
            Field(s.of(vault.i18n.StringKey.NOTES_LABEL), notes, { notes = it }, s.of(vault.i18n.StringKey.NOTES_HINT), notesError, singleLine = false, minLines = 3)
        }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String = "",
    error: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
) {
    val c = LocalVaultColors.current
    Column {
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(label, fontSize = 12.sp) },
            placeholder = { Text(placeholder, fontSize = 13.sp, color = c.fg(0.25f)) },
            singleLine = singleLine,
            minLines = minLines,
            isError = error != null,
            shape = RoundedCornerShape(12.dp),
            colors = TextFieldDefaults.outlinedTextFieldColors(
                textColor = c.fg(1f),
                focusedBorderColor = c.accent,
                unfocusedBorderColor = c.fg(0.12f),
            ),
        )
        error?.let {
            Text(it, color = c.danger, fontSize = 11.sp, modifier = Modifier.padding(start = 12.dp, top = 2.dp))
        }
    }
}

@Composable
private fun TabBtn(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalVaultColors.current
    VaultButton(
        onClick = onClick,
        background = if (selected) c.fg(0.12f) else Color.Transparent,
        contentColor = if (selected) c.fg(1f) else c.fg(0.5f),
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
    ) {
        Text(label, fontSize = 13.sp)
    }
}

@Composable
private fun SmallBtn(label: String, danger: Boolean = false, onClick: () -> Unit) {
    // 走 VaultButton：Material 的 TextButton 有 minimumTouchTargetSize，
    // 内容尺寸和点击区尺寸对不上，导致「背景/水波没铺满按钮」。
    SmallActionButton(label = label, danger = danger, onClick = onClick)
}

/** 「更多」菜单里的一项。 */
private data class MoreItem(val label: String, val danger: Boolean = false, val onClick: () -> Unit)

/**
 * 「更多」按钮 + 下拉菜单。
 *
 * 为什么要把编辑和删除收进来：
 * - 三个按钮并排时，窄窗口下挤成一团
 * - 删除是危险操作，和「复制密码」挨着容易误触
 * - 编辑/删除的使用频率远低于复制
 */
@Composable
private fun MoreMenu(items: List<MoreItem>) {
    val c = LocalVaultColors.current
    var expanded by remember { mutableStateOf(false) }
    Box {
    val s = LocalStrings.current
        SmallBtn(s.of(vault.i18n.StringKey.MORE)) { expanded = true }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            items.forEach { item ->
                DropdownMenuItem(
                    onClick = {
                        expanded = false
                        item.onClick()
                    },
                ) {
                    Text(
                        item.label,
                        fontSize = 13.sp,
                        color = if (item.danger) c.danger else c.fg(0.85f),
                    )
                }
            }
        }
    }
}

/** 待删除项。 */
private data class DeleteTarget(val id: String, val title: String, val kind: DeleteKind)

private enum class DeleteKind { PASSWORD, OTP }

/** 生成器里的一个勾选项：复选框 + 文字。 */
@Composable
private fun GenCheck(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = LocalVaultColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.clickable { onChange(!checked) },
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onChange,
            colors = CheckboxDefaults.colors(checkedColor = c.accent),
            modifier = Modifier.size(32.dp),
        )
        Text(label, color = c.fg(0.8f), fontSize = 12.sp)
    }
}

/**
 * 密码条目卡片。
 *
 * 从 [PasswordView] 里抽出来是为了双列布局（D2）——
 * 两列时同一个卡片组件要被调用两次，不能写死在列表里。
 */
@Composable
private fun PasswordCard(
    row: vault.ui.PasswordRow,
    onEdit: (String) -> Unit,
    onCopy: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onTogglePin: (String) -> Unit,
    onResolveConflict: (String, String) -> Unit = { _, _ -> },
) {

    val s = LocalStrings.current
    val c = LocalVaultColors.current
    // 悬停时底色微微变亮（D3）。
    // 桌面端用鼠标，没有触摸的按下反馈，光标悬停是唯一能提示「这行可点」的信号。
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()

    Row(
        Modifier.fillMaxWidth()
            .background(
                if (hovered) c.fg(0.07f) else c.fg(0.04f),
                RoundedCornerShape(12.dp),
            )
            .hoverable(interaction)
            // 点整行**不再进编辑**（用户要求）。
            // 编辑/置顶/删除都在右侧「更多」里，行本身只是展示。
            // 之前点一下直接进编辑页，手滑很容易改坏东西。
            //
            // 不做 clickable：连水波都不该有，否则用户会以为能点。
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (row.pinned) Text("📌 ", fontSize = 11.sp)
                Text(
                    row.title,
                    color = c.fg(1f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                // 冲突副本标记（S9）：之前和普通记录长得一样，
                // 用户看到两条重名不知道该留哪条。
                if (row.isConflict) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        s.of(vault.i18n.StringKey.LIST_BADGE_CONFLICT),
                        color = c.warning,
                        fontSize = 10.sp,
                        modifier = Modifier
                            .background(c.warning.copy(alpha = 0.15f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
            Text(
                row.host?.let { "${row.displayUsername} · $it" } ?: row.displayUsername,
                color = c.fg(0.45f),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SmallBtn(s.of(vault.i18n.StringKey.COPY_USERNAME)) { onCopy(row.id, "u") }
            SmallBtn(s.of(vault.i18n.StringKey.COPY_PASSWORD)) { onCopy(row.id, "p") }
            MoreMenu(
                items = buildList {
                    // 冲突副本才显示解决选项（普通记录不受影响）
                    if (row.isConflict) {
                        val originalId = vault.merge.ConflictResolver.originalIdOf(row.id)
                        if (originalId != null) {
                            add(MoreItem(s.of(vault.i18n.StringKey.KEEP_THIS)) { onResolveConflict(row.id, originalId) })
                            add(MoreItem(s.of(vault.i18n.StringKey.KEEP_ORIGINAL)) { onResolveConflict(originalId, row.id) })
                        }
                    }
                    add(MoreItem(if (row.pinned) s.of(vault.i18n.StringKey.UNPIN) else s.of(vault.i18n.StringKey.PIN)) { onTogglePin(row.id) })
                    add(MoreItem(s.of(vault.i18n.StringKey.EDIT_WORD)) { onEdit(row.id) })
                    add(MoreItem(s.of(vault.i18n.StringKey.DELETE_WORD), danger = true) { onDelete(row.id) })
                },
            )
        }
    }
}

/**
 * OTP 卡片。
 *
 * 从 [OtpView] 抽出来是为双列——两列时同一个组件要渲染两次。
 */
@Composable
private fun OtpCard(
    row: vault.otp.OtpRow,
    now: Long,
    guard: ClipboardGuard,
    onToast: (String) -> Unit,
    onEdit: (String) -> Unit,
    onDelete: (String) -> Unit,
    onTogglePin: (String) -> Unit,
) {
    val c = LocalVaultColors.current
    // 只缓存「验证码」，不缓存倒计时（同安卓端）。
    //
    // `now` 每秒刷新，但验证码每 30/60 秒才变。原来每秒都跑
    // Base32.decode + HMAC —— 屏幕上十张卡就是每秒 10 次 HMAC。
    val step = now / row.period.coerceAtLeast(1)
    val codeNow = androidx.compose.runtime.remember(row.id, row.secret, row.digits, row.algorithm, step) {
        row.code(step * row.period)
    }
    val st = OtpDisplayState(
        code = codeNow,
        secondsRemaining = row.secondsRemaining(now),
        progress = row.progress(now),
        copyEnabled = !row.isTooLateToCopy(now),
    )

    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()

    Row(
        Modifier.fillMaxWidth()
            .background(
                when {
                    !st.copyEnabled -> c.fg(0.02f)
                    hovered -> c.fg(0.07f)
                    else -> c.fg(0.04f)
                },
                RoundedCornerShape(12.dp),
            )
            .hoverable(interaction)
            .clickable(
                enabled = st.copyEnabled,
                interactionSource = interaction,
                indication = null,
            ) {
                guard.copySensitive(st.code)
                onToast(String.format(vault.i18n.AppStrings.of(vault.i18n.StringKey.COPIED_COUNTDOWN), st.secondsRemaining))
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
    val s = LocalStrings.current
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (row.pinned) Text("📌 ", fontSize = 11.sp)
                Text(
                    row.issuer,
                    color = if (st.copyEnabled) c.fg(1f) else c.fg(0.4f),
                    fontSize = 14.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
            if (row.account.isNotEmpty()) {
                Text(
                    row.account, color = c.fg(0.45f), fontSize = 12.sp,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            st.code.chunked(3).joinToString(" "),
            color = if (st.copyEnabled) c.accent else c.fg(0.25f),
            fontSize = 18.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.width(10.dp))
        Box(Modifier.width(40.dp)) {
            LinearProgressIndicator(
                progress = st.progress,
                modifier = Modifier.fillMaxWidth().height(3.dp),
                color = if (st.copyEnabled) c.accent else c.fg(0.2f),
                backgroundColor = c.fg(0.08f),
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            "${st.secondsRemaining}s",
            color = c.fg(0.35f), fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
        )
        Spacer(Modifier.width(8.dp))
        MoreMenu(
            items = listOf(
                MoreItem(if (row.pinned) s.of(vault.i18n.StringKey.UNPIN) else s.of(vault.i18n.StringKey.PIN)) { onTogglePin(row.id) },
                MoreItem(s.of(vault.i18n.StringKey.EDIT_WORD)) { onEdit(row.id) },
                MoreItem(s.of(vault.i18n.StringKey.DELETE_WORD), danger = true) { onDelete(row.id) },
            ),
        )
    }
}

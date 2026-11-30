package vault.android

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.core.content.FileProvider
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import vault.biometric.BiometricAvailability
import vault.clipboard.ClipboardGuard
import vault.crypto.Argon2Params
import vault.edit.EditResult
import vault.edit.PasswordEditor
import vault.model.VaultPayload
import vault.store.VaultKeyring
import vault.ui.RowActions
import vault.ui.RowActionResult
import vault.ui.RowProjector
import vault.ui.RowSearch

/**
 * 主界面。
 *
 * 这一版接的是真实流程：解锁 → 解密库 → 界面 → 改动落盘。
 * 密码和 OTP 都能增删改，生物识别可启用，闲置超时自动锁定。
 */
@Composable
fun VaultScreen(
    activity: FragmentActivity,
    clipboard: AndroidClipboardPort,
    biometricPort: AndroidBiometricPort,
    /** 当前主题模式（D1）。 */
    themeMode: vault.ui.ThemeMode = vault.ui.ThemeMode.SYSTEM,
    /** 用户切换主题时回调。 */
    onThemeModeChange: (vault.ui.ThemeMode) -> Unit = {},
    /** 当前界面语言（B5）。 */
    language: vault.i18n.Language = vault.i18n.Language.ZH,
    /** 用户切换语言时回调。 */
    onLanguageChange: (vault.i18n.Language) -> Unit = {},
) {

    val s = LocalStrings.current
    val c = LocalAndroidColors.current
    val store = remember { VaultDiskStore(activity.filesDir) }
    val guard = remember { ClipboardGuard(clipboard) }

    var keyring by remember { mutableStateOf<VaultKeyring?>(null) }
    var payload by remember { mutableStateOf(VaultPayload()) }
    var passwordInput by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf(0) }
    var toast by remember { mutableStateOf<String?>(null) }

    // 编辑状态
    var editingId by remember { mutableStateOf<String?>(null) }
    var inEdit by remember { mutableStateOf(false) }
    var otpEditingId by remember { mutableStateOf<String?>(null) }
    var inOtpEdit by remember { mutableStateOf(false) }

    // 设置面板
    var showSettings by remember { mutableStateOf(false) }
    var showSync by remember { mutableStateOf(false) }
    val syncSettings = remember { SyncSettings(activity) }

    // 生物识别凭据是否存在
    var bioConfigured by remember { mutableStateOf(biometricPort.storedWrappedDek() != null) }

    // 后台线程 → 主线程的投递点（Argon2 解锁、同步等都要用）
    val mainHandler = remember {
        android.os.Handler(android.os.Looper.getMainLooper())
    }

    // 界面存活标记：后台线程回来时不往已销毁的 Composable 写状态
    val uiAlive = remember { java.util.concurrent.atomic.AtomicBoolean(true) }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { uiAlive.set(false) }
    }

    // 生物识别策略层：失败计数 + 冷却 + 密钥失效识别。
    //
    // 之前这个类**只被测试用过**，主代码直接调 `unwrapDek` 绕过了它，
    // 结果是「用户被锁后可以无限次试指纹」，没有失败计数。
    //
    // 状态只在内存：重启应用会重置计数。这是合理的——
    // 攻击者重启也就无法持续攻击，而用户不会因为重启被惩罚。
    val bioPolicy = remember {
        vault.biometric.BiometricPolicy(biometricPort)
    }

    // 主密码失败限速。只在内存，重启程序清零——
    // 防的是「别人拿到手机暴力试」，不是惩罚你自己。
    val throttle = remember { vault.store.UnlockThrottle() }
    var cooldownTick by remember { mutableStateOf(0L) }
    LaunchedEffect(cooldownTick) {
        if (throttle.isCoolingDown()) {
            kotlinx.coroutines.delay(1000)
            cooldownTick++
        }
    }

    // 彩蛋（连点标题七次）
    var easterEggVisible by remember { mutableStateOf(false) }

    // 启动是否已自动尝试过生物识别。只试一次，取消后不反复弹。
    var bioAutoTried by remember { mutableStateOf(false) }

    // 待确认的导出
    var pendingExport by remember {
        mutableStateOf<vault.export.VaultExporter.ExportResult?>(null)
    }

    // 待确认的删除。桌面端一直有二次确认，安卓端之前漏了——
    // 点一下就真删，误触没法挽回。
    var pendingDelete by remember { mutableStateOf<DeleteTarget?>(null) }

    // 待确认的墓碑清理
    var pendingPrune by remember { mutableStateOf<Int?>(null) }

    // 改主密码对话框（B4）
    var showChangePassword by remember { mutableStateOf(false) }

    /**
     * 「需要确认主密码」的待确认项（同桌面）。
     *
     * `stepUp()` 是普通函数，弹窗得由 Composable 渲染，
     * 所以把待办操作存在这里。
     */
    var pendingStepUp by remember {
        mutableStateOf<Pair<vault.biometric.SensitiveAction, () -> Unit>?>(null)
    }


    val appSettings = remember { AndroidSettings(activity) }

    // 上次同步测到的时钟偏差。OTP 页用它判断要不要提示"系统时间不准"。
    //
    // 初值从已保存的设置读；同步面板关闭后重新读一次（用户刚同步完）。
    var syncSkewSeconds by remember { mutableStateOf(syncSettings.clockSkewSeconds()) }

    // ---- 清除所有数据（危险操作）----
    var showWipeConfirm by remember { mutableStateOf(false) }
    var wipePassword by remember { mutableStateOf("") }
    var wipeError by remember { mutableStateOf<String?>(null) }
    var wipeBusy by remember { mutableStateOf(false) }

    // 双列显示开关（D2）
    var twoColumn by remember { mutableStateOf(appSettings.twoColumn) }

    // ---- 首启许可同意（和桌面端一致）----
    var licenseAccepted by remember { mutableStateOf(appSettings.licenseAccepted) }
    if (!licenseAccepted) {
        AndroidLicenseGate(
            language = language,
            onLanguageChange = onLanguageChange,
            onAccept = {
                appSettings.licenseAccepted = true
                licenseAccepted = true
            },
        )
        return
    }
    var autoLockMinutes by remember { mutableStateOf(appSettings.autoLockMinutes) }

    // ---- 闲置自动锁定（5 分钟）----
    var lastActivity by remember { mutableStateOf(System.currentTimeMillis()) }
    val lockAfterMs = autoLockMinutes * 60_000L
    /**
     * 锁定：清掉**所有**解锁态的东西（S12）。
     *
     * 原来各处锁定时只写 `keyring = null; payload = VaultPayload()`，
     * 但界面状态没清——如果正停在编辑页、设置页或某个确认框上，
     * 锁完这些状态还是 true/非 null，UI 会画出半截内容。
     *
     * 密码库锁定后不该残留任何内容，哪怕只是一行标题。
     * 集中到这一个函数，别散在几处各写一遍（那样早晚漏）。
     */
    fun lockNow(reason: String?) {
        keyring?.close()
        keyring = null
        payload = VaultPayload()

        // ---- 界面状态（原来漏掉的部分）----
        inEdit = false
        editingId = null
        inOtpEdit = false
        otpEditingId = null
        showSettings = false
        showSync = false
        pendingExport = null
        pendingPrune = null
        pendingDelete = null
        easterEggVisible = false
        // 改密码框也要清（同桌面，P13）
        showChangePassword = false

        passwordInput = ""
        errorMsg = null
        busy = false

        runCatching { guard.clearNow() }
        if (reason != null) toast = reason
    }

    /**
     * 用生物识别解锁。
     *
     * 抽成函数：解锁页按钮 + 启动自动尝试都要用。
     *
     * 必须跑在后台线程——`unwrapDek` 内部用 CountDownLatch 等指纹结果，
     * 主线程被 park 住的话 BiometricPrompt 的 runOnUiThread 永远排不到，直接 ANR。
     */
    LaunchedEffect(keyring) {
        while (keyring != null) {
            kotlinx.coroutines.delay(15_000)
            // autoLockMinutes = 0 表示关闭。必须显式判断，
            // 否则 lockAfterMs=0 会变成「每轮立刻锁」。
            if (lockAfterMs > 0 && System.currentTimeMillis() - lastActivity > lockAfterMs) {
                lockNow(s.of(vault.i18n.StringKey.IDLE_LOCKED))
            }
        }
    }

    LaunchedEffect(toast) {
        if (toast != null) {
            kotlinx.coroutines.delay(2000)
            toast = null
        }
    }

    fun touch() { lastActivity = System.currentTimeMillis() }

    /**
     * 返回键处理（通用，不依赖任何 ROM）。
     *
     * ### 为什么之前按返回直接回桌面
     *
     * App 从来没接 `OnBackPressedDispatcher`，系统就走 Activity 默认行为
     * （直接 finish）。这和 MIUI/HyperOS 无关——任何 Android 都这样。
     *
     * 用 `BackHandler`（AndroidX 标准 API，注册到 Activity 的
     * OnBackPressedDispatcher），手势导航 / 三键导航 / 实体键都会走这里。
     *
     * ### 层级
     *
     * 深的页面先注册（后注册的优先），所以顺序是：
     * 编辑页 → 设置页 → 主界面（不拦，交给系统退出）
     */
    androidx.activity.compose.BackHandler(
        enabled = inEdit || inOtpEdit || showSettings || showSync,
    ) {
        when {
            // 同步面板先关（它是叠加在主界面上的）
            showSync -> showSync = false
            // 编辑页回列表
            inEdit -> { inEdit = false; editingId = null }
            inOtpEdit -> { inOtpEdit = false; otpEditingId = null }
            // 设置页回主界面
            showSettings -> showSettings = false
        }
        touch()
    }

    /**
     * 二级验证（C1）。
     *
     * 只对**不可逆**的操作要求：彻底删除、导出明文、关闭生物识别。
     * 普通删除/编辑/复制**不验**——一天验十几次用户会直接关掉这功能。
     *
     * ### 必须跑后台线程
     *
     * `unwrapDek` 内部是 CountDownLatch 等指纹结果。
     * 主线程被 park 的话 BiometricPrompt 的 runOnUiThread 永远排不到 → ANR。
     */
    fun stepUp(action: vault.biometric.SensitiveAction, onVerified: () -> Unit) {
        val wrapped = biometricPort.storedWrappedDek()
        if (wrapped == null) {
            // ---- 没配生物识别 ----
            //
            // b57 把「高危操作要拦」的判断写在了 `verify()` 返回之后，
            // 但这里提前 return 了 —— 那个判断**永远走不到**。
            // 注释里刚说完「只是提示但照样放行，等于没拦」，
            // 而下面几行做的正是放行。
            //
            // 现在提到最前面，和 NoVerifierAvailable 分支用同一套语义。
            //
            // 第三轮验收指出「拒绝」是错的：**逐条复制密码不需要二级验证**，
            // 攻击者照样能一条条偷走，而合法用户被挡在导出外面——
            // 保护是象征性的。而且没有指纹硬件的设备永远配不了。
            //
            // 改成回退到主密码验证。
            if (action.requiresVerifier) {
                pendingStepUp = action to onVerified
            } else {
                // 这类操作本来就有自己的二次确认框（如清空回收站），
                // 不需要再强制生物识别。
                toast = s.of(vault.i18n.StringKey.VS_NO_BIOMETRIC_STEPUP)
                onVerified()
            }
            return
        }

        busy = true
        Thread {
            val r = vault.biometric.StepUpVerifier.verify(action, biometricPort, wrapped)
            activity.runOnUiThread {
                busy = false
                when (r) {
                    is vault.biometric.StepUpResult.Verified -> onVerified()
                    is vault.biometric.StepUpResult.NoVerifierAvailable -> {
                        // 同上：回退到主密码，不拒绝
                        if (action.requiresVerifier) {
                            pendingStepUp = action to onVerified
                        } else {
                            onVerified()
                        }
                    }
                    is vault.biometric.StepUpResult.Failed -> toast = r.message
                }
            }
        }.apply { isDaemon = true; name = "step-up"; start() }
    }

    fun biometricUnlock() {
        touch()
        busy = true
        Thread {
            var err: String? = null
            var newKeyring: VaultKeyring? = null
            var newPayload: VaultPayload? = null
            var wasCooldown = false
            try {
                val wrapped = biometricPort.storedWrappedDek()
                    ?: error("没有生物识别凭据")
                val header = store.readHeader() ?: error("库文件不存在")

                // ---- 走 Policy，而不是直接 unwrap ----
                //
                // `BiometricPolicy` 里有一整套规则（5 次失败冷却、
                // 密钥失效识别、主密码回落），之前**只有测试在用**，
                // 主代码直接调 `unwrapDek` 绕过了它。
                //
                // 结果就是：用户被锁后可以无限次试指纹，没有失败计数。
                when (val r = bioPolicy.unlock(wrapped)) {
                    is vault.biometric.UnlockResult.Success -> {
                        val dek = r.dek
                        try {
                            val k = VaultKeyring.fromDek(header, dek)
                            newPayload = store.load(k)
                            newKeyring = k
                        } finally {
                            dek.fill(0)
                        }
                    }
                    is vault.biometric.UnlockResult.Cooldown -> {
                        wasCooldown = true
                        err = String.format(
                            s.of(vault.i18n.StringKey.VS_BIO_COOLDOWN),
                            r.waitMs / 1000,
                        )
                    }
                    is vault.biometric.UnlockResult.NeedPassword -> {
                        // Policy 已经给出了原因（密钥失效 / 认证失败），
                        // 直接用它带的文案
                        err = r.reason
                    }
                }
            } catch (e: vault.biometric.BiometricKeyInvalidatedException) {
                err = s.of(vault.i18n.StringKey.VS_BIO_INVALIDATED)
            } catch (e: Throwable) {
                err = String.format(s.of(vault.i18n.StringKey.VS_BIO_FAILED_MSG), e.message ?: e::class.simpleName)
            }
            activity.runOnUiThread {
                val k = newKeyring
                if (k != null) {
                    keyring = k
                    payload = newPayload ?: VaultPayload()
                    errorMsg = null
                    // 主密码 / 生物识别成功都要重置失败计数
                    bioPolicy.onPasswordUnlocked()
                } else {
                    errorMsg = err ?: s.of(vault.i18n.StringKey.VS_BIO_FAILED)
                    // 冷却中就不自动重试了
                    if (wasCooldown) bioAutoTried = true
                }
                busy = false
            }
        }.start()
    }

    // 启动时自动尝试生物识别（C2）。
    // 只试一次：用户取消后不该反复弹，那是骚扰。
    LaunchedEffect(bioConfigured) {
        if (bioConfigured && store.exists() && !bioAutoTried && keyring == null) {
            bioAutoTried = true
            // 等窗口画出来再弹，否则用户会觉得莫名其妙
            kotlinx.coroutines.delay(300)
            biometricUnlock()
        }
    }

    /**
     * 保存到磁盘，**成功后才**更新内存状态。
     *
     * 原来用 `runCatching` 吞掉写盘异常、然后照样 `payload = p`，
     * 结果是假成功：界面变了但磁盘没写进去，重启后改动消失。
     * 而且上一轮加的 `SyncResult.LocalWriteFailed` 也因此永远触发不了。
     *
     * 现在写盘失败会抛出去，`payload` 不更新。
     */
    fun save(p: VaultPayload): Boolean {
        val k = keyring ?: return false
        return try {
            store.save(k, p)   // 先写盘
            payload = p        // 成功了再更新内存
            true
        } catch (e: Throwable) {
            // 写盘失败：不更新内存、明确提示。
            // 返回 Boolean 让调用点能决定「要不要接着改界面状态」。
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
                    listOf(c.background, c.surface, c.backgroundEnd)
                )
            )
            // 关键：避开状态栏和导航栏，否则顶栏的「保存」会被状态栏压住点不到
            .windowInsetsPadding(WindowInsets.systemBars)
    ) {
        when {
            // ---------------- 密码编辑页 ----------------
            inEdit && keyring != null -> {
                val editing = editingId?.let { payload.passwordById(it) }
                EditScreen(
                    editingId = editingId,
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
                            // **绕过全部校验**（标题/备注/字段长度都没查）。
                            PasswordEditor.update(
                                payload, id = editingId!!,
                                title = t, username = u, password = pw,
                                url = url.ifBlank { null }, notes = notes.ifBlank { null },
                            )
                        }
                        when (result) {
                            is EditResult.Success -> {
                                // 先写盘，成功才关编辑页 + 报「已保存」。
                                // 失败时 save() 自己会 toast。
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

            // ---------------- OTP 编辑页 ----------------
            inOtpEdit && keyring != null -> {
                val editing = otpEditingId?.let { id -> payload.otpById(id) }
                OtpEditScreen(
                    editingId = otpEditingId,
                    initialIssuer = editing?.issuer ?: "",
                    initialAccount = editing?.account ?: "",
                    initialSecret = editing?.secret ?: "",
                    initialAlgorithm = editing?.algorithm ?: "SHA1",
                    initialDigits = editing?.digits ?: 6,
                    initialPeriod = editing?.period ?: 30,
                    onCancel = { inOtpEdit = false; otpEditingId = null },
                    onSave = { iss, acc, sec, algo, dig, per ->
                        val normalized = runCatching {
                            vault.otp.Base32.decode(sec).normalized
                        }.getOrNull()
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
                                if (cur == null) {
                                    null
                                } else {
                                    payload.upsertOtp(
                                        cur.copy(
                                            issuer = iss.trim(),
                                            account = acc.trim(),
                                            secret = normalized,
                                            algorithm = algo,
                                            digits = dig,
                                            period = per,
                                        ).modified()
                                    )
                                }
                            }
                            if (newP != null) {
                                save(newP)
                                inOtpEdit = false
                                otpEditingId = null
                                toast = s.of(vault.i18n.StringKey.SAVED)
                            } else {
                                toast = s.of(vault.i18n.StringKey.ENTRY_DELETED)
                            }
                        }
                    },
                    onToast = { toast = it },
                )
            }

            // ---------------- 解锁页 ----------------
            keyring == null -> {
                val bioAvailable = remember { biometricPort.availability() }
                val bioUsable = bioAvailable is BiometricAvailability.Available && bioConfigured
                UnlockScreen(
                    isNew = !store.exists(),
                    passwordInput = passwordInput,
                    onPasswordChange = { passwordInput = it; errorMsg = null; touch() },
                    showPassword = showPassword,
                    onToggleShow = { showPassword = !showPassword },
                    errorMsg = errorMsg,
                    busy = busy,
                    cooldownSeconds = if (throttle.isCoolingDown()) throttle.remainingSeconds() else 0L,
                    biometricAvailable = bioUsable,
                    onBiometricUnlock = { biometricUnlock() },
                    onUnlock = {
                        touch()
                        when {
                            passwordInput.isBlank() -> errorMsg = s.of(vault.i18n.StringKey.PW_EMPTY)

                            // 首次创建也要求 8 位，和「修改主密码」一致。
                            // 之前创建时不校验，改密码却强制 8 位，规则前后不统一。
                            !store.exists() && passwordInput.length < 8 ->
                                errorMsg = s.of(vault.i18n.StringKey.PW_TOO_SHORT_UNLOCK)

                            // 冷却中直接拒绝，不做解密（省掉 Argon2 的开销）
                            !throttle.canAttempt() -> errorMsg = throttle.message()

                            else -> {
                                // ---- Argon2 必须放到后台线程 ----
                                //
                                // 原来这段直接在主线程跑 `store.unlock()`。
                                // 实测 Argon2id（64 MiB / 3 轮）要 152-462ms，
                                // 主线程冻结这么久有两个后果：
                                //   1. busy=true 设了但界面来不及重组，
                                //      「处理中…」根本渲染不出来
                                //   2. 低端机可能触发 ANR
                                busy = true
                                val pwChars = passwordInput.toCharArray()
                                Thread {
                                    var okRing: VaultKeyring? = null
                                    var okPayload: VaultPayload? = null
                                    var errMsg: String? = null
                                    var created = false

                                    try {
                                        val existed = store.exists()
                                        val (k, pl) = if (existed) {
                                            store.unlock(pwChars)
                                        } else {
                                            created = true
                                            store.create(
                                                pwChars,
                                                Argon2Params(memoryKib = 65536, iterations = 3, parallelism = 4),
                                            )
                                        }
                                        okRing = k
                                        okPayload = pl
                                    } catch (e: Throwable) {
                                        if (store.exists()) {
                                            val waitSec = throttle.recordFailure()
                                            errMsg = if (waitSec > 0) {
                                                String.format(
                                                    s.of(vault.i18n.StringKey.TOO_MANY_TRIES), waitSec
                                                )
                                            } else {
                                                throttle.message()
                                                    ?: s.of(vault.i18n.StringKey.PW_WRONG)
                                            }
                                        } else {
                                            errMsg = String.format(
                                                s.of(vault.i18n.StringKey.CREATE_FAILED),
                                                e.message,
                                            )
                                        }
                                    } finally {
                                        // 主密码的 CharArray 一定要擦
                                        pwChars.fill('\u0000')
                                    }

                                    mainHandler.post {
                                        if (!uiAlive.get()) return@post
                                        val k = okRing
                                        if (k != null) {
                                            keyring = k
                                            payload = okPayload ?: VaultPayload()
                                            passwordInput = ""
                                            errorMsg = null
                                            throttle.reset()
                                            toast = if (created) {
                                                s.of(vault.i18n.StringKey.CREATED_KEEP_PW)
                                            } else null
                                        } else {
                                            errorMsg = errMsg
                                            if (errMsg != null) cooldownTick++
                                        }
                                        busy = false
                                    }
                                }.apply { isDaemon = true; name = "vault-unlock" }.start()
                            }
                        }
                    },
                    onEasterEgg = { easterEggVisible = true },
                )
            }

            // ---------------- 设置页（全屏二级）----------------
            showSettings -> AndroidSettingsScreen(
                onBack = { showSettings = false },
                onWipeAll = { showWipeConfirm = true },
                // 「是否已配置同步」看 url 和 user 都填了没有。
                syncConfigured = syncSettings.baseUrl().isNotBlank() &&
                    syncSettings.username().isNotBlank(),
                // ---- 库备份（方案 B）----
                // 每次进设置页重新扫，不缓存（目录里通常 0-5 个文件）。
                backups = vault.store.VaultBackups.recent(store.dbFile.parentFile),
                onOpenBackupDir = {
                    // ---- 安卓没有「打开文件夹」 ----
                    //
                    // Android 从 10 起不允许第三方应用浏览别的应用私有目录
                    // （`filesDir` 在 /data/data/<pkg>/ 下，普通文件管理器也进不去）。
                    //
                    // 所以这里的按钮语义和桌面不同：
                    // 桌面是 `Desktop.open(dir)` 真的打开资源管理器；
                    // 安卓改成**把路径复制到剪贴板**，用户粘到「文件」应用的
                    // 搜索框或发给自己的设备，就能定位。
                    //
                    // 两端按钮文案相同（DATA_BACKUP_OPEN_DIR），
                    // 但底层能力不同——这一点在 i18n 里没法区分，
                    // 所以靠这里的注释说清楚。
                    val path = store.dbFile.parentFile?.absolutePath
                    if (path != null) {
                        clipboard.write(path)
                        toast = s.of(vault.i18n.StringKey.DATA_BACKUP_PATH_COPIED)
                    }
                },
                bioConfigured = bioConfigured,
                onEnableBio = {
                    // 必须在后台线程：wrapDek 内部要等指纹结果
                    toast = s.of(vault.i18n.StringKey.VS_VERIFY_FP)
                    Thread {
                        val msg = try {
                            val dek = keyring?.requireDek() ?: error("未解锁")
                            // 必须在 finally 里擦：wrapDek 走 Android KeyStore，
                            // 抛异常时原来那句 dek.fill(0) 会被跳过。
                            try {
                                biometricPort.wrapDek(dek)
                            } finally {
                                dek.fill(0)
                            }
                            activity.runOnUiThread {
                                bioConfigured = true
                                toast = s.of(vault.i18n.StringKey.VS_BIO_ENABLED)
                            }
                            null
                        } catch (e: Throwable) {
                            String.format(s.of(vault.i18n.StringKey.HELLO_ENABLE_FAILED), e.message?.take(80))
                        }
                        if (msg != null) {
                            activity.runOnUiThread { toast = msg }
                        }
                    }.start()
                },
                onDisableBio = {
                    stepUp(vault.biometric.SensitiveAction.DISABLE_BIOMETRIC) {
                        biometricPort.removeKey()
                        bioConfigured = false
                        toast = s.of(vault.i18n.StringKey.VS_BIO_DISABLED)
                    }
                },
                autoLockMinutes = autoLockMinutes,
                onChangePassword = { showChangePassword = true },
                onAutoLockChange = { m ->
                    autoLockMinutes = m
                    appSettings.autoLockMinutes = m
                    toast = s.of(vault.i18n.StringKey.AUTOLOCK_SET) + AndroidSettings.label(m)
                },
                themeMode = themeMode,
                onThemeModeChange = onThemeModeChange,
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
                onPruneClick = { n -> pendingPrune = n },
                onExport = { fmt ->
                    stepUp(vault.biometric.SensitiveAction.EXPORT) {
                        pendingExport = if (fmt == "csv") {
                            vault.export.VaultExporter.toCsv(payload)
                        } else {
                            vault.export.VaultExporter.toJson(payload)
                        }
                    }
                },
                onOpenSync = { showSync = true },
            )

            // ---------------- 主界面 ----------------
            else -> {
                Column(Modifier.fillMaxSize()) {
                    // ---- 顶栏 ----
                    //
                    // 英文比中文占地方：中文「设置」两个字约 24dp，
                    // 英文 "Settings" 要 60dp 多。手机宽度只有 360dp 左右，
                    // 原来那套间距在英文下会把 "Settings" 挤成两行
                    // （截图里 "Setti/ngs" 断开）。
                    //
                    // 这里做三件事省出空间：
                    //   1. 标题后的间隔 20dp → 10dp
                    //   2. 按钮左右内边距 10dp → 8dp
                    //   3. 所有文字 maxLines=1 + softWrap=false 兜底
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            s.of(vault.i18n.StringKey.APP_NAME),
                            color = c.fg(1f),
                            fontSize = 17.sp,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                            maxLines = 1,
                        )
                        Spacer(Modifier.width(10.dp))
                        TabBtn(s.of(vault.i18n.StringKey.PASSWORD_WORD), tab == 0) { tab = 0 }
                        Spacer(Modifier.width(4.dp))
                        TabBtn("OTP", tab == 1) { tab = 1 }
                        Spacer(Modifier.weight(1f))
                        // 和桌面端一致：锁定在前、设置在后（用户要求）。
                        AndroidVaultButton(
                            onClick = { lockNow(s.of(vault.i18n.StringKey.VS_LOCKED)) },
                            contentColor = c.fg(0.45f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        ) {
                            Text(
                                s.of(vault.i18n.StringKey.NAV_LOCK),
                                // 13sp 和 Tab 同档。原来是 12sp，
                                // 中文「锁定」和「密码」都是两字看不出来，
                                // 英文 "Password" vs "Lock" 一对比就明显不齐。
                                fontSize = 13.sp,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        Spacer(Modifier.width(2.dp))
                        AndroidVaultButton(
                            onClick = { showSettings = true },
                            contentColor = c.fg(0.5f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        ) {
                            Text(
                                s.of(vault.i18n.StringKey.NAV_SETTINGS),
                                fontSize = 13.sp,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }

                    HorizontalDivider(color = c.fg(0.08f))

                    // 左右滑动切换（用户要求）。
                    //
                    // pager 的 currentPage 和 tab 双向同步：
                    // 点顶栏切页 → LaunchedEffect 让 pager 跟过去；
                    // 滑动翻页 → 回调更新 tab，顶栏高亮跟着变。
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
                            touch()
                        }
                    }

                    androidx.compose.foundation.pager.HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                    ) { page ->
                    if (page == 0) {
                        PasswordList(
                            payload = payload,
                            twoColumn = twoColumn,
                            onEdit = { id -> touch(); editingId = id; inEdit = true },
                            onNew = { touch(); editingId = ""; inEdit = true },
                            onCopy = { id, what ->
                                touch()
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
                            onTogglePin = { id ->
                                touch()
                                val e = payload.passwordById(id)
                                if (e != null) {
                                    val r = PasswordEditor.setPinned(payload, id, !e.pinned)
                                    if (r is EditResult.Success && save(r.payload)) {
                                        toast = if (e.pinned) s.of(vault.i18n.StringKey.UNPINNED) else s.of(vault.i18n.StringKey.PINNED)
                                    }
                                }
                            },
                            onResolveConflict = { keepId, dropId ->
                                touch()
                                // keepId 是冲突副本 → 用它的内容覆盖原件（升正）
                                // 否则就是「保留原件」，直接把副本打墓碑
                                val result =
                                    if (vault.merge.ConflictResolver.isConflictCopy(keepId)) {
                                        vault.merge.ConflictResolver.promoteCopy(payload, keepId)
                                    } else {
                                        vault.merge.ConflictResolver.resolve(payload, keepId, dropId)
                                    }
                                if (result !== payload && save(result)) {
                                    toast = s.of(vault.i18n.StringKey.CONFLICT_RESOLVED)
                                }
                            },
                        )
                    } else {
                        OtpTab(
                            payload = payload,
                            guard = guard,
                            clockSkewSeconds = syncSkewSeconds,
                            twoColumn = twoColumn,
                            onToast = { toast = it },
                            onEdit = { id -> touch(); otpEditingId = id; inOtpEdit = true },
                            onNew = { touch(); otpEditingId = ""; inOtpEdit = true },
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
                            onTogglePin = { id ->
                                touch()
                                val e = payload.otpById(id)
                                if (e != null) {
                                    save(payload.setOtpPinned(id, !e.pinned))
                                    toast = if (e.pinned) s.of(vault.i18n.StringKey.UNPINNED) else s.of(vault.i18n.StringKey.PINNED)
                                }
                            },
                        )
                    }
                    }
                }
            }
        }

        // ---- 高危操作的主密码回退确认 ----
        pendingStepUp?.let { (act, onOk) ->
            AndroidMasterPasswordConfirmDialog(
                action = act,
                onVerified = {
                    pendingStepUp = null
                    onOk()
                },
                onCancel = { pendingStepUp = null },
                verify = { pw ->
                    // verifyPassword 只管计数，**冷却时抛异常**，
                    // 由 AndroidMasterPasswordConfirmDialog 的 submit() 接住。
                    val ok = store.verifyPassword(pw)
                    pw.fill('\u0000')
                    ok
                },
            )
        }

        // ---- 改密码后对齐远端 ----
        //
        // 和桌面端同一套逻辑（见 DesktopVaultStore.alignRemote 的说明）：
        // `changePassword` 只改本机，远端还是旧密码，下次同步会卡死。
        //
        // `VaultFile.alignWithRemote()` 从 b4x 就写好了（含 DEK 比对），
        // 但**从没被调用过**——典型的「只有测试在用」。
        fun alignRemoteAfterPasswordChange(
            newRing: vault.store.VaultKeyring,
            newPw: CharArray,
        ) {
            val dek = runCatching { newRing.requireDek() }.getOrNull() ?: return
            val url = runCatching { syncSettings.baseUrl() }.getOrNull()
            val user = runCatching { syncSettings.username() }.getOrNull()
            val pass = runCatching { syncSettings.password(dek) }.getOrNull()
            dek.fill(0)

            if (url.isNullOrBlank() || user.isNullOrBlank() || pass.isNullOrBlank()) return

            val base = url.trimEnd('/')
            // http 明文就别自动把整库传上去了
            if (vault.sync.SyncUrlCheck.check(base) != vault.sync.SyncUrlCheck.Level.OK) return

            Thread {
                val uri = runCatching { java.net.URI(base) }.getOrNull() ?: return@Thread
                val origin = buildString {
                    append(uri.scheme).append("://").append(uri.host)
                    if (uri.port > 0) append(":").append(uri.port)
                }
                val dirPath = (uri.path ?: "/").trimEnd('/')

                val client = AndroidWebDavClient(
                    baseUrl = origin,
                    username = user,
                    password = pass,
                )

                val aligned = runCatching {
                    val remote = client.get("$dirPath/vault.db")
                    store.alignRemote(remote, newPw, newRing, payload)
                }.getOrDefault(false)

                mainHandler.post {
                    toast = s.of(
                        if (aligned) vault.i18n.StringKey.PW_CHANGED_REMOTE_ALIGNED
                        else vault.i18n.StringKey.PW_CHANGED_REMOTE_FAILED
                    )
                }
            }.apply { isDaemon = true; name = "align-remote" }.start()
        }

        // ---- 改主密码（B4）----
        if (showChangePassword && keyring != null) {
            AndroidChangePasswordDialog(
                onDismiss = { showChangePassword = false },
                onVerifyOld = { pw ->
                    // 冷却时 verifyPassword 会抛 PasswordThrottledException，
                    // 由 AndroidChangePasswordDialog 的确认按钮接住并显示等待秒数。
                    val ok = store.verifyPassword(pw)
                    pw.fill('\u0000')
                    ok
                },
        onConfirm = { newPw ->
                    val old = keyring
                    if (old != null) {
                        // 对齐远端要用，先拷一份
                        val newPwForAlign = newPw.copyOf()
                        runCatching {
                            val (newRing, _) = store.changePassword(old, payload, newPw)
                            old.close()
                            keyring = newRing
                            toast = s.of(vault.i18n.StringKey.PW_CHANGED)

                            // ---- 对齐远端（原来没有这一步）----
                            //
                            // 只改本机的话，远端还是旧密码，
                            // 下次同步抛 SaltMismatchException → 用户卡死。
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

        // ---- 墓碑清理确认（S4）----
        pendingPrune?.let { count ->
            AlertDialog(
                onDismissRequest = { pendingPrune = null },
                containerColor = c.surface,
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
                        pendingPrune = null
                    }) {
                        Text(s.of(vault.i18n.StringKey.PRUNE_ACTION), color = c.danger)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingPrune = null }) {
                        Text(s.of(vault.i18n.StringKey.COMMON_CANCEL), color = c.fg(0.6f))
                    }
                },
            )
        }

        // ---- 删除确认 ----
        // 桌面端一直有这一步，安卓端之前漏了：点「删除」直接生效，
        // 误触就没法挽回（墓碑虽然还在库里，但界面上看不到恢复入口）。
        pendingDelete?.let { target ->
            AlertDialog(
                onDismissRequest = { pendingDelete = null },
                containerColor = c.surface,
                title = { Text(s.of(vault.i18n.StringKey.DELETE_TITLE), color = c.fg(1f), fontSize = 16.sp) },
                text = {
                    Column {
                        Text(
                            String.format(s.of(vault.i18n.StringKey.DELETE_BODY), target.title),
                            color = c.fg(0.8f), fontSize = 13.sp,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            s.of(vault.i18n.StringKey.VS_DELETE_NOTE),
                            color = c.warning, fontSize = 11.sp,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        when (target.kind) {
                            DeleteKind.PASSWORD -> {
                                val r = PasswordEditor.delete(payload, target.id)
                                if (r is EditResult.Success) {
                                    save(r.payload)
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

        // ---- 导出确认（S8）----
        pendingExport?.let { result ->
            AlertDialog(
                onDismissRequest = { pendingExport = null },
                containerColor = c.surface,
                title = { Text(s.of(vault.i18n.StringKey.DATA_EXPORT_CONFIRM_TITLE), color = c.fg(1f), fontSize = 16.sp) },
                text = {
                    Column {
                        Text(
                            String.format(s.of(vault.i18n.StringKey.EXPORT_CONFIRM_1), result.entryCount),
                            color = c.fg(0.8f), fontSize = 13.sp,
                        )
                        Spacer(Modifier.height(8.dp))
                        // 文案和桌面端逐字一致。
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
                        // 写到 app 的 cache 目录，然后用系统分享交出去。
                        // 不用 MediaStore：那会留在相册/文档里，更容易被忘记。
                        runCatching {
                            val dir = java.io.File(activity.cacheDir, "export")

                            // 先清空上一次的导出。
                            //
                            // 为什么每次导出前都清：保证同一时刻只有一个明文文件
                            // 在磁盘上，最坏情况下的暴露窗口从「永久」缩到「一次导出」。
                            //
                            // 为什么不在 startActivity 之后立刻删：
                            // 用户可能选「保存到文件」或「发到微信」，
                            // 分享目标需要读完才能删。所以靠「下次导出前」
                            // 和「下次启动时」两个时机清。
                            dir.deleteRecursively()
                            dir.mkdirs()

                            val f = java.io.File(dir, result.suggestedFileName)
                            f.writeText(result.content)

                            val uri = androidx.core.content.FileProvider.getUriForFile(
                                activity,
                                "${activity.packageName}.fileprovider",
                                f,
                            )
                            val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            activity.startActivity(
                                android.content.Intent.createChooser(intent, s.of(vault.i18n.StringKey.VS_EXPORT_TO))
                            )
                            toast = String.format(s.of(vault.i18n.StringKey.VS_EXPORT_PICK), result.entryCount)
                        }.onFailure {
                            toast = String.format(s.of(vault.i18n.StringKey.EXPORT_FAILED), it.message?.take(80))
                        }
                        pendingExport = null
                    }) {
                        Text(s.of(vault.i18n.StringKey.VS_EXPORT_CONFIRM), color = c.danger)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingExport = null }) {
                        Text(s.of(vault.i18n.StringKey.COMMON_CANCEL), color = c.fg(0.6f))
                    }
                },
            )
        }

        // ---- 同步面板 ----
        if (showSync && keyring != null) {
            SyncPanel(
                settings = syncSettings,
                keyring = keyring!!,
                payload = payload,
                store = store,
                // 必须检查返回值（同桌面，见 P2）
                // 否则 save 的 false 会被 lambda 丢掉，
                // LocalWriteFailed 永远不可达。
                onSynced = { merged ->
                    if (!save(merged)) {
                        error("本地保存失败，合并结果未落盘")
                    }
                },
                onImported = { newKeyring, newPayload, backup ->
                    // 接管成功：换掉当前的 keyring 和 payload
                    keyring?.close()
                    keyring = newKeyring
                    payload = newPayload

                    // ---- 清除旧的生物识别凭据（P9）----
                    //
                    // 接管换的是整个库：新 salt、新 DEK。
                    // 但 `wrapped_dek` 里存的是**旧 DEK 的密文**。
                    //
                    // 留着的话，下次指纹解锁：
                    //   unwrapDek()        → 解出旧 DEK
                    //   VaultKeyring.fromDek(header, 旧DEK) → 配新头部
                    //   store.load()       → 解密失败
                    //
                    // 用户看到「验证失败」，而且不会自愈。
                    // 直接清掉——旧凭据语义上已经失效。
                    val clearedBio = runCatching {
                        if (biometricPort.storedWrappedDek() != null) {
                            biometricPort.removeKey()
                            true
                        } else false
                    }.getOrDefault(false)
                    if (clearedBio) {
                        bioConfigured = false
                    }

                    showSync = false
                    val base = if (backup != null) {
                        s.of(vault.i18n.StringKey.VS_IMPORTED_BAK)
                    } else {
                        s.of(vault.i18n.StringKey.VS_IMPORTED)
                    }
                    toast = if (clearedBio) {
                        base + "\n" + s.of(vault.i18n.StringKey.VS_IMPORTED_HELLO_CLEARED)
                    } else {
                        base
                    }
                },
                onToast = { toast = it },
                onDismiss = {
                    showSync = false
                    // 面板关掉时重新读偏差——用户可能刚同步完，
                    // OTP 页的提示要跟着更新。
                    syncSkewSeconds = syncSettings.clockSkewSeconds()
                },
            )
        }

        // ---- 清除所有数据（危险操作）----
        if (showWipeConfirm) {
            AlertDialog(
                onDismissRequest = { if (!wipeBusy) showWipeConfirm = false },
                containerColor = c.surface,
                title = { Text(s.of(vault.i18n.StringKey.WIPE_TITLE), color = c.danger, fontSize = 16.sp) },
                text = {
                    Column {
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
                        Text(s.of(vault.i18n.StringKey.WIPE_CONFIRM_LABEL), color = c.fg(0.6f), fontSize = 12.sp)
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
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = c.fg(1f),
                                unfocusedTextColor = c.fg(1f),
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
                    TextButton(
                        onClick = {
                            if (wipePassword.isBlank()) {
                                wipeError = s.of(vault.i18n.StringKey.WIPE_ENTER_PW)
                                return@TextButton
                            }
                            // 第一道：生物识别（没配指纹时会直接放行）
                            stepUp(vault.biometric.SensitiveAction.DELETE_ALL) {
                                wipeBusy = true
                                // 第二道：主密码。必须再验一次，
                                // 因为 stepUp 在没配指纹时不验证。
                                val pw = wipePassword.toCharArray()
                                val ok = try {
                                    store.verifyPassword(pw)
                                } catch (e: vault.store.PasswordThrottledException) {
                                    wipeBusy = false
                                    wipeError = String.format(
                                        s.of(vault.i18n.StringKey.PW_THROTTLED),
                                        e.remainingMs / 1000,
                                    )
                                    return@stepUp
                                } catch (e: Throwable) {
                                    false
                                } finally {
                                    pw.fill('\u0000')
                                }

                                if (!ok) {
                                    wipeBusy = false
                                    wipeError = s.of(vault.i18n.StringKey.PW_WRONG)
                                    return@stepUp
                                }

                                wipePassword = ""
                                // 先关 keyring（擦内存里的 DEK），再删文件。
                                // 顺序不能反：keyring 活着时删库，
                                // 后续任何写盘会把库又写回去。
                                runCatching { keyring?.close() }
                                keyring = null
                                payload = vault.model.VaultPayload()

                                val targets = vault.store.DataWiper.androidTargets(
                                    activity.filesDir,
                                    java.io.File(activity.filesDir.parentFile, "shared_prefs"),
                                    // cache 里的明文导出也必须清掉
                                    activity.cacheDir,
                                )
                                val r = vault.store.DataWiper.wipe(targets)

                                wipeBusy = false
                                if (r.isClean) {
                                    // 删干净了——关掉所有界面 + 杀进程。
                                    // 只 finish() 不够：进程还在，
                                    // 内存里的 payload 副本也还在。
                                    activity.finishAffinity()
                                    android.os.Process.killProcess(
                                        android.os.Process.myPid()
                                    )
                                } else {
                                    showWipeConfirm = false
                                    toast = String.format(s.of(vault.i18n.StringKey.VS_WIPE_PARTIAL), r.failed.size)
                                    r.failed.forEach {
                                        android.util.Log.w("wipe", "删除失败: $it")
                                    }
                                }
                            }
                        },
                        enabled = !wipeBusy,
                    ) {
                        Text(
                            if (wipeBusy) s.of(vault.i18n.StringKey.DELETING) else s.of(vault.i18n.StringKey.CONFIRM_DELETE),
                            color = c.danger,
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showWipeConfirm = false; wipePassword = "" }) {
                        Text(s.of(vault.i18n.StringKey.COMMON_CANCEL), color = c.fg(0.6f))
                    }
                },
            )
        }

        // ---- 彩蛋 ----
        if (easterEggVisible) {
            AlertDialog(
                onDismissRequest = { easterEggVisible = false },
                containerColor = c.surface,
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

        // ---- toast ----
        toast?.let {
            Box(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 44.dp)
                    .background(c.toastBackground, RoundedCornerShape(20.dp))
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            ) {
                Text(it, color = c.toastForeground, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun TabBtn(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalAndroidColors.current
    AndroidVaultButton(
        onClick = onClick,
        background = if (selected) c.fg(0.12f) else Color.Transparent,
        contentColor = if (selected) c.fg(1f) else c.fg(0.5f),
        shape = RoundedCornerShape(10.dp),
        // 内边距 14 → 10：英文标签（"Password"）比中文长得多
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp),
    ) {
        Text(label, fontSize = 13.sp, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun UnlockScreen(
    isNew: Boolean,
    passwordInput: String,
    onPasswordChange: (String) -> Unit,
    showPassword: Boolean,
    onToggleShow: () -> Unit,
    errorMsg: String?,
    busy: Boolean,
    /** 大于 0 表示正在冷却，按钮上显示倒计时。 */
    cooldownSeconds: Long,
    biometricAvailable: Boolean,
    onBiometricUnlock: () -> Unit,
    onUnlock: () -> Unit,
    onEasterEgg: () -> Unit,
) {

    val s = LocalStrings.current
    val c = LocalAndroidColors.current
    Column(
        Modifier.fillMaxSize().padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 连点七次标题出彩蛋。用 clickable(无涟漪) 而不是 pointerInput，
        // 后者会吞掉同层其它控件的点击（我在同步面板上踩过这个坑）。
        var titleTaps by remember { mutableIntStateOf(0) }
        Text(
            s.of(vault.i18n.StringKey.APP_NAME),
            color = c.fg(1f),
            // 30sp 和桌面端一致。
            fontSize = 30.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            modifier = Modifier.clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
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
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(s.of(vault.i18n.StringKey.UNLOCK_PASSWORD_LABEL), color = c.fg(0.3f)) },
            visualTransformation =
                if (showPassword) androidx.compose.ui.text.input.VisualTransformation.None
                else androidx.compose.ui.text.input.PasswordVisualTransformation(),
            singleLine = true,
            isError = errorMsg != null,
            shape = RoundedCornerShape(12.dp),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                imeAction = androidx.compose.ui.text.input.ImeAction.Done
            ),
            // 眼睛图标放输入框内部右侧。
            // 之前是框下面单独一行 TextButton——多占一行高度，
            // 而且和输入框的归属关系不明显。
            // **保留 IconButton 的 48dp 圆形触控区**——那是交互反馈，
            // 去掉之后用户不知道哪里能点。用 offset 往左挪一点即可。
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
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = c.fg(1f),
                unfocusedTextColor = c.fg(1f),
                focusedBorderColor = c.accent,
                unfocusedBorderColor = c.fg(0.15f),
            ),
        )

        // 固定高度的错误提示占位，和桌面端完全一致。
        //
        // 之前是 `errorMsg?.let { ... }` + `Spacer(8.dp)`：
        // 没错误时只有 8dp（输入框和按钮贴得很近），
        // 有错误时撑开 20dp 左右 —— 布局会跳一下。
        //
        // 桌面那边的做法是**永远占着 28dp**：没有错误时是空白，
        // 有错误时正好放进去，布局不跳。这里照抄。
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier.fillMaxWidth().height(28.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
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
            modifier = Modifier.fillMaxWidth().height(48.dp),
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

        if (biometricAvailable) {
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onBiometricUnlock,
                modifier = Modifier.fillMaxWidth().height(46.dp),
                shape = RoundedCornerShape(12.dp),
                enabled = !busy,
            ) {
                Text(s.of(vault.i18n.StringKey.UNLOCK_WITH_BIOMETRIC), color = c.accent, fontSize = 14.sp)
            }
        }

        Spacer(Modifier.height(28.dp))
        Text(
            s.of(vault.i18n.StringKey.UNLOCK_FORGOT_WARNING),
            color = c.fg(0.25f), fontSize = 11.sp,
        )
    }
}

@Composable
private fun PasswordList(
    payload: VaultPayload,
    onEdit: (String) -> Unit,
    onNew: () -> Unit,
    onCopy: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onTogglePin: (String) -> Unit,
    /** 解决冲突：keepId 保留、dropId 丢弃。 */
    onResolveConflict: (String, String) -> Unit,
    /** 用户的双列开关。 */
    twoColumn: Boolean,
) {

    val s = LocalStrings.current
    val c = LocalAndroidColors.current
    var query by remember { mutableStateOf("") }
    // 分两步：投影只随 payload 变，过滤才随 query 变。
    // 原来把 query 也放进投影的 remember key 里，每敲一个字重跑整表投影
    // （含 URI 解析），几千条记录下会卡。
    val allRows = remember(payload) { RowProjector.project(payload) }
    val rows = remember(allRows, query) { RowSearch.filter(allRows, query) }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                placeholder = { Text(s.of(vault.i18n.StringKey.VS_SEARCH), color = c.fg(0.3f), fontSize = 13.sp) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                // 有内容才显示清除按钮
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(
                            onClick = { query = "" },
                            // 和眼睛图标同样：触控区保留，offset 往左推
                            // 48dp 最小触控区，和桌面端一致
                            modifier = Modifier.size(48.dp).offset(x = (-8).dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Clear,
                                contentDescription = s.of(vault.i18n.StringKey.SEARCH_CLEAR),
                                tint = c.fg(0.45f),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                } else null,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = c.fg(1f),
                    unfocusedTextColor = c.fg(1f),
                    focusedBorderColor = c.accent,
                    unfocusedBorderColor = c.fg(0.1f),
                ),
            )

            if (rows.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (query.isEmpty()) s.of(vault.i18n.StringKey.VS_EMPTY_PW)
                        else s.of(vault.i18n.StringKey.NO_MATCH),
                        color = c.fg(0.3f), fontSize = 13.sp,
                    )
                }
                return@Column
            }

            // 双列（D2）。手机竖屏一般 400dp 左右，两列每列才 200dp，
            // 内容放不下——所以阈值取 600dp（横屏或平板才触发）。
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
                // 双列判据：**每列至少 400dp**（不是写死总宽度）。
            //
            // 为什么不写死一个总阈值：那必然要按某台设备调，
            // 换个屏幕就错。问「分成两列后还剩多少」才是本质问题。
            //
            // 400dp 的依据：一行要放下「标题 + 账号 + 复制×2 + 更多」，
            // 实测少于 400dp 按钮文字就开始截断。
            //
            //  手机竖屏 400dp → 每列 200 → 单列
            //  手机横屏 873dp → 每列 436 → 双列
            //  小平板 768dp → 每列 384 → 单列（确实挤）
            //  大平板 1280dp → 双列
            val twoColumns = twoColumn && maxWidth / 2 >= 400.dp
                val chunked = if (twoColumns) rows.chunked(2) else rows.chunked(1)

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(bottom = 88.dp),
                ) {
                    items(chunked.size, key = { it }) { idx ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            chunked[idx].forEach { row ->
                                Box(Modifier.weight(1f)) {
                                    // 入场动画（D3）：淡入 + 上浮
                                    val appear = remember(row.id) {
                                        androidx.compose.animation.core.Animatable(0f)
                                    }
                                    androidx.compose.runtime.LaunchedEffect(row.id) {
                                        appear.animateTo(
                                            1f,
                                            androidx.compose.animation.core.tween(
                                                durationMillis = 220,
                                                delayMillis = idx.coerceAtMost(8) * 25,
                                            ),
                                        )
                                    }
                                    Box(
                                        Modifier.graphicsLayer {
                                            alpha = appear.value
                                            translationY = (1f - appear.value) * 24f
                                        },
                                    ) {
                                    PasswordCardAndroid(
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
                            if (chunked[idx].size == 1 && twoColumns) {
                                Box(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        // 新建按钮（手机端用 FAB，右下角——单手握持时拇指自然落点）。
        //
        // 之前重写 PasswordList 接双列时把这个弄丢了：
        // onNew 参数一路传进来但内部没调用，编译通过、界面没按钮。
        androidx.compose.material3.FloatingActionButton(
            onClick = onNew,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = 24.dp),
            containerColor = c.accent,
            contentColor = c.background,
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = s.of(vault.i18n.StringKey.LIST_NEW_BUTTON),
            )
        }
    }
}

/**
 * 密码卡片（安卓）。
 *
 * 从 [PasswordList] 抽出来是为双列——两列时同一组件要渲染两次。
 */
@Composable
private fun PasswordCardAndroid(
    row: vault.ui.PasswordRow,
    onEdit: (String) -> Unit,
    onCopy: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onTogglePin: (String) -> Unit,
    onResolveConflict: (String, String) -> Unit,
) {

    val s = LocalStrings.current
    val c = LocalAndroidColors.current
    Row(
        Modifier.fillMaxWidth()
            .background(c.fg(0.04f), RoundedCornerShape(12.dp))
            // 点整行不再进编辑（用户要求）。
            // 编辑/置顶/删除在右侧「更多」，行本身只展示。
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (row.pinned) Text("📌 ", fontSize = 11.sp)
                Text(
                    row.title,
                    color = c.fg(1f),
                    fontSize = 14.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                // 冲突副本标记（S9）
                if (row.isConflict) {
                    Spacer(Modifier.width(5.dp))
                    Text(
                        s.of(vault.i18n.StringKey.LIST_BADGE_CONFLICT),
                        color = c.warning,
                        fontSize = 9.sp,
                        modifier = Modifier
                            .background(c.warning.copy(alpha = 0.15f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
            Text(
                row.host?.let { "${row.displayUsername} · $it" } ?: row.displayUsername,
                color = c.fg(0.45f), fontSize = 11.sp,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
        IconBtn(s.of(vault.i18n.StringKey.ACCOUNT_LABEL)) { onCopy(row.id, "u") }
        Spacer(Modifier.width(4.dp))
        IconBtn(s.of(vault.i18n.StringKey.PASSWORD_WORD)) { onCopy(row.id, "p") }
        Spacer(Modifier.width(4.dp))
        IcoMoreMenu(
            items = buildList {
                // 冲突副本才显示解决选项（普通记录不受影响）。
                //
                // 「保留这条」= promoteCopy：副本内容覆盖原件，副本删除。
                // 「保留原件」= resolve：原件保留，副本删除。
                // 只有冲突副本会出现这两个，因为用户需要「选哪份」。
                if (row.isConflict) {
                    val originalId = vault.merge.ConflictResolver.originalIdOf(row.id)
                    if (originalId != null) {
                        add(IcoMoreItem(s.of(vault.i18n.StringKey.KEEP_THIS)) { onResolveConflict(row.id, originalId) })
                        add(IcoMoreItem(s.of(vault.i18n.StringKey.KEEP_ORIGINAL)) { onResolveConflict(originalId, row.id) })
                    }
                }
                add(IcoMoreItem(if (row.pinned) s.of(vault.i18n.StringKey.UNPIN) else s.of(vault.i18n.StringKey.PIN)) { onTogglePin(row.id) })
                add(IcoMoreItem(s.of(vault.i18n.StringKey.EDIT_WORD)) { onEdit(row.id) })
                add(IcoMoreItem(s.of(vault.i18n.StringKey.DELETE_WORD), danger = true) { onDelete(row.id) })
            },
        )
    }
}

/** 待删除项。 */
private data class DeleteTarget(val id: String, val title: String, val kind: DeleteKind)

private enum class DeleteKind { PASSWORD, OTP }

/** 列表行里的小按钮。 */
@Composable
private fun IconBtn(label: String, onClick: () -> Unit) {
    AndroidSmallButton(label) { onClick() }
}

/** 「更多」菜单里的一项。 */
private data class IcoMoreItem(val label: String, val danger: Boolean = false, val onClick: () -> Unit)

/**
 * 「更多」按钮 + 下拉菜单。
 *
 * 把编辑和删除收进来：三个按钮并排时窄屏会挤，
 * 而且删除和「复制密码」挨着容易误触。
 */
@Composable
private fun IcoMoreMenu(items: List<IcoMoreItem>) {
    val c = LocalAndroidColors.current
    var expanded by remember { mutableStateOf(false) }
    Box {
    val s = LocalStrings.current
        AndroidSmallButton(s.of(vault.i18n.StringKey.MORE)) { expanded = true }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            items.forEach { item ->
                DropdownMenuItem(
                    text = {
                        Text(
                            item.label,
                            fontSize = 13.sp,
                            color = if (item.danger) c.danger else c.fg(0.85f),
                        )
                    },
                    onClick = {
                        expanded = false
                        item.onClick()
                    },
                )
            }
        }
    }
}

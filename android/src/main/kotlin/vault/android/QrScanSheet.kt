package vault.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 扫码添加 OTP（B3）。
 *
 * ### 两种入口
 *
 * 1. **相机实时扫** —— 主流方式，对着屏幕上的二维码就行
 * 2. **从图片选** —— 用户已经把二维码截图存下来了
 *
 * 为什么两个都要：很多人加 OTP 是在电脑上打开网站的二维码，
 * 用手机扫很方便；但也有人只有截图，这时候硬要相机就很蠢。
 *
 * ### 相机权限
 *
 * 首次点「扫一扫」会弹系统权限框。用户拒绝时给明确提示 +
 * 「去设置」引导，不要静默失败。
 */
@Composable
fun QrScanSheet(
    onDismiss: () -> Unit,
    /** 解出内容后回调。null 表示解不出或有错误。 */
    onDecoded: (String?) -> Unit,
) {
    val s = LocalStrings.current
    val c = LocalAndroidColors.current
    val context = LocalContext.current

    var mode by remember { mutableStateOf("camera") }
    var error by remember { mutableStateOf<String?>(null) }

    val pickImage = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching { decodeFromUri(context, uri) }.getOrNull()
        if (text != null) onDecoded(text) else error = s.of(vault.i18n.StringKey.QI_NO_QR)
    }

    Column(Modifier.fillMaxSize().background(c.background)) {
        // ---- 顶栏：返回 + 标题 ----
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onDismiss) {
                Icon(
                    Icons.Filled.KeyboardArrowLeft,
                    contentDescription = s.of(vault.i18n.StringKey.COMMON_BACK),
                    tint = c.accent,
                )
            }
            Text(
                s.of(vault.i18n.StringKey.OTP_SCAN_QR),
                color = c.fg(1f), fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        HorizontalDivider(color = c.fg(0.08f))

        // ---- 取景区：正方形 + 圆角 ----------
        //
        // 为什么做成正方形而不是铺满：正方形天然就是「取景框」，
        // 不需要在相机画面上叠任何东西。而叠加层在 SurfaceView 上
        // 会被整个盖住（试过两次，都不生效）。
        androidx.compose.foundation.layout.BoxWithConstraints(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp),
        ) {
            // 正方形边长取「可用宽、可用高」的较小值。
            //
            // 不能只用 fillMaxWidth().aspectRatio(1f)：那会让边长由宽度决定，
            // 屏幕矮的时候正方形比剩余高度还高，直接溢出，
            // 把底部的说明和按钮挤出屏幕（用户截图里按钮不见了）。
            val side = minOf(maxWidth, maxHeight)

            Box(
                Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
            if (mode == "camera") {
                Box(
                    Modifier.size(side)
                        .clip(RoundedCornerShape(20.dp))
                        // 边框画在外层 Box 上，不受 SurfaceView 影响
                        .border(2.dp, c.accent.copy(alpha = 0.5f), RoundedCornerShape(20.dp)),
                ) {
                    CameraScanner(
                        onDecoded = { text -> onDecoded(text) },
                        onError = { error = it },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            } else {
                // 从图片选：占同样大小（side），视觉重心一致
                Box(
                    Modifier.size(side)
                        .background(c.fg(0.04f), RoundedCornerShape(20.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            s.of(vault.i18n.StringKey.QS_PICK_IMAGE),
                            color = c.fg(0.45f), fontSize = 13.sp,
                        )
                        Spacer(Modifier.height(14.dp))
                        AndroidVaultButton(
                            onClick = { pickImage.launch("image/*") },
                            background = c.accent.copy(alpha = 0.15f),
                            contentColor = c.accent,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                        ) {
                            Text(
                                s.of(vault.i18n.StringKey.OTP_SCAN_PICK_IMAGE),
                                fontSize = 14.sp,
                            )
                        }
                    }
                }
            }
            }
        }

        // ---- 底部：说明 + 切换 ----
        //
        // navigationBarsPadding：不加上的话，最下面的按钮会被系统
        // 导航条（手势条）压住——用户截图里「从图片选」只露出半截。
        Column(
            Modifier.fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            error?.let {
                Text(it, color = c.danger, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
            }

            Text(
                s.of(vault.i18n.StringKey.QS_AIM),
                color = c.fg(0.45f), fontSize = 12.sp,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                s.of(vault.i18n.StringKey.QS_PLAIN_SECRET),
                color = c.fg(0.25f), fontSize = 11.sp,
            )

            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ModeTab(
                    label = s.of(vault.i18n.StringKey.OTP_SCAN_CAMERA),
                    selected = mode == "camera",
                    onClick = { mode = "camera"; error = null },
                )
                ModeTab(
                    label = s.of(vault.i18n.StringKey.OTP_SCAN_FROM_IMAGE),
                    selected = mode == "file",
                    onClick = { mode = "file"; error = null },
                )
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun ModeTab(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalAndroidColors.current
    AndroidVaultButton(
        onClick = onClick,
        background = if (selected) c.accent.copy(alpha = 0.18f) else c.fg(0.05f),
        contentColor = if (selected) c.accent else c.fg(0.55f),
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    ) { Text(label, fontSize = 13.sp) }
}

/** 相机实时预览 + 解码。 */
@Composable
private fun CameraScanner(
    onDecoded: (String) -> Unit,
    onError: (String) -> Unit,
    modifier: Modifier = Modifier,
) {

    val s = LocalStrings.current
    val c = LocalAndroidColors.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // 只解一次：相机一秒几十帧，不解锁的话会连续回调几十次
    val handled = remember { AtomicBoolean(false) }

    // 权限状态用三态而不是布尔。
    //
    // 布尔初值只能是 true 或 false，两个都不对：
    // - 初值 false → 首帧就认为「已拒绝」，但其实是「还没问」
    // - 初值 true  → 首帧就去初始化 CameraX，没权限时**直接崩**
    //
    // 之前用户报的「秒闪退、也不问权限」就是这个：permissionDenied 初值 false，
    // 于是第一帧就渲染了 AndroidView → ProcessCameraProvider.getInstance()
    // 在无权限时抛异常。权限请求是 LaunchedEffect 异步发的，来不及。
    var permission by remember { mutableStateOf(PermissionState.UNKNOWN) }

    val requestPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        permission = if (granted) PermissionState.GRANTED else PermissionState.DENIED
    }

    LaunchedEffect(Unit) {
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.CAMERA,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) {
            permission = PermissionState.GRANTED
        } else {
            permission = PermissionState.REQUESTING
            requestPermission.launch(android.Manifest.permission.CAMERA)
        }
    }

    when (permission) {
        PermissionState.UNKNOWN, PermissionState.REQUESTING -> {
            // 关键：这一支**绝不渲染相机**。
            Box(modifier, contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(s.of(vault.i18n.StringKey.QS_REQUESTING), color = c.fg(0.5f), fontSize = 13.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(s.of(vault.i18n.StringKey.QS_ALLOW), color = c.fg(0.3f), fontSize = 11.sp)
                }
            }
            return
        }
        PermissionState.DENIED -> {
            Box(modifier, contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        s.of(vault.i18n.StringKey.OTP_SCAN_NO_CAMERA_PERMISSION),
                        color = c.danger, fontSize = 13.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    AndroidVaultButton(
                        onClick = { requestPermission.launch(android.Manifest.permission.CAMERA) },
                        background = c.fg(0.08f),
                        contentColor = c.accent,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) { Text(s.of(vault.i18n.StringKey.QS_RETRY), fontSize = 12.sp) }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        s.of(vault.i18n.StringKey.QS_USE_IMAGE),
                        color = c.fg(0.35f), fontSize = 11.sp,
                    )
                }
            }
            return
        }
        PermissionState.GRANTED -> {
            // 继续往下渲染相机
        }
    }

    val executor = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) {
        onDispose { executor.shutdown() }
    }

    Box(modifier.background(c.fg(0.04f), RoundedCornerShape(16.dp))) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            val previewView = PreviewView(ctx).apply {
                // **必须用 COMPATIBLE 模式**（TextureView）。
                //
                // 默认的 PERFORMANCE 模式用 SurfaceView——它有独立的
                // Surface，Compose 画的任何东西都**盖不上去**。
                // 实测症状：取景框的框线和暗角遮罩全被相机画面挡住，
                // 只有画面本身可见（用户截图里键盘那块很亮就是这个原因）。
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE

                // 等比填满，不要拉伸
                scaleType = PreviewView.ScaleType.FILL_CENTER
            }
            val future = ProcessCameraProvider.getInstance(ctx)
            future.addListener({
                runCatching {
                    val provider = future.get()
                    val preview = Preview.Builder().build().also {
                        it.setSurfaceProvider(previewView.surfaceProvider)
                    }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    analysis.setAnalyzer(executor) { proxy ->
                        if (handled.get()) {
                            proxy.close()
                            return@setAnalyzer
                        }
                        val text = runCatching { decodeImageProxy(proxy) }.getOrNull()
                        if (text != null && handled.compareAndSet(false, true)) {
                            previewView.post { onDecoded(text) }
                        }
                        proxy.close()
                    }
                    provider.unbindAll()
                    provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        analysis,
                    )
                }.onFailure { onError(String.format(s.of(vault.i18n.StringKey.QS_CAMERA_FAIL), it.message?.take(80))) }
            }, androidx.core.content.ContextCompat.getMainExecutor(ctx))
            previewView
        },
    )
    }
}


/** 从 ImageProxy 解一帧。 */
private fun decodeImageProxy(proxy: ImageProxy): String? {
    val bitmap = proxy.toBitmap()
    val text = decodeBitmap(bitmap)
    bitmap.recycle()
    return text
}

/** 从相册 Uri 解码。 */
private fun decodeFromUri(context: android.content.Context, uri: Uri): String? {
    val input = context.contentResolver.openInputStream(uri) ?: return null
    val bitmap = input.use { BitmapFactory.decodeStream(it) } ?: return null
    val text = decodeBitmap(bitmap)
    bitmap.recycle()
    return text
}

/** Bitmap → ARGB 数组 → ZXing 解码（走 core 里的共用逻辑）。 */
private fun decodeBitmap(bitmap: Bitmap): String? {
    val w = bitmap.width
    val h = bitmap.height
    if (w <= 0 || h <= 0) return null
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    return when (val r = vault.otp.QrDecoder.decodePixels(pixels, w, h)) {
        is vault.otp.QrDecoder.Result.Text -> r.content
        else -> null
    }
}

/**
 * 相机权限的三态。
 *
 * 用布尔有一个致命的歧义：false 是「还没问」还是「问过被拒」？
 * 分不清就会在没权限时去初始化 CameraX——直接崩。
 */
private enum class PermissionState {
    /** 还没检查完（第一帧就是这里）。 */
    UNKNOWN,

    /** 系统权限框正在显示。 */
    REQUESTING,

    GRANTED,

    DENIED,
}

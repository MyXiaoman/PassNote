package vault.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.AlertDialog
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File

/**
 * 从图片导入 OTP（桌面端的「扫码」）。
 *
 * ### 为什么桌面端不做摄像头实时扫
 *
 * 电脑摄像头对着手机屏幕扫码，体验其实很差：对焦慢、屏幕反光、
 * 角度难调。而桌面用户的真实场景多半是「二维码就在我屏幕上」
 * 或者「我存了一张截图」——两种情况都适合**直接读文件**。
 *
 * 真要实时扫，需要的是一套跨平台的相机抽象（Windows 上要走
 * MediaFoundation 或 DirectShow），成本远高于收益。
 * 从图片选这个入口能覆盖 95% 的实际需求。
 */
@Composable
fun QrImportDialog(
    onDismiss: () -> Unit,
    /** 解出的文本内容；null 表示没解出。 */
    onDecoded: (String?) -> Unit,
) {

    val s = LocalStrings.current
    val c = LocalVaultColors.current
    var error by remember { mutableStateOf<String?>(null) }

    fun pickAndDecode() {
        runCatching {
            val chooser = javax.swing.JFileChooser().apply {
                dialogTitle = s.of(vault.i18n.StringKey.QI_TITLE)
                fileFilter = javax.swing.filechooser.FileNameExtensionFilter(
                    s.of(vault.i18n.StringKey.QI_FILTER), "png", "jpg", "jpeg", "gif", "bmp",
                )
            }
            if (chooser.showOpenDialog(null) != javax.swing.JFileChooser.APPROVE_OPTION) {
                return
            }
            val f: File = chooser.selectedFile
            val text = decodeImageFile(f)
            if (text == null) {
                error = s.of(vault.i18n.StringKey.QI_NO_QR)
            } else {
                onDecoded(text)
            }
        }.onFailure {
            error = String.format(s.of(vault.i18n.StringKey.QI_READ_FAIL), it.message?.take(100))
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(s.of(vault.i18n.StringKey.QI_FROM_IMAGE), color = c.fg(1f), fontSize = 16.sp) },
        text = {
            Column(Modifier.width(380.dp)) {
                Text(
                    s.of(vault.i18n.StringKey.QI_PICK_HINT),
                    color = c.fg(0.6f), fontSize = 13.sp,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    s.of(vault.i18n.StringKey.QI_SUPPORT_1) +
                        s.of(vault.i18n.StringKey.QI_SUPPORT_2),
                    color = c.fg(0.4f), fontSize = 11.sp,
                )
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, color = c.danger, fontSize = 11.sp)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { pickAndDecode() }) {
                Text(s.of(vault.i18n.StringKey.OTP_SCAN_PICK_IMAGE), color = c.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(s.of(vault.i18n.StringKey.COMMON_CANCEL), color = c.fg(0.6f))
            }
        },
    )
}

/**
 * 从图片文件解码二维码。
 *
 * 用 `javax.imageio` 读像素（桌面端有，Android 上没有——所以这段
 * 只能在 desktop 模块），然后交给 core 里共用的 `QrDecoder`。
 */
private fun decodeImageFile(file: File): String? {
    val img = javax.imageio.ImageIO.read(file) ?: return null
    val w = img.width
    val h = img.height
    if (w <= 0 || h <= 0) return null

    val pixels = IntArray(w * h)
    img.getRGB(0, 0, w, h, pixels, 0, w)

    return when (val r = vault.otp.QrDecoder.decodePixels(pixels, w, h)) {
        is vault.otp.QrDecoder.Result.Text -> r.content
        else -> null
    }
}

package vault.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 「最近删除」页（安卓）。
 *
 * 删除是打墓碑不是真删，数据一直在库里。但之前界面上看不到——
 * 误删了只能去 NAS 的 history/ 手动翻，对普通人等于没有恢复手段。
 *
 * 既然墓碑还在，就该让用户点两下拿回来。
 */
@Composable
fun AndroidRecycleBinPage(
    payload: vault.model.VaultPayload,
    onRestorePassword: (String) -> Unit,
    onRestoreOtp: (String) -> Unit,
    onPurgePassword: (String) -> Unit,
    onPurgeOtp: (String) -> Unit,
) {

    val s = LocalStrings.current
    val c = LocalAndroidColors.current
    val pwDeleted = payload.deletedPasswords()
    val otpDeleted = payload.deletedOtpEntries()
    val total = pwDeleted.size + otpDeleted.size

    Column(Modifier.fillMaxSize()) {
        Text(
            if (total == 0) s.of(vault.i18n.StringKey.RB_EMPTY_HINT)
            else String.format(s.of(vault.i18n.StringKey.RB_COUNT), total),
            color = c.fg(0.4f), fontSize = 11.sp,
        )
        Spacer(Modifier.height(12.dp))

        if (total == 0) {
            // weight(1f) 而不是 fillMaxSize()：
            // 后者会按「父容器完整高度」算，而上面已经有标题占了空间，
            // 结果 Box 底部溢出被裁，文字看起来偏下。
            // weight 只占剩余空间，居中的才是真正看得见的那块。
            Box(
                Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    s.of(vault.i18n.StringKey.TRASH_EMPTY),
                    color = c.fg(0.25f), fontSize = 13.sp,
                )
            }
            return@Column
        }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(pwDeleted, key = { "pw-" + it.id }) { e ->
                DeletedRowAndroid(
                    title = e.title,
                    subtitle = (if (e.username.isBlank()) s.of(vault.i18n.StringKey.RB_NO_ACCOUNT)
                                else e.username) + s.of(vault.i18n.StringKey.RB_PW_SUFFIX),
                    onRestore = { onRestorePassword(e.id) },
                    onPurge = { onPurgePassword(e.id) },
                )
            }
            items(otpDeleted, key = { "otp-" + it.id }) { e ->
                DeletedRowAndroid(
                    title = e.issuer.ifBlank { s.of(vault.i18n.StringKey.RB_NO_ISSUER) },
                    subtitle = (e.account.ifBlank { s.of(vault.i18n.StringKey.RB_NO_ACCOUNT) }) +
                        s.of(vault.i18n.StringKey.RB_OTP_SUFFIX),
                    onRestore = { onRestoreOtp(e.id) },
                    onPurge = { onPurgeOtp(e.id) },
                )
            }
        }
    }
}

@Composable
private fun DeletedRowAndroid(
    title: String,
    subtitle: String,
    onRestore: () -> Unit,
    onPurge: () -> Unit,
) {

    val s = LocalStrings.current
    val c = LocalAndroidColors.current
    var confirmPurge by remember { mutableStateOf(false) }

    Row(
        Modifier.fillMaxWidth()
            .background(c.fg(0.03f), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = c.fg(0.75f),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                subtitle,
                color = c.fg(0.35f),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AndroidVaultButton(
                onClick = onRestore,
                background = c.accent.copy(alpha = 0.12f),
                contentColor = c.accent,
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            ) { Text(s.of(vault.i18n.StringKey.TRASH_RESTORE), fontSize = 11.sp) }

            AndroidVaultButton(
                onClick = { confirmPurge = true },
                background = c.fg(0.05f),
                contentColor = c.danger,
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            ) { Text(s.of(vault.i18n.StringKey.TRASH_PURGE), fontSize = 11.sp) }
        }
    }

    if (confirmPurge) {
        AlertDialog(
            onDismissRequest = { confirmPurge = false },
            containerColor = c.surface,
            title = { Text(s.of(vault.i18n.StringKey.TRASH_PURGE_CONFIRM_TITLE), color = c.fg(1f), fontSize = 16.sp) },
            text = {
                Text(
                    String.format(s.of(vault.i18n.StringKey.RB_PURGE_WARN), title) +
                        s.of(vault.i18n.StringKey.RB_PURGE_NOTE),
                    color = c.fg(0.7f), fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmPurge = false
                    onPurge()
                }) { Text(s.of(vault.i18n.StringKey.TRASH_PURGE), color = c.danger) }
            },
            dismissButton = {
                TextButton(onClick = { confirmPurge = false }) {
                    Text(s.of(vault.i18n.StringKey.COMMON_CANCEL), color = c.fg(0.6f))
                }
            },
        )
    }
}

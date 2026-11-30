package vault.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.AlertDialog
import androidx.compose.material.OutlinedTextField
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.material.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 改主密码对话框。
 *
 * ### 三步验证
 *
 * 1. 旧密码 —— 证明是本人（不能让别人拿到已解锁的电脑就改密码）
 * 2. 新密码 —— 至少 8 位
 * 3. 确认新密码 —— 两次一致
 *
 * ### 为什么要有「其他设备」的提示
 *
 * 改密码只影响本机。其他设备下次同步时会发现 salt 变了，
 * 那时会提示「远端主密码已变更，请输入新密码」。
 * 用户此刻应该被告知这件事，而不是等同步时才惊讶。
 */
@Composable
fun ChangePasswordDialog(
    onDismiss: () -> Unit,
    /** 验证旧密码。返回 true 表示通过。 */
    onVerifyOld: (CharArray) -> Boolean,
    /** 执行改密码。参数是新密码。 */
    onConfirm: (CharArray) -> Unit,
) {

    val s = LocalStrings.current
    val c = LocalVaultColors.current

    var oldPw by remember { mutableStateOf("") }
    var newPw by remember { mutableStateOf("") }
    var confirmPw by remember { mutableStateOf("") }
    var showPw by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun validate(): String? = when {
        oldPw.isEmpty() -> s.of(vault.i18n.StringKey.PW_ENTER_CURRENT)
        newPw.length < 8 -> s.of(vault.i18n.StringKey.PW_TOO_SHORT)
        newPw == oldPw -> s.of(vault.i18n.StringKey.PW_SAME_AS_OLD)
        newPw != confirmPw -> s.of(vault.i18n.StringKey.PW_MISMATCH)
        else -> null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(s.of(vault.i18n.StringKey.SECURITY_CHANGE_PASSWORD), color = c.fg(1f), fontSize = 16.sp) },
        text = {
            Column(Modifier.width(360.dp)) {
                PwField(s.of(vault.i18n.StringKey.PW_CURRENT_LABEL), oldPw, showPw, { oldPw = it }, { showPw = !showPw })
                Spacer(Modifier.height(10.dp))
                PwField(s.of(vault.i18n.StringKey.PW_NEW_LABEL), newPw, showPw, { newPw = it }, { showPw = !showPw })
                Spacer(Modifier.height(10.dp))
                PwField(s.of(vault.i18n.StringKey.PW_CONFIRM_LABEL), confirmPw, showPw, { confirmPw = it }, { showPw = !showPw })

                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, color = c.danger, fontSize = 11.sp)
                }

                Spacer(Modifier.height(12.dp))
                Text(
                    s.of(vault.i18n.StringKey.PW_AFTER_TITLE) + "\n" +
                        s.of(vault.i18n.StringKey.PW_AFTER_IMMEDIATE) + "\n" +
                        s.of(vault.i18n.StringKey.PW_AFTER_BACKUP) + "\n" +
                        s.of(vault.i18n.StringKey.PW_AFTER_OTHER_DEVICE),
                    color = c.fg(0.4f), fontSize = 11.sp,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val v = validate()
                if (v != null) {
                    error = v
                    return@TextButton
                }
                // 先验旧密码。冷却中会抛 PasswordThrottledException，
                // 必须接住——否则异常冒出 Compose 回调，界面异常。
                val oldOk = try {
                    onVerifyOld(oldPw.toCharArray())
                } catch (e: vault.store.PasswordThrottledException) {
                    error = String.format(s.of(vault.i18n.StringKey.PW_THROTTLED), e.remainingMs / 1000)
                    return@TextButton
                }
                if (!oldOk) {
                    error = s.of(vault.i18n.StringKey.PW_CURRENT_WRONG)
                    return@TextButton
                }
                onConfirm(newPw.toCharArray())
            }) {
                Text(s.of(vault.i18n.StringKey.PW_CONFIRM_ACTION), color = c.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(s.of(vault.i18n.StringKey.COMMON_CANCEL), color = c.fg(0.6f))
            }
        },
    )
}

@Composable
private fun PwField(
    label: String,
    value: String,
    reveal: Boolean,
    onChange: (String) -> Unit,
    onToggle: () -> Unit,
) {
    val c = LocalVaultColors.current
    val s = LocalStrings.current
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(label, color = c.fg(0.4f), fontSize = 11.sp) },
        visualTransformation = if (reveal) VisualTransformation.None
        else PasswordVisualTransformation(),
        shape = RoundedCornerShape(10.dp),
        trailingIcon = {
            VaultButton(
                onClick = onToggle,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(if (reveal) s.of(vault.i18n.StringKey.PW_HIDE) else s.of(vault.i18n.StringKey.PW_SHOW), color = c.fg(0.5f), fontSize = 11.sp)
            }
        },
        colors = TextFieldDefaults.outlinedTextFieldColors(
            textColor = c.fg(1f),
            focusedBorderColor = c.accent,
            unfocusedBorderColor = c.fg(0.15f),
        ),
    )
}

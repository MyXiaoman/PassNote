package vault.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vault.biometric.SensitiveAction
import vault.i18n.StringKey

/**
 * 「这个操作需要确认主密码」对话框（安卓版）。
 *
 * ### 为什么需要它
 *
 * 第三轮验收指出：没配生物识别（或设备没有指纹硬件）的用户，
 * 在高危操作上会**永久**被挡住。
 *
 * 关键理由是：**逐条复制密码不需要任何二级验证**，
 * 攻击者照样能一条条偷走，而合法用户却被挡在导出/改密码/清除数据外面——
 * 保护是象征性的。
 *
 * 所以回退到主密码：知道主密码就能做。
 *
 * ### 与桌面版的差异
 *
 * 桌面用自绘 `Dialog` + `Surface`，安卓用 Material 3 的 `AlertDialog`。
 * 这是各平台的惯例，不强行统一。
 */
@Composable
fun AndroidMasterPasswordConfirmDialog(
    action: SensitiveAction,
    onVerified: () -> Unit,
    onCancel: () -> Unit,
    verify: (CharArray) -> Boolean,
) {
    val s = LocalStrings.current
    val c = LocalAndroidColors.current

    var input by remember { mutableStateOf("") }
    var reveal by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit() {
        if (input.isEmpty()) {
            error = s.of(StringKey.PW_EMPTY)
            return
        }
        val chars = input.toCharArray()
        val ok = try {
            verify(chars)
        } catch (e: vault.store.PasswordThrottledException) {
            // 冷却中必须接住（同桌面版，见那边的说明）
            error = String.format(s.of(StringKey.PW_THROTTLED), e.remainingMs / 1000)
            return
        } finally {
            // 用完立刻擦。String 那份擦不掉，但至少数组不在堆上多待。
            chars.fill('\u0000')
        }
        if (ok) {
            input = ""
            onVerified()
        } else {
            error = s.of(StringKey.PW_WRONG)
        }
    }

    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = c.surface,
        title = {
            Text(
                s.of(StringKey.STEPUP_CONFIRM_TITLE),
                color = c.fg(1f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column {
                // 说明是哪个操作、为什么要验证
                Text(action.label, color = c.accent, fontSize = 13.sp)
                Spacer(Modifier.height(3.dp))
                Text(action.reason, color = c.fg(0.5f), fontSize = 12.sp)

                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it; error = null },
                    label = { Text(s.of(StringKey.STEPUP_ENTER_MASTER), fontSize = 12.sp) },
                    singleLine = true,
                    visualTransformation = if (reveal) VisualTransformation.None
                    else PasswordVisualTransformation(),
                    isError = error != null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(4.dp))
                TextButton(onClick = { reveal = !reveal }, contentPadding = PaddingValues(0.dp)) {
                    Text(
                        if (reveal) s.of(StringKey.PW_HIDE) else s.of(StringKey.PW_SHOW),
                        color = c.accent, fontSize = 11.sp,
                    )
                }

                error?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, color = c.danger, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onCancel) {
                    Text(s.of(StringKey.COMMON_CANCEL), color = c.fg(0.6f), fontSize = 13.sp)
                }
                Spacer(Modifier.width(6.dp))
                TextButton(onClick = { submit() }, enabled = input.isNotEmpty()) {
                    Text(
                        s.of(StringKey.STEPUP_CONFIRM_BUTTON),
                        color = if (input.isNotEmpty()) c.accent else c.fg(0.25f),
                        fontSize = 13.sp,
                    )
                }
            }
        },
    )
}

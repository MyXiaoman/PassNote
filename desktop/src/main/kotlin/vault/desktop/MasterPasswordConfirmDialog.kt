package vault.desktop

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import vault.biometric.SensitiveAction
import vault.i18n.StringKey

/**
 * 「这个操作需要确认主密码」对话框。
 *
 * ### 为什么需要它
 *
 * 第三轮验收指出：没配生物识别（或设备根本没有指纹/Hello 硬件）的用户，
 * 在高危操作上会**永久**被挡住——导不出、改不了主密码、清不了数据。
 *
 * 而这恰恰是「设备没有验证硬件」的场景，用户没有任何出路。
 *
 * 原来的修法是「拒绝 + 引导去配生物识别」，但：
 * 1. 没有指纹模块的台式机永远配不了
 * 2. 逐条复制密码并不需要二级验证，攻击者照样能一条条偷走——
 *    **合法用户被挡住，攻击者没被挡住**，保护是象征性的
 *
 * 所以改成回退到主密码验证：只要知道主密码就能做。
 *
 * ### 为什么不用生物识别那套
 *
 * 这里只需要「证明你是本人」，主密码本身就是最直接的证明。
 * 不需要解 DEK，所以不走 `StepUpVerifier`。
 *
 * @param action 触发确认的操作（用来显示标题和原因）
 * @param onVerified 密码正确时调用
 * @param onCancel 用户取消
 * @param verify 验证密码。返回 true 表示正确
 */
@Composable
fun MasterPasswordConfirmDialog(
    action: SensitiveAction,
    onVerified: () -> Unit,
    onCancel: () -> Unit,
    verify: (CharArray) -> Boolean,
) {
    val s = LocalStrings.current
    val c = LocalVaultColors.current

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
            // ---- 冷却中必须接住 ----
            //
            // `verifyPassword` 在冷却期从「静默返回 false」改成
            // 「抛 PasswordThrottledException」。
            //
            // 这里原来只有 finally 没有 catch，异常会一路冒出
            // Compose 的 onClick 回调 —— 没有人接，桌面端界面异常、
            // 安卓端可能直接崩。
            //
            // 而且 pwThrottle 是 store 的成员，冷却状态还在，
            // 用户重开对话框再点还是崩。
            error = String.format(s.of(StringKey.PW_THROTTLED), e.remainingMs / 1000)
            return
        } finally {
            // 用完立刻擦。String 那份擦不掉，但至少不让数组留在堆上。
            chars.fill('\u0000')
        }
        if (ok) {
            input = ""
            onVerified()
        } else {
            error = s.of(StringKey.PW_WRONG)
        }
    }

    Dialog(onDismissRequest = onCancel) {
        androidx.compose.material.Surface(
            shape = RoundedCornerShape(14.dp),
            color = c.background,
            elevation = 8.dp,
        ) {
            Column(Modifier.width(380.dp).padding(22.dp)) {
                Text(
                    s.of(StringKey.STEPUP_CONFIRM_TITLE),
                    color = c.fg(1f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(6.dp))

                // 说明是哪个操作、为什么要验证
                Text(
                    action.label,
                    color = c.accent, fontSize = 13.sp,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    action.reason,
                    color = c.fg(0.5f), fontSize = 12.sp,
                )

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
                    colors = TextFieldDefaults.outlinedTextFieldColors(
                        textColor = c.fg(0.95f),
                        focusedBorderColor = c.accent,
                        unfocusedBorderColor = c.fg(0.15f),
                        cursorColor = c.accent,
                        errorBorderColor = c.danger,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                // 显示/隐藏
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = { reveal = !reveal }, contentPadding = PaddingValues(0.dp)) {
                    Text(
                        if (reveal) s.of(StringKey.PW_HIDE) else s.of(StringKey.PW_SHOW),
                        color = c.accent, fontSize = 11.sp,
                    )
                }

                error?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, color = c.danger, fontSize = 12.sp)
                }

                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onCancel) {
                        Text(s.of(StringKey.COMMON_CANCEL), color = c.fg(0.6f), fontSize = 13.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    VaultButton(
                        onClick = { submit() },
                        enabled = input.isNotEmpty(),
                        background = if (input.isNotEmpty()) c.accent else c.fg(0.08f),
                        contentColor = if (input.isNotEmpty()) c.background else c.fg(0.3f),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 22.dp, vertical = 9.dp),
                    ) {
                        Text(s.of(StringKey.STEPUP_CONFIRM_BUTTON), fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

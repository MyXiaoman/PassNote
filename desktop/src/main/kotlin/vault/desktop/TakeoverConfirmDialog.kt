package vault.desktop

import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import vault.i18n.StringKey

/**
 * 「从远端接管」的二次确认对话框（桌面版）。
 *
 * ### 为什么需要二次确认
 *
 * 这个操作会**覆盖本地库**。用户必须明确知道两件事：
 *
 * 1. 要填的是**远端那台设备的**主密码，不是本机的
 *    （这是最容易搞错的地方——他刚在本机输过一次密码）
 * 2. 本地库会先备份成 `.bak`，但界面上最终只剩远端的内容
 *
 * ### 和安卓版的差异
 *
 * 桌面用 `Dialog` + `Surface` 自绘，安卓用 Material 3 `AlertDialog`。
 * 各平台惯例不同，不强行统一——但**文案、字号层级、按钮顺序保持一致**。
 *
 * @param remotePassword 远端库的主密码（受控值）
 * @param onRemotePasswordChange 输入变化
 */
@Composable
fun TakeoverConfirmDialog(
    remotePassword: String,
    onRemotePasswordChange: (String) -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val s = LocalStrings.current
    val c = LocalVaultColors.current
    var reveal by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onCancel) {
        androidx.compose.material.Surface(
            shape = RoundedCornerShape(14.dp),
            color = c.background,
            elevation = 8.dp,
        ) {
            Column(Modifier.width(420.dp).padding(22.dp)) {
                Text(
                    s.of(StringKey.SP_IMPORT_TITLE),
                    color = c.fg(1f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(8.dp))

                // 四步说明（和安卓版同一组 key，双语同步）
                Text(
                    s.of(StringKey.SP_IMPORT_STEP_1),
                    color = c.fg(0.5f), fontSize = 12.sp,
                )
                Spacer(Modifier.height(6.dp))
                listOf(
                    StringKey.SP_IMPORT_STEP_2,
                    StringKey.SP_IMPORT_STEP_3,
                    StringKey.SP_IMPORT_STEP_4,
                ).forEach { key ->
                    Text(
                        s.of(key),
                        color = c.fg(0.75f), fontSize = 12.sp, lineHeight = 18.sp,
                    )
                }

                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = remotePassword,
                    onValueChange = onRemotePasswordChange,
                    label = { Text(s.of(StringKey.SP_IMPORT_PW_LABEL), fontSize = 12.sp) },
                    singleLine = true,
                    visualTransformation = if (reveal) VisualTransformation.None
                    else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        if (remotePassword.isNotEmpty()) onConfirm()
                    }),
                    colors = TextFieldDefaults.outlinedTextFieldColors(
                        textColor = c.fg(0.95f),
                        focusedBorderColor = c.accent,
                        unfocusedBorderColor = c.fg(0.15f),
                        cursorColor = c.accent,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(4.dp))
                TextButton(
                    onClick = { reveal = !reveal },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                ) {
                    Text(
                        if (reveal) s.of(StringKey.PW_HIDE) else s.of(StringKey.PW_SHOW),
                        color = c.accent, fontSize = 11.sp,
                    )
                }

                Spacer(Modifier.height(8.dp))
                Text(
                    s.of(StringKey.SP_IMPORT_HINT),
                    color = c.fg(0.35f), fontSize = 11.sp, lineHeight = 16.sp,
                )

                Spacer(Modifier.height(16.dp))
                androidx.compose.foundation.layout.Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End,
                ) {
                    TextButton(onClick = onCancel) {
                        Text(s.of(StringKey.COMMON_CANCEL), color = c.fg(0.6f), fontSize = 13.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    VaultButton(
                        onClick = onConfirm,
                        enabled = remotePassword.isNotEmpty(),
                        background = if (remotePassword.isNotEmpty()) c.accent else c.fg(0.08f),
                        contentColor = if (remotePassword.isNotEmpty()) c.background else c.fg(0.3f),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                            horizontal = 22.dp, vertical = 9.dp,
                        ),
                    ) {
                        Text(s.of(StringKey.SP_IMPORT_CONTINUE), fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

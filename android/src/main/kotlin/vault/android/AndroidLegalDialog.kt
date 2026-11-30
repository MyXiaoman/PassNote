package vault.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vault.legal.Legal

/**
 * 许可与免责声明详情（安卓）。
 *
 * 排版：高度上限 + 内部滚动，窄屏上也不会把对话框撑出屏幕。
 */
@Composable
fun AndroidLegalDialog(english: Boolean, onDismiss: () -> Unit) {
    val c = LocalAndroidColors.current
    val s = LocalStrings.current

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = {
            Text(
                s.of(vault.i18n.StringKey.ST_LICENSE_TITLE),
                color = c.fg(1f), fontSize = 16.sp,
            )
        },
        text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
            ) {
                val mit = Legal.mit(english)
                mit.forEachIndexed { i, line ->
                    when {
                        line.isEmpty() -> Spacer(Modifier.height(10.dp))
                        i == 0 -> Text(
                            line, color = c.fg(0.9f), fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        else -> Text(
                            line, color = c.fg(0.65f), fontSize = 12.sp,
                            lineHeight = 19.sp,
                        )
                    }
                }

                Spacer(Modifier.height(20.dp))
                HorizontalDivider(color = c.fg(0.08f))
                Spacer(Modifier.height(16.dp))

                val dis = Legal.disclaimer(english)
                dis.forEachIndexed { i, line ->
                    when {
                        line.isEmpty() -> Spacer(Modifier.height(10.dp))
                        i == 0 -> Text(
                            line, color = c.warning, fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        else -> Text(
                            line, color = c.fg(0.65f), fontSize = 12.sp,
                            lineHeight = 19.sp,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(s.of(vault.i18n.StringKey.COMMON_CLOSE), color = c.accent)
            }
        },
    )
}

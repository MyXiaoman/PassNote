package vault.android

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vault.i18n.Language
import vault.legal.Legal

/**
 * 首次启动的许可同意页（安卓）。
 *
 * 和桌面端 `LicenseGate` 是同一套逻辑，布局按手机适配：
 * - 正文 `weight(1f)` 可滚动
 * - 勾选 + 按钮固定在底部，加 navigationBarsPadding 防被手势条压住
 * - 语言切换在顶部
 */
@Composable
fun AndroidLicenseGate(
    language: Language,
    onLanguageChange: (Language) -> Unit,
    onAccept: () -> Unit,
) {
    val c = LocalAndroidColors.current
    val s = LocalStrings.current
    val english = language == Language.EN

    var agreed by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize()
            .background(c.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        // ---- 标题 ----
        Text(
            s.of(vault.i18n.StringKey.ST_LICENSE_TITLE),
            color = c.fg(1f), fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            String.format(s.of(vault.i18n.StringKey.LG_READ_HINT), Legal.PRODUCT),
            color = c.fg(0.45f), fontSize = 12.sp,
        )

        Spacer(Modifier.height(10.dp))
        // ---- 语言切换 ----
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Language.ZH to "中文", Language.EN to "English").forEach { (lang, label) ->
                AndroidVaultButton(
                    onClick = { onLanguageChange(lang) },
                    background = if (language == lang) c.accent.copy(alpha = 0.18f) else c.fg(0.05f),
                    contentColor = if (language == lang) c.accent else c.fg(0.55f),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) { Text(label, fontSize = 12.sp) }
            }
        }

        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = c.fg(0.08f))
        Spacer(Modifier.height(10.dp))

        // ---- 正文（滚动）----
        Column(
            Modifier.weight(1f).fillMaxWidth()
                .background(c.fg(0.03f), RoundedCornerShape(10.dp))
                .padding(14.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            val mit = Legal.mit(english)
            mit.forEachIndexed { i, line ->
                when {
                    line.isEmpty() -> Spacer(Modifier.height(9.dp))
                    i == 0 -> Text(
                        line, color = c.fg(0.9f), fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    else -> Text(
                        line, color = c.fg(0.65f), fontSize = 12.sp, lineHeight = 18.sp,
                    )
                }
            }

            Spacer(Modifier.height(18.dp))
            HorizontalDivider(color = c.fg(0.08f))
            Spacer(Modifier.height(14.dp))

            val dis = Legal.disclaimer(english)
            dis.forEachIndexed { i, line ->
                when {
                    line.isEmpty() -> Spacer(Modifier.height(9.dp))
                    i == 0 -> Text(
                        line, color = c.warning, fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    else -> Text(
                        line, color = c.fg(0.65f), fontSize = 12.sp, lineHeight = 18.sp,
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // ---- 勾选 ----
        Row(
            Modifier.fillMaxWidth().clickable { agreed = !agreed },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = agreed,
                onCheckedChange = { agreed = it },
                colors = CheckboxDefaults.colors(checkedColor = c.accent),
            )
            Spacer(Modifier.width(2.dp))
            Text(
                if (english) {
                    "I have read and agree to the MIT License and the disclaimer above."
                } else {
                    s.of(vault.i18n.StringKey.LG_AGREE)
                },
                color = c.fg(0.75f), fontSize = 12.sp,
            )
        }

        Spacer(Modifier.height(10.dp))

        // ---- 继续 ----
        AndroidVaultButton(
            onClick = { if (agreed) onAccept() },
            enabled = agreed,
            modifier = Modifier.fillMaxWidth(),
            background = if (agreed) c.accent else c.fg(0.08f),
            contentColor = if (agreed) c.background else c.fg(0.3f),
            shape = RoundedCornerShape(10.dp),
            contentPadding = PaddingValues(vertical = 12.dp),
        ) {
    val s = LocalStrings.current
            Text(
                s.of(vault.i18n.StringKey.LG_AGREE_BUTTON),
                fontSize = 14.sp, fontWeight = FontWeight.Medium,
            )
        }
    }
}

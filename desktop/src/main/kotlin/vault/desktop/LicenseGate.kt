package vault.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Checkbox
import androidx.compose.material.CheckboxDefaults
import androidx.compose.material.Divider
import androidx.compose.material.Text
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
 * 首次启动的许可同意页（桌面端）。
 *
 * ### 为什么放在程序里而不是 MSI 安装向导
 *
 * jpackage 的 MSI **不支持自定义许可页**（`--license-file` 只对 exe
 * 类型生效，MSI 会忽略）。要在向导里插一页得用 WiX 重写整个安装流程，
 * 成本和风险都不划算。
 *
 * 首启同意页的效果其实更好：用户能完整读到文本、能滚动、
 * 而且语言可以选。
 *
 * ### 排版要点
 *
 * - 文本区 `weight(1f)` 可滚动，不撑破窗口
 * - 段落之间留空行（Legal 里已经用空串分段）
 * - 勾选框固定在底部，不随内容滚走
 * - 「继续」按钮在未勾选时禁用且变灰
 */
@Composable
fun LicenseGate(
    language: Language,
    onLanguageChange: (Language) -> Unit,
    onAccept: () -> Unit,
) {
    val c = LocalVaultColors.current
    val s = LocalStrings.current
    val english = language == Language.EN

    var agreed by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(c.background).padding(horizontal = 40.dp, vertical = 24.dp)) {
        // ---- 标题 ----
        Text(
            s.of(vault.i18n.StringKey.ST_LICENSE_TITLE),
            color = c.fg(1f), fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            if (english) {
                "Please read the following before using ${Legal.PRODUCT}."
            } else {
                String.format(s.of(vault.i18n.StringKey.LG_READ_HINT), Legal.PRODUCT)
            },
            color = c.fg(0.45f), fontSize = 12.sp,
        )
        Spacer(Modifier.height(10.dp))

        // ---- 语言切换 ----
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Language.ZH to "中文", Language.EN to "English").forEach { (lang, label) ->
                VaultButton(
                    onClick = { onLanguageChange(lang) },
                    background = if (language == lang) c.accent.copy(alpha = 0.2f) else c.fg(0.05f),
                    contentColor = if (language == lang) c.accent else c.fg(0.6f),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) { Text(label, fontSize = 12.sp) }
            }
        }

        Spacer(Modifier.height(12.dp))
        Divider(color = c.fg(0.08f))
        Spacer(Modifier.height(12.dp))

        // ---- 正文（可滚动）----
        Column(
            Modifier.weight(1f).fillMaxWidth()
                .background(c.fg(0.03f), RoundedCornerShape(10.dp))
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Legal.mit(english).forEach { line ->
                when {
                    line.isEmpty() -> Spacer(Modifier.height(10.dp))
                    line == Legal.mit(english).first() -> Text(
                        line, color = c.fg(0.9f), fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    else -> Text(line, color = c.fg(0.65f), fontSize = 12.sp, lineHeight = 19.sp)
                }
            }

            Spacer(Modifier.height(20.dp))
            Divider(color = c.fg(0.08f))
            Spacer(Modifier.height(16.dp))

            Legal.disclaimer(english).forEach { line ->
                when {
                    line.isEmpty() -> Spacer(Modifier.height(10.dp))
                    line == Legal.disclaimer(english).first() -> Text(
                        line, color = c.warning, fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    else -> Text(line, color = c.fg(0.65f), fontSize = 12.sp, lineHeight = 19.sp)
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // ---- 勾选 + 继续（固定在底部，不随正文滚动）----
        Row(
            Modifier.fillMaxWidth().clickable { agreed = !agreed },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = agreed,
                onCheckedChange = { agreed = it },
                colors = CheckboxDefaults.colors(checkedColor = c.accent),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                // LG_AGREE 本身就是完整的双语条目，不需要 if (english)
                s.of(vault.i18n.StringKey.LG_AGREE),
                color = c.fg(0.75f), fontSize = 12.sp,
            )
        }

        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            VaultButton(
                onClick = { if (agreed) onAccept() },
                enabled = agreed,
                background = if (agreed) c.accent else c.fg(0.08f),
                contentColor = if (agreed) c.background else c.fg(0.3f),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 28.dp, vertical = 10.dp),
            ) {
                Text(
                    s.of(vault.i18n.StringKey.LG_AGREE_BUTTON),
                    fontSize = 14.sp, fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

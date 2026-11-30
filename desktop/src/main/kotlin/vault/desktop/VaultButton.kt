package vault.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.LocalContentAlpha
import androidx.compose.material.LocalContentColor
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 自己画的按钮。
 *
 * ### 为什么不用 TextButton / Button
 *
 * Material2 的 `TextButton` 内部会调 `minimumTouchTargetSize()`，
 * 把**可点区域**撑到至少 48dp。而我们的按钮内容往往只有 24–30dp 高，
 * 于是就出现了用户截图里的现象：
 *
 * - 背景色块（画在 modifier 上）是内容尺寸
 * - 点击/水波区域是撑大的 48dp
 * - 两个对不上 → 「动画/背景没铺满按钮」
 *
 * 而且给 `TextButton` 传 `modifier = Modifier.background(...)` 时，
 * 背景画在**内层 padding 之外**，圆角和内容边界的视觉关系也会怪。
 *
 * 这个组件把三层统一：
 * `clip(shape)` → `background` → `clickable(带 bounded ripple)` → `padding`
 *
 * 顺序很重要：clip 在最前，保证背景和涟漪都被同一个圆角裁掉；
 * clickable 在 padding 之前，保证点击区 = 背景区。
 */
@Composable
fun VaultButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** 背景色。默认透明（= 纯文字按钮）。 */
    background: Color = Color.Transparent,
    /** 内容色。 */
    contentColor: Color = Color.Unspecified,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(8.dp),
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    /** 是否画水波。纯文字按钮（顶栏那种）不需要。 */
    ripple: Boolean = true,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            // clip 必须在 background 之前：否则背景的方角会溢出圆角
            .clip(shape)
            .background(if (enabled) background else background.copy(alpha = background.alpha * 0.5f))
            // 用最简单的 clickable 重载：它自动从主题取默认水波，
            // 默认就是 bounded（裁在组件边界内），正是我们要的效果。
            // 不用三参重载是因为显式传 indication 必须写 rememberRipple，
            // 而那个在新版 Compose 里已标记废弃（DeprecationLevel.ERROR）。
            .clickable(enabled = enabled, onClick = onClick)
            .padding(contentPadding),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(
            LocalContentColor provides if (contentColor != Color.Unspecified) contentColor
            else LocalContentColor.current,
            LocalContentAlpha provides if (enabled) 1f else 0.4f,
        ) {
            content()
        }
    }
}

/**
 * 小尺寸按钮（列表行里的「复制账号」「更多」这类）。
 *
 * 统一走 [VaultButton]，避免各处自己拼 TextButton + background
 * 又踩到「背景和点击区对不上」的坑。
 */
@Composable
fun SmallActionButton(
    label: String,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = LocalVaultColors.current
    VaultButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        background = c.fg(0.06f),
        contentColor = if (danger) c.danger else c.fg(0.75f),
        shape = RoundedCornerShape(8.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(label, fontSize = 11.sp, style = TextStyle.Default)
    }
}

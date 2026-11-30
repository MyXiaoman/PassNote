package vault.android

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 自己画的按钮（安卓端）。
 *
 * ### 为什么不用 TextButton
 *
 * Material3 的 `TextButton` 有 `minimumTouchTargetSize`（48dp），
 * 但我们的按钮内容往往只有 28–32dp 高。给 TextButton 传
 * `modifier = Modifier.background(...)` 时：
 *
 * - 背景色块画在**内容尺寸**上
 * - 点击区和水波是撑大的 **48dp**
 * - 两者对不上 → 用户看到的「背景/动画没铺满按钮」
 *
 * 这个组件把三层统一成同一块区域：
 *
 * ```
 * clip(shape) → background → clickable → padding → content
 * ```
 *
 * 顺序不能换：clip 必须在最前，否则背景的方角会溢出圆角；
 * clickable 必须在 padding 之前，否则点击区会小于背景区。
 */
@Composable
fun AndroidVaultButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    background: Color = Color.Transparent,
    contentColor: Color = Color.Unspecified,
    shape: Shape = RoundedCornerShape(8.dp),
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                if (enabled) background
                else background.copy(alpha = background.alpha * 0.5f)
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(contentPadding),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(
            LocalContentColor provides
                if (contentColor != Color.Unspecified) contentColor
                else LocalContentColor.current,
        ) {
            content()
        }
    }
}

/** 列表行里的小按钮（复制账号 / 复制密码 / 更多）。 */
@Composable
fun AndroidSmallButton(
    label: String,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = LocalAndroidColors.current
    AndroidVaultButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        background = c.fg(0.06f),
        contentColor = if (danger) c.danger else c.fg(0.75f),
        shape = RoundedCornerShape(8.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(label, fontSize = 11.sp)
    }
}

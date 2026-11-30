package vault.shared

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * 统一开关（双端共用）。
 *
 * ### 为什么要自己画
 *
 * 桌面端用 Material 2，安卓端用 Material 3，两者的 `Switch` 视觉
 * 本来就不一样：
 *
 * - M2：圆点小、带阴影、轨道细、有边框
 * - M3：圆点大、无阴影、轨道粗、打开时圆点变大
 *
 * 光调颜色只能让它们"接近"，不可能一样。所以自己画一个，
 * 双端渲染出来是**同一个像素**。
 *
 * ### 尺寸（改这里等于双端一起改）
 *
 * ```
 * 轨道   46 × 26 dp，圆角 13（正好是高度的一半，胶囊形）
 * 圆点   20 dp 直径，左右各留 3 dp
 * 行程   20 dp（46 - 20 - 3 - 3）
 * 动画   150 ms
 * ```
 *
 * ### 配色
 *
 * 打开时圆点用**背景色**而不是白色——这样深色主题下是深底浅点、
 * 浅色主题下是浅底深点，两种主题的对比度都够。
 * 如果固定用白色，浅色主题下白点 + 浅蓝轨道会糊在一起。
 *
 * @param checked 当前状态
 * @param onCheckedChange 状态变化回调
 * @param modifier 外部修饰符（宽高由内部固定，外部不要再改 size）
 * @param enabled 禁用时整体变淡且不响应点击
 * @param accent 打开时的轨道色（由调用方从当前主题取）
 * @param background 圆点在打开状态下的颜色（通常是页面背景色）
 * @param offTrack 关闭时的轨道色
 * @param offThumb 关闭时的圆点色
 * @param disabledTrack 禁用时的轨道色
 * @param disabledThumb 禁用时的圆点色
 */
@Composable
fun VaultSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accent: Color,
    background: Color,
    offTrack: Color,
    offThumb: Color,
    disabledTrack: Color,
    disabledThumb: Color,
) {
    // 圆点位移：只在 0 和满行程之间插值。
    // 用 animateFloatAsState 而不是 Animatable，因为这里没有中途打断的需求。
    val travel = 20f
    val offsetX by animateFloatAsState(
        targetValue = if (checked) travel else 0f,
        animationSpec = tween(durationMillis = 150),
        label = "switchThumb",
    )

    val trackColor = when {
        !enabled -> disabledTrack
        checked -> accent
        else -> offTrack
    }
    val thumbColor = when {
        !enabled -> disabledThumb
        checked -> background
        else -> offThumb
    }

    Box(
        modifier = modifier
            .size(width = 46.dp, height = 26.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(trackColor)
            .clickable(
                enabled = enabled,
                // indication = null：不要水波纹。
                // 开关本身有圆点滑动的反馈，再加涟漪是双重视觉反馈，很吵。
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onCheckedChange(!checked) },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .offset(x = (3f + offsetX).dp)
                .size(20.dp)
                .clip(CircleShape)
                .background(thumbColor),
        )
    }
}

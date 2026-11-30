package vault.desktop

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import vault.ui.DarkVaultColors
import vault.ui.VaultColors

/**
 * 把 core 里的纯数据配色转成 Compose 的 Color，并提供 CompositionLocal。
 *
 * 为什么要有这个适配层：`core` 不依赖 Compose（那是刻意的，让加密/存储
 * 那些逻辑能在最简 JVM 环境里测），所以颜色只能存成 Int。UI 层负责转。
 */
data class VaultColorScheme(
    val background: Color,
    val backgroundMid: Color,
    val backgroundEnd: Color,
    val fgBase: Color,
    val accent: Color,
    val danger: Color,
    val warning: Color,
    val success: Color,
    val surface: Color,
    val toastBackground: Color,
    val toastForeground: Color,
) {
    /** 前景色的某个透明度。整个界面的 90% 颜色都走这个。 */
    fun fg(alpha: Float): Color = fgBase.copy(alpha = alpha)
}

fun VaultColors.toComposeScheme(): VaultColorScheme = VaultColorScheme(
    background = Color(background),
    backgroundMid = Color(backgroundMid),
    backgroundEnd = Color(backgroundEnd),
    fgBase = Color(fgBase),
    accent = Color(accent),
    danger = Color(danger),
    warning = Color(warning),
    success = Color(success),
    surface = Color(surface),
    toastBackground = Color(toastBackground),
    toastForeground = Color(toastForeground),
)

/**
 * 当前配色。
 *
 * 用 `staticCompositionLocalOf`：主题切换是低频操作（用户点一下），
 * 不需要为此做细粒度重组追踪。读起来零成本。
 */
val LocalVaultColors = staticCompositionLocalOf {
    DarkVaultColors.toComposeScheme()
}

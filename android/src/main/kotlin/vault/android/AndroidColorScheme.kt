package vault.android

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import vault.ui.DarkVaultColors
import vault.ui.VaultColors

/**
 * 把 core 里的纯数据配色转成 Compose 的 Color。
 *
 * 和桌面端 `VaultColorScheme.kt` 是同一套逻辑——core 不依赖 Compose
 * （刻意的，让加密/存储那些逻辑能在最简 JVM 环境测试），所以颜色存成 Int。
 */
data class AndroidColorScheme(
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
    /** 前景色的某个透明度。整个界面的绝大多数颜色都走这个。 */
    fun fg(alpha: Float): Color = fgBase.copy(alpha = alpha)
}

fun VaultColors.toAndroidScheme(): AndroidColorScheme = AndroidColorScheme(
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

val LocalAndroidColors = staticCompositionLocalOf {
    DarkVaultColors.toAndroidScheme()
}


package vault.ui

/**
 * 配色方案（纯数据，不依赖 Compose）。
 *
 * ### 为什么放在 core 且不引用 Compose
 *
 * `core` 是纯 JVM 模块，故意不依赖 Compose——这样加密、存储、合并
 * 这些真正会丢数据的逻辑能在最简环境里测试。颜色定义属于「共享常量」，
 * 放这里能让两端用同一套值，但只能用 Int（ARGB）表示。
 *
 * 各端在 UI 层转成 `Color`：
 * ```kotlin
 * fun VaultColors.toCompose(): VaultColorScheme = ...
 * ```
 *
 * ### 核心抽象：`fg(alpha)`
 *
 * 界面里绝大部分颜色都是「前景色的某个透明度」：
 * - 正文 = fg(1.0)
 * - 次要文字 = fg(0.45)
 * - 分隔线 = fg(0.08)
 *
 * 深色主题下 fg = 白，浅色下 fg = 黑。所以把
 * `Color.White.copy(alpha = X)` 换成 `fg(X)` 之后，两套主题自动成立。
 *
 * 这个抽象不是偷懒——它确实表达了「前景色的透明度变化」这个意图，
 * 比到处写死白色更准确。
 */
data class VaultColors(
    /** 窗口背景色（ARGB）。 */
    val background: Int,
    /** 背景渐变中间色。 */
    val backgroundMid: Int,
    /** 背景渐变末尾色。 */
    val backgroundEnd: Int,

    /**
     * 前景基准色：深色主题 = 白，浅色主题 = 近黑。
     * 所有文字、边框、分隔线都从它派生。
     */
    val fgBase: Int,

    /** 主色调（按钮、链接、选中态）。 */
    val accent: Int,
    /** 危险操作（删除、错误）。 */
    val danger: Int,
    /** 警示（明文提示、弱密码）。 */
    val warning: Int,
    /** 成功/推荐。 */
    val success: Int,

    /** 弹窗、卡片的实心底色。 */
    val surface: Int,
    /** Toast 背景。 */
    val toastBackground: Int,

    /**
     * Toast 的文字色。
     *
     * **刻意不跟随 [fgBase]。** Toast 是浮层，材质设计里它的配色独立于
     * 页面正文——浅色主题下也是深底浅字。原来用 `fg(1f)`，浅色主题下
     * 就成了深灰底 + 近黑字，几乎看不见。
     */
    val toastForeground: Int,
)

/**
 * 深色主题（默认）。
 *
 * 沿用 V1.0 一直在用的那套值，视觉上完全不变。
 */
val DarkVaultColors = VaultColors(
    background = 0xFF14161A.toInt(),
    backgroundMid = 0xFF1E2026.toInt(),
    backgroundEnd = 0xFF181A1F.toInt(),
    fgBase = 0xFFFFFFFF.toInt(),
    // 浅蓝，深色背景上对比度足够（约 7.9:1）
    accent = 0xFF8AB4F8.toInt(),
    // 柔和珊瑚红，不用纯红（纯红在深色上会跳动）
    danger = 0xFFF28B82.toInt(),
    warning = 0xFFFDD663.toInt(),
    success = 0xFF81C995.toInt(),
    surface = 0xFF1E2026.toInt(),
    toastBackground = 0xFF2A2D33.toInt(),
    toastForeground = 0xFFF2F4F7.toInt(),
)

/**
 * 浅色主题。
 *
 * 配色原则：
 * - 背景不用纯白（#FFFFFF 白天看着刺眼），用略带冷调的 #F5F6F8
 * - 主色调加深：8AB4F8 在白底上对比度只有约 2.1:1，撑不住正文；
 *   换成 1A73E8（约 4.6:1，达到 AA）
 * - 危险/警示/成功同理加深
 * - 前景基准从白换成近黑（1A1C1F，不是纯黑——纯黑在浅色背景上会显得硬）
 */
val LightVaultColors = VaultColors(
    background = 0xFFF5F6F8.toInt(),
    backgroundMid = 0xFFFFFFFF.toInt(),
    backgroundEnd = 0xFFEFF1F4.toInt(),
    fgBase = 0xFF1A1C1F.toInt(),
    accent = 0xFF1A73E8.toInt(),
    danger = 0xFFD93025.toInt(),
    warning = 0xFFB06000.toInt(),
    success = 0xFF1E8E3E.toInt(),
    surface = 0xFFFFFFFF.toInt(),
    // 浅色主题下 Toast 依然是深底浅字：深灰底 + 近白字对比度约 12:1，
    // 而且和浅色页面形成明显反差，浮层感更强。
    toastBackground = 0xFF303134.toInt(),
    toastForeground = 0xFFF2F4F7.toInt(),
)

/**
 * 主题模式。
 *
 * `SYSTEM` 是默认值——跟随系统深浅色。这也是用户明确要求的
 * 「支持随系统切换」。
 */
enum class ThemeMode {
    /** 跟随系统。 */
    SYSTEM,

    /** 强制浅色。 */
    LIGHT,

    /** 强制深色。 */
    DARK;

    companion object {
        /** 从持久化的字符串还原；非法值退回 SYSTEM。 */
        fun fromName(name: String?): ThemeMode =
            entries.firstOrNull { it.name == name } ?: SYSTEM
    }
}

/**
 * 根据主题模式和「系统当前是否深色」决定用哪套配色。
 *
 * 注意 `systemInDark` 这个参数：由各端从系统 API 取，
 * core 不依赖任何平台代码，所以只能传进来。
 */
fun resolveColors(mode: ThemeMode, systemInDark: Boolean): VaultColors = when (mode) {
    ThemeMode.LIGHT -> LightVaultColors
    ThemeMode.DARK -> DarkVaultColors
    ThemeMode.SYSTEM -> if (systemInDark) DarkVaultColors else LightVaultColors
}

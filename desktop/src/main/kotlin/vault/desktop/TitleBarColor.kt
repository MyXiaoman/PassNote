package vault.desktop

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.win32.W32APIOptions

/**
 * Windows 标题栏着色。
 *
 * ### 解决的问题
 *
 * 深色界面上顶着一根浅色的系统标题栏，视觉上是割裂的。
 * Windows 11 提供了 `DwmSetWindowAttribute` 可以直接改标题栏颜色，
 * 但 Compose Desktop 没有暴露这个能力，只能自己调 Win32。
 *
 * ### 为什么不是「无边框自绘」
 *
 * 自绘标题栏要重新实现拖动、双击最大化、贴边吸附、Alt+Space 菜单、
 * 多显示器 DPI 切换……每一样都可能出 bug，而收益只是「颜色对了」。
 * 用 DWM 属性是系统原生支持，行为完全不变，只是换了个颜色。
 *
 * ### 兼容性
 *
 * - Windows 11 22000+：支持
 * - Windows 10：**不支持**，调用会返回非 0。此时安静放弃，
 *   标题栏保持系统默认——这是对的，别硬改。
 */
object TitleBarColor {

    /**
     * 沉浸式深色模式。
     *
     * **光设 CAPTION_COLOR 是不够的**——实测在 Windows 11 26H2 上
     * 调用返回 0（成功）但标题栏不变色。必须先把窗口标记成「深色模式」，
     * 系统才会用我们给的 CAPTION_COLOR 去画。
     */
    private const val DWMWA_USE_IMMERSIVE_DARK_MODE = 20
    private const val DWMWA_BORDER_COLOR = 34
    private const val DWMWA_CAPTION_COLOR = 35
    private const val DWMWA_TEXT_COLOR = 36

    private interface DwmApi : StdCallLibrary {
        fun DwmSetWindowAttribute(
            hwnd: HWND,
            attr: Int,
            attrValue: Pointer,
            attrSize: Int,
        ): Int
    }

    private interface User32Ex : StdCallLibrary {
        fun FindWindowW(lpClassName: String?, lpWindowName: String?): HWND?

        /**
         * 强制窗口重绘。
         *
         * **这一步不能省**：DwmSetWindowAttribute 返回 0（成功）之后，
         * 系统并不会立刻用新颜色重画标题栏——它缓存了旧的。实测在
         * Windows 11 26H2 上不加这个调用，标题栏完全不变。
         *
         * 用 SWP_NOMOVE|SWP_NOSIZE|SWP_NOZORDER|SWP_NOACTIVATE|
         * SWP_FRAMECHANGED 让它只做"重算非客户区"这件事，
         * 不移动不改大小不抢焦点。
         */
        fun SetWindowPos(
            hWnd: HWND,
            hWndInsertAfter: HWND?,
            x: Int, y: Int, cx: Int, cy: Int,
            uFlags: Int,
        ): Boolean
    }

    private const val SWP_NOSIZE = 0x0001
    private const val SWP_NOMOVE = 0x0002
    private const val SWP_NOZORDER = 0x0004
    private const val SWP_NOACTIVATE = 0x0010
    private const val SWP_FRAMECHANGED = 0x0020

    /** VAULT_TITLEBAR_DEBUG=1 时打印诊断信息。 */
    private val verbose = System.getenv("VAULT_TITLEBAR_DEBUG") == "1"

    private val dwm: DwmApi? = runCatching {
        Native.load("dwmapi", DwmApi::class.java)
    }.getOrNull()

    private val user32: User32Ex? = runCatching {
        Native.load("user32", User32Ex::class.java, W32APIOptions.UNICODE_OPTIONS)
    }.getOrNull()

    /**
     * 按窗口标题给标题栏上色。
     *
     * @param windowTitle 窗口标题，要和 `Window(title = ...)` 完全一致
     * @param background 背景色（ARGB Int，比如 0xFF14161A）
     * @param foreground 文字色（ARGB Int）
     * @return 是否设置成功（Windows 10 上会返回 false）
     */
    fun apply(windowTitle: String, background: Int, foreground: Int): Boolean {
        val d = dwm ?: return false
        val u = user32 ?: return false

        val hwnd = runCatching { u.FindWindowW(null, windowTitle) }.getOrNull()
        if (hwnd == null || hwnd.pointer == null || Pointer.nativeValue(hwnd.pointer) == 0L) {
            if (verbose) println("[titlebar] 找不到窗口 '$windowTitle'")
            return false
        }
        if (verbose) println("[titlebar] HWND=${Pointer.nativeValue(hwnd.pointer)}")

        // DWM 要的是 COLORREF：0x00BBGGRR（注意是 BGR 顺序，不是 RGB）
        val bg = rgbToColorRef(background)
        val fg = rgbToColorRef(foreground)

        // 先决定这套配色是深还是浅（看前景色亮度：白前景 = 深色主题）
        val isDark = ((foreground shr 16) and 0xFF) > 128
        setInt(d, hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, if (isDark) 1 else 0)

        val bgOk = setInt(d, hwnd, DWMWA_CAPTION_COLOR, bg)
        val fgOk = setInt(d, hwnd, DWMWA_TEXT_COLOR, fg)
        val bdOk = setInt(d, hwnd, DWMWA_BORDER_COLOR, bg)
        // 强制重绘，否则系统会用缓存的旧标题栏
        runCatching {
            u.SetWindowPos(
                hwnd, null, 0, 0, 0, 0,
                SWP_NOMOVE or SWP_NOSIZE or SWP_NOZORDER or SWP_NOACTIVATE or SWP_FRAMECHANGED,
            )
        }

        if (verbose) {
            println("[titlebar] caption=$bgOk text=$fgOk border=$bdOk (bg=0x${bg.toString(16)} fg=0x${fg.toString(16)})")
        }
        return bgOk
    }

    private fun setInt(d: DwmApi, hwnd: HWND, attr: Int, value: Int): Boolean =
        runCatching {
            val buf = com.sun.jna.Memory(4)
            buf.setInt(0, value)
            d.DwmSetWindowAttribute(hwnd, attr, buf, 4) == 0
        }.getOrDefault(false)

    /** ARGB Int → COLORREF（0x00BBGGRR）。 */
    private fun rgbToColorRef(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return (b shl 16) or (g shl 8) or r
    }
}

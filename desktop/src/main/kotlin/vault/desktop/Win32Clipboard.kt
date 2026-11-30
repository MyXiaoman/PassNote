package vault.desktop

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.WinDef

/**
 * 往 Windows 剪贴板写**敏感内容**，并告诉系统「别记录这段」。
 *
 * ### 为什么需要这个
 *
 * 2026-11-25 排查发现：`Win+V` 剪贴板历史会保留你复制过的**所有**内容，
 * 重启都还在。也就是说复制一次密码，它就永久躺在系统历史里了。
 *
 * Android 端早就处理了（`ClipDescription.EXTRA_IS_SENSITIVE`），
 * Windows 端一直用裸的 `StringSelection`，没做任何标记。
 *
 * ### Windows 的三个排除格式
 *
 * 微软没给统一的「这是敏感内容」API，而是三个独立开关，
 * 要**分别注册格式并写入数据**才生效：
 *
 * | 格式名 | 作用 |
 * |---|---|
 * | `ExcludeClipboardContentFromMonitorProcessing` | 不进任何监控/历史（最全） |
 * | `CanIncludeInClipboardHistory` = 0 | 不进 Win+V 历史 |
 * | `CanUploadToCloudClipboard` = 0 | 不上传云端剪贴板 |
 *
 * **实测（本机 Windows 11 26100）**：第三个 `CanUploadToCloudClipboard`
 * 注册返回 0，说明这个格式名在当前系统上不存在。
 * 前两个都能注册成功，而它们才是挡住 Win+V 历史的关键。
 * 所以第三个按「可选」处理，注册不到就跳过。
 *
 * ### 为什么不用 AWT 的 Clipboard
 *
 * `java.awt.datatransfer.Clipboard` 只能写标准 DataFlavor，
 * 没法注册自定义 CF_ 格式。要设上面那些标记，必须直接调 Win32 API。
 *
 * ### 为什么自己声明接口
 *
 * JNA 的 `User32` / `Kernel32` 只包了部分 API：
 * `User32` 有 `RegisterClipboardFormat` 但没有 `OpenClipboard`/`SetClipboardData`，
 * `Kernel32` 有 `GlobalFree` 但没有 `GlobalAlloc`/`GlobalLock`/`GlobalUnlock`。
 * 所以这里单独声明需要的部分。
 */
object Win32Clipboard {

    private const val CF_UNICODETEXT = 13
    private const val GMEM_MOVEABLE = 0x0002

    /** User32 里剪贴板相关的那部分。 */
    private interface User32Clip : Library {
        fun OpenClipboard(hWndNewOwner: WinDef.HWND?): Boolean
        fun EmptyClipboard(): Boolean
        fun SetClipboardData(uFormat: Int, hMem: Pointer): Pointer?
        fun CloseClipboard(): Boolean
        fun RegisterClipboardFormatW(lpszFormat: String): Int
        fun GetClipboardData(uFormat: Int): Pointer?
        fun IsClipboardFormatAvailable(format: Int): Boolean
    }

    /** Kernel32 里的全局内存管理。 */
    private interface Kernel32Mem : Library {
        fun GlobalAlloc(uFlags: Int, dwBytes: Long): Pointer?
        fun GlobalLock(hMem: Pointer): Pointer?
        fun GlobalUnlock(hMem: Pointer): Boolean
        fun GlobalFree(hMem: Pointer): Pointer?
    }

    // 关键：必须指定 UNICODE_OPTIONS。
    // 不指定时 JNA 按 ANSI（系统代码页）编组 Kotlin String，
    // 而 RegisterClipboardFormatW 是宽字符版本，要 UTF-16。
    // 编码错了的格式名会被系统当成「新格式」，每次注册都不一样——
    // 症状就是同一个名字每次返回不同的 ID（实测过：history 从 49743 变到 49774）。
    private val user32: User32Clip by lazy {
        Native.load("user32", User32Clip::class.java, com.sun.jna.win32.W32APIOptions.UNICODE_OPTIONS)
    }
    private val kernel32: Kernel32Mem by lazy {
        Native.load("kernel32", Kernel32Mem::class.java, com.sun.jna.win32.W32APIOptions.UNICODE_OPTIONS)
    }

    /** 设 true 后每一步都打印，排查剪贴板写入失败用。 */
    var verbose = System.getenv("VAULT_CLIP_DEBUG") == "1"

    private fun log(msg: String) {
        if (verbose) System.err.println("[clip] $msg")
    }

    /**
     * 写入文本，并标记为「不记录」。
     *
     * @return true 表示写入成功
     */
    fun writeExcluded(text: String): Boolean {
        // 注册三个排除格式。格式 ID 是系统全局的，重复注册返回同一个 ID。
        val excludeAll = user32.RegisterClipboardFormatW("ExcludeClipboardContentFromMonitorProcessing")
        val noHistory = user32.RegisterClipboardFormatW("CanIncludeInClipboardHistory")
        val noCloud = user32.RegisterClipboardFormatW("CanUploadToCloudClipboard")

        log("格式 ID: exclude=$excludeAll history=$noHistory cloud=$noCloud")
        if (excludeAll == 0) {
            log("Exclude 格式注册失败，放弃")
            return false
        }
        if (!user32.OpenClipboard(null)) {
            log("OpenClipboard 失败（剪贴板被别的程序占着？）")
            return false
        }
        log("OpenClipboard 成功")

        try {
            if (!user32.EmptyClipboard()) {
                log("EmptyClipboard 失败")
                return false
            }
            log("EmptyClipboard 成功")

            // 1. 正文（UTF-16LE，结尾补 \0）
            if (!setGlobalString(CF_UNICODETEXT, text)) {
                log("写正文失败")
                return false
            }
            log("正文写入成功")

            // 2. 三个标记格式，值是 DWORD 0。
            // 注册失败的（返回 0）直接跳过——实测 CanUploadToCloudClipboard
            // 在 Windows 11 26100 上就注册不到，不影响前两个生效。
            listOf(excludeAll, noHistory, noCloud).forEach { fmt ->
                if (fmt != 0) {
                    val ok = setGlobalDword(fmt, 0)
                    log("标记格式 $fmt -> $ok")
                }
            }
            return true
        } finally {
            user32.CloseClipboard()
        }
    }

    /** 分配全局内存写入 UTF-16 字符串，交给剪贴板。 */
    private fun setGlobalString(format: Int, text: String): Boolean {
        val bytes = (text.length + 1) * 2L
        val hMem = kernel32.GlobalAlloc(GMEM_MOVEABLE, bytes) ?: return false
        val ptr = kernel32.GlobalLock(hMem)
        if (ptr == null) {
            kernel32.GlobalFree(hMem)
            return false
        }
        try {
            // JNA 的 Pointer.write 用 UTF-16LE 编码写字符
            val encoded = text.toByteArray(Charsets.UTF_16LE)
            ptr.write(0, encoded, 0, encoded.size)
            ptr.setShort(encoded.size.toLong(), 0)
        } finally {
            kernel32.GlobalUnlock(hMem)
        }

        // SetClipboardData 成功后内存所有权归系统，不能再 GlobalFree
        if (user32.SetClipboardData(format, hMem) == null) {
            kernel32.GlobalFree(hMem)
            return false
        }
        return true
    }

    /** 分配全局内存写入一个 DWORD，交给剪贴板。失败不抛，标记是尽力而为。 */
    private fun setGlobalDword(format: Int, value: Int): Boolean {
        val hMem = kernel32.GlobalAlloc(GMEM_MOVEABLE, 4L) ?: return false
        val ptr = kernel32.GlobalLock(hMem)
        if (ptr == null) {
            kernel32.GlobalFree(hMem)
            return false
        }
        try {
            ptr.setInt(0, value)
        } finally {
            kernel32.GlobalUnlock(hMem)
        }
        if (user32.SetClipboardData(format, hMem) == null) {
            kernel32.GlobalFree(hMem)
            return false
        }
        return true
    }

    /** 读当前剪贴板文本。读不到返回 null。 */
    fun readText(): String? {
        if (!user32.IsClipboardFormatAvailable(CF_UNICODETEXT)) return null
        if (!user32.OpenClipboard(null)) return null
        try {
            val h = user32.GetClipboardData(CF_UNICODETEXT) ?: return null
            val ptr = kernel32.GlobalLock(h) ?: return null
            try {
                return ptr.getWideString(0)
            } finally {
                kernel32.GlobalUnlock(h)
            }
        } finally {
            user32.CloseClipboard()
        }
    }

    /** 清空剪贴板。 */
    fun clear(): Boolean {
        if (!user32.OpenClipboard(null)) return false
        return try {
            user32.EmptyClipboard()
        } finally {
            user32.CloseClipboard()
        }
    }
}

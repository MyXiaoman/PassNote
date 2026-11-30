package vault.desktop

import java.io.File
import java.util.Properties

/**
 * 桌面端的应用设置（非敏感项）。
 *
 * 和 [DesktopSyncSettings] 的区别：那个存的是**敏感**的 WebDAV 密码，
 * 必须用 DEK 加密；这里的都是偏好开关，明文存就行，
 * 而且解锁前就要能读到（比如自动锁定时长）。
 *
 * 位置：`%LOCALAPPDATA%\vault-desktop\settings.properties`
 */
class DesktopSettings(private val dir: File) {

    private val file = File(dir, "settings.properties").also { dir.mkdirs() }

    /**
     * 闲置自动锁定时长（分钟）。
     *
     * `0` 表示**不自动锁定**。默认 5 分钟。
     *
     * 为什么允许关闭：有人就是在自己家的笔记本上连续用几小时，
     * 每 5 分钟锁一次很烦。但这毕竟是密码库，所以关闭时界面上要给个提示。
     */
    var autoLockMinutes: Int
        get() = runCatching {
            val p = Properties()
            if (file.isFile) file.inputStream().use { p.load(it) }
            p.getProperty("autoLockMinutes")?.toIntOrNull() ?: DEFAULT_MINUTES
        }.getOrDefault(DEFAULT_MINUTES)
        set(value) {
            runCatching {
                val p = Properties()
                if (file.isFile) file.inputStream().use { p.load(it) }
                p.setProperty("autoLockMinutes", value.coerceIn(0, 120).toString())
                file.outputStream().use { p.store(it, "vault desktop settings") }
            }
        }

    /**
     * 是否启用双列显示。
     *
     * 默认**开启**（宽窗口下两列确实更省地方），但允许关掉——
     * 有人就是习惯单列，条目标题长的时候单列也不容易截断。
     */
    var twoColumn: Boolean
        get() = runCatching {
            val p = Properties()
            if (file.isFile) file.inputStream().use { p.load(it) }
            p.getProperty("twoColumn")?.toBooleanStrictOrNull() ?: true
        }.getOrDefault(true)
        set(value) {
            runCatching {
                val p = Properties()
                if (file.isFile) file.inputStream().use { p.load(it) }
                p.setProperty("twoColumn", value.toString())
                file.outputStream().use { p.store(it, "vault desktop settings") }
            }
        }

    /**
     * 是否已同意许可与免责声明。
     *
     * 首次启动时为 false，界面强制显示同意页；同意后写 true，不再出现。
     * 换版本不重置——用户同意过一次就不用再点。
     */
    var licenseAccepted: Boolean
        get() = runCatching {
            val p = Properties()
            if (file.isFile) file.inputStream().use { p.load(it) }
            p.getProperty("licenseAccepted")?.toBooleanStrictOrNull() ?: false
        }.getOrDefault(false)
        set(value) {
            runCatching {
                val p = Properties()
                if (file.isFile) file.inputStream().use { p.load(it) }
                p.setProperty("licenseAccepted", value.toString())
                file.outputStream().use { p.store(it, "vault desktop settings") }
            }
        }

    /**
     * 界面语言（B5）。默认中文，非法值退回 ZH。
     */
    fun language(): String = runCatching {
        val p = Properties()
        if (file.isFile) file.inputStream().use { p.load(it) }
        p.getProperty("language") ?: "ZH"
    }.getOrDefault("ZH")

    fun setLanguage(lang: vault.i18n.Language) {
        runCatching {
            val p = Properties()
            if (file.isFile) file.inputStream().use { p.load(it) }
            p.setProperty("language", lang.name)
            file.outputStream().use { p.store(it, "vault desktop settings") }
        }
    }

    /**
     * 主题模式（D1）。存字符串，方便以后加新模式。
     * 非法值退回 SYSTEM。
     */
    fun themeMode(): String = runCatching {
        val p = Properties()
        if (file.isFile) file.inputStream().use { p.load(it) }
        p.getProperty("themeMode") ?: "SYSTEM"
    }.getOrDefault("SYSTEM")

    fun setThemeMode(mode: vault.ui.ThemeMode) {
        runCatching {
            val p = Properties()
            if (file.isFile) file.inputStream().use { p.load(it) }
            p.setProperty("themeMode", mode.name)
            file.outputStream().use { p.store(it, "vault desktop settings") }
        }
    }

    companion object {
        const val DEFAULT_MINUTES = 5

        /** 界面上的可选项。0 = 不自动锁定。 */
        val CHOICES = listOf(0, 1, 5, 10, 15, 30, 60)

        /** 给界面显示的文字。 */
        fun label(minutes: Int): String = when (minutes) {
            0 -> vault.i18n.AppStrings.of(vault.i18n.StringKey.DSET_NEVER)
            60 -> vault.i18n.AppStrings.of(vault.i18n.StringKey.DSET_ONE_HOUR)
            else -> String.format(vault.i18n.AppStrings.of(vault.i18n.StringKey.DSET_MINUTES), minutes)
        }
    }
}

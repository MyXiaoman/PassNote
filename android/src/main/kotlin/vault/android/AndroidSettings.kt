package vault.android

import android.content.Context

/**
 * Android 端的应用设置（非敏感项）。
 *
 * 用 SharedPreferences 存明文就行——这些都是偏好开关，
 * 不像 WebDAV 密码那样需要加密。
 */
class AndroidSettings(context: Context) {

    private val prefs = context.getSharedPreferences("vault_settings", Context.MODE_PRIVATE)

    /**
     * 闲置自动锁定时长（分钟）。`0` 表示关闭。
     *
     * 和桌面端保持同一套取值，方便以后两端行为对齐。
     */
    var autoLockMinutes: Int
        get() = prefs.getInt(K_AUTO_LOCK, DEFAULT_MINUTES)
        set(value) = prefs.edit()
            .putInt(K_AUTO_LOCK, value.coerceIn(0, 120))
            .apply()

    /**
     * 是否已同意许可与免责声明。
     *
     * 首次启动为 false → 强制显示同意页；同意后写 true，不再出现。
     * 换版本不重置。
     */
    var licenseAccepted: Boolean
        get() = prefs.getBoolean(K_LICENSE, false)
        set(value) = prefs.edit().putBoolean(K_LICENSE, value).apply()

    /** 界面语言（B5）。默认中文。 */
    var language: String
        get() = prefs.getString(K_LANG, null) ?: "ZH"
        set(value) = prefs.edit().putString(K_LANG, value).apply()

    /** 是否启用双列显示。默认开启。 */
    var twoColumn: Boolean
        get() = prefs.getBoolean(K_TWO_COL, true)
        set(value) = prefs.edit().putBoolean(K_TWO_COL, value).apply()

    /**
     * 主题模式（D1）。存字符串，非法值退回 SYSTEM。
     */
    fun themeMode(): String =
        prefs.getString(K_THEME, null) ?: "SYSTEM"

    fun setThemeMode(mode: String) {
        prefs.edit().putString(K_THEME, mode).apply()
    }

    companion object {
        private const val K_AUTO_LOCK = "autoLockMinutes"
        private const val K_THEME = "themeMode"
        private const val K_TWO_COL = "twoColumn"
        private const val K_LANG = "language"
        private const val K_LICENSE = "licenseAccepted"
        const val DEFAULT_MINUTES = 5

        /** 给界面显示的文字。 */
        fun label(minutes: Int): String = when (minutes) {
            0 -> vault.i18n.AppStrings.of(vault.i18n.StringKey.DSET_NEVER)
            60 -> vault.i18n.AppStrings.of(vault.i18n.StringKey.DSET_ONE_HOUR)
            else -> String.format(vault.i18n.AppStrings.of(vault.i18n.StringKey.DSET_MINUTES), minutes)
        }
    }
}

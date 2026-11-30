package vault.android

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.fragment.app.FragmentActivity
import vault.clipboard.ClipboardGuard
import vault.crypto.Argon2Params
import vault.model.VaultPayload
import vault.store.VaultFile
import vault.store.VaultKeyring
import java.io.File

/**
 * Android 主界面。
 *
 * 继承 FragmentActivity 是为了给 BiometricPrompt 用（它要求 FragmentActivity）。
 */
class MainActivity : FragmentActivity() {

    private companion object {
        /** 导出文件「算老」的阈值：5 分钟。见 [clearStaleExports]。 */
        const val STALE_EXPORT_MS = 5 * 60 * 1000L

        /** 前台扫描间隔：60 秒。见 [exportCleanTask]。 */
        const val EXPORT_SCAN_INTERVAL_MS = 60 * 1000L
    }

    /**
     * 导出目录。onStop 时按「文件年龄」清理，见 [clearStaleExports]。
     *
     * 存在字段而不是每次 `File(cacheDir, "export")`：onStop 里也要用，
     * 而那时不该再拼路径（不值得为省一个字段重复逻辑）。
     */
    private var exportDir: java.io.File? = null

    /**
     * 清理「够老」的导出文件。
     *
     * ### 为什么不能无条件删
     *
     * 导出走的是 `ACTION_SEND`：把文件交给系统分享面板，
     * 用户选「微信」/「保存到文件」后，**目标应用需要读完才能删**。
     *
     * 而无条件删的时机恰好冲突——`ACTION_SEND` 之后 Activity 就 `onStop` 了
     * （分享面板盖在它上面）。这时删文件，用户会看到「发送失败」。
     *
     * ### 为什么是 5 分钟
     *
     * 正常分享几秒内就选完了。5 分钟后的文件基本可以认定
     * 「用户已经处理完，或者干脆放弃了」，这时候才删是安全的。
     *
     * 残留窗口从「直到下次启动」缩到「最多 5 分钟 + 60 秒前台扫描」。
     */
    private fun clearStaleExports() {
        val dir = exportDir ?: return
        if (!dir.isDirectory) return

        val cutoff = System.currentTimeMillis() - STALE_EXPORT_MS
        runCatching {
            dir.listFiles()?.forEach { f ->
                if (f.isFile && f.lastModified() < cutoff) {
                    f.delete()
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // 进入前台：开始定时扫描。
        //
        // 这是「最多 5 分钟」这个承诺真正成立的地方——
        // 光靠 onStop 的话，用户导出后一直待在应用里就永远不清。
        exportCleaner.removeCallbacks(exportCleanTask)
        exportCleaner.postDelayed(exportCleanTask, EXPORT_SCAN_INTERVAL_MS)
    }

    override fun onStop() {
        super.onStop()
        // 退到后台：停掉定时器（省电），并顺手清一次
        exportCleaner.removeCallbacks(exportCleanTask)
        clearStaleExports()
    }

    override fun onDestroy() {
        super.onDestroy()
        exportCleaner.removeCallbacks(exportCleanTask)
    }

    private lateinit var clipboard: AndroidClipboardPort
    private lateinit var biometricPort: AndroidBiometricPort

    /**
     * 前台定时清理导出文件用。
     *
     * 为什么要它：`onStop` 只在「退到后台」时触发。
     * 如果用户导出后一直停在应用里（切到桌面再回来、或者干脆没动），
     * 明文文件就一直躺着——那正是要防的场景。
     */
    private val exportCleaner = android.os.Handler(android.os.Looper.getMainLooper())

    private val exportCleanTask = object : Runnable {
        override fun run() {
            clearStaleExports()
            // 每 60 秒扫一次。开销极小（目录里通常 0-1 个文件）。
            exportCleaner.postDelayed(this, EXPORT_SCAN_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 防截屏 / 防录屏：应用切换缩略图里也会黑屏
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )

        clipboard = AndroidClipboardPort(this)
        biometricPort = AndroidBiometricPort(this)

        // 导出目录（P15）：onStop 时要按「年龄」清理，见下方说明
        exportDir = java.io.File(cacheDir, "export")

        // ---- 清理上次会话的明文导出残留 ----
        //
        // `cacheDir/export/` 里是用户点「导出」时写下的**全库明文**。
        // 原来这个目录从不清理，Android 的 cache 又可能留很久。
        //
        // 这里在每次启动时清一次：导出过的文件最多活到下次打开应用，
        // 而不是「直到系统自己想起来清 cache」。
        //
        // 为什么在启动时而不在退出时：安卓进程随时可能被系统杀掉，
        // 退出回调不保证执行。
        runCatching {
            java.io.File(cacheDir, "export").deleteRecursively()
        }

        setContent {
            // 主题（D1）：跟随系统 + 手动切换
            val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
            val settings = androidx.compose.runtime.remember { AndroidSettings(this@MainActivity) }
            val themeMode = androidx.compose.runtime.remember {
                androidx.compose.runtime.mutableStateOf(
                    vault.ui.ThemeMode.fromName(settings.themeMode())
                )
            }
            val scheme = androidx.compose.runtime.remember(themeMode.value, systemDark) {
                vault.ui.resolveColors(themeMode.value, systemDark).toAndroidScheme()
            }

            // ---- 界面语言（B5）----
            val language = androidx.compose.runtime.remember {
                androidx.compose.runtime.mutableStateOf(
                    vault.i18n.Language.fromName(settings.language)
                )
            }
            val strings = androidx.compose.runtime.remember(language.value) {
                vault.i18n.stringsFor(language.value)
            }
            // 状态栏 / 导航栏图标颜色跟随主题。
            //
            // ### 为什么需要
            //
            // App 从没设置过 `isAppearanceLightStatusBars`，系统就用默认的
            // 深色图标。而状态栏背景是主题色：
            //   深色主题（#14161A 底）+ 深色图标 → **完全看不见**
            //   浅色主题（#F5F6F8 底）+ 深色图标 → 勉强能看
            //
            // ### 命名很容易搞反
            //
            // `isAppearanceLightStatusBars = true` 的意思是
            // 「状态栏背景是**浅色**的，所以图标要用**深色**」。
            // 名字说的是「背景浅」，不是「图标浅」。
            // 所以深色主题要传 false（背景深 → 图标用浅色）。
            // 直接按「模式 + 系统状态」判断，不去比较两个色板对象。
            // 比较 data class 虽然能work，但依赖「两套色板绝不相等」这个隐含前提。
            val darkTheme = when (themeMode.value) {
                vault.ui.ThemeMode.DARK -> true
                vault.ui.ThemeMode.LIGHT -> false
                else -> systemDark
            }
            androidx.compose.runtime.SideEffect {
                androidx.core.view.WindowCompat.getInsetsController(
                    window, window.decorView,
                ).apply {
                    isAppearanceLightStatusBars = !darkTheme
                    isAppearanceLightNavigationBars = !darkTheme
                }
            }

            // 逻辑层读不到 CompositionLocal，用 AppStrings 单例。
            // 每帧同步一次（幂等，开销可忽略）。
            vault.i18n.AppStrings.set(strings)

            androidx.compose.runtime.CompositionLocalProvider(
                LocalAndroidColors provides scheme,
                LocalStrings provides strings,
                LocalLanguage provides language.value,
            ) {
            val c = LocalAndroidColors.current
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = c.accent,
                    background = c.background,
                    surface = c.surface,
                )
            ) {
                Surface(color = c.background) {
                    VaultScreen(
                        activity = this,
                        clipboard = clipboard,
                        biometricPort = biometricPort,
                        themeMode = themeMode.value,
                        onThemeModeChange = { m ->
                            themeMode.value = m
                            settings.setThemeMode(m.name)
                        },
                        language = language.value,
                        onLanguageChange = { l ->
                            language.value = l
                            settings.language = l.name
                        },
                    )
                }
            }
            }
        }
    }
}

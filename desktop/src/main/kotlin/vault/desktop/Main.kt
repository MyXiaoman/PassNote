package vault.desktop

import androidx.compose.material.MaterialTheme
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material.lightColors
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material.darkColors
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import vault.clipboard.ClipboardPort
import java.io.File

/**
 * 桌面端入口。
 *
 * 数据目录：`%LOCALAPPDATA%\vault-desktop`
 * 不放程序安装目录旁边——那样卸载或换位置会丢库。
 */
fun main() {
    // ---- 启动耗时打点 ----
    // 先量清楚时间花在哪里，再决定优化什么。
    // 用 -Dvault.profile=true 或环境变量 VAULT_PROFILE=1 才输出，平时不干扰。
    val profEnd = System.nanoTime()
    val t0 = profEnd
    val profiling = System.getenv("VAULT_PROFILE") == "1"
    // JVM 启动时刻（毫秒），用来和进程创建时间对比，看 JVM 自己吃了多少
    val jvmStart = java.lang.management.ManagementFactory.getRuntimeMXBean().startTime
    fun mark(label: String) {
        if (profiling) {
            val ms = (System.nanoTime() - t0) / 1_000_000
            val abs = System.currentTimeMillis()
            println("[startup] +${ms}ms  abs=${abs}  jvmAge=${abs - jvmStart}ms  $label")
        }
    }
    mark("main() 进入")

    // 诊断：VAULT_PROBE_HOME=1 时打印所有「找程序目录」的候选值。
    // 用来验证 S6 修复（不再依赖 user.dir）。
    if (System.getenv("VAULT_PROBE_HOME") == "1") {
        println("=== AppHome 探测 ===")
        println("java.home         = " + System.getProperty("java.home"))
        println("user.dir          = " + System.getProperty("user.dir"))
        println("sun.java.command  = " + System.getProperty("sun.java.command"))
        println("jpackage.app-path = " + System.getProperty("jpackage.app-path"))
        println("ProcessHandle.cmd = " + runCatching {
            ProcessHandle.current().info().command().orElse("<空>")
        }.getOrDefault("<异常>"))
        println("AppHome.dir()     = " + vault.desktop.AppHome.dir().absolutePath)
        val home = File(System.getProperty("java.home") ?: "")
        println("java.home 的父目录 = " + home.parentFile?.absolutePath)
        println("  该目录有 app/ 吗       = " + File(home.parentFile, "app").isDirectory)
        println("  该目录有 resources/ 吗 = " + File(home.parentFile, "resources").isDirectory)
        println("=== 结束 ===")
    }

    // ---- 修复 JNA 解压目录（必须在 JNA 类被加载之前）----
    //
    // 受限环境下 C:\Users\<user>\AppData\Local\Temp 是只读的，
    // 而 JNA 会把 jnidispatch.dll 解压到 java.io.tmpdir：
    //
    //   Failed to create temporary file for /com/sun/jna/win32-x86-64/jnidispatch.dll
    //
    // 解决办法：把 tmpdir 指到程序自己所在的目录（那边确定可写）。
    // 这一步必须在任何 JNA 相关类被触碰之前执行，否则已经晚了。
    // 用 AppHome 而不是 user.dir —— 后者是「启动时的工作目录」，
    // 从快捷方式启动时可能是 C:\Windows\System32，会让 tmp 目录建不出来。
    val appHome = vault.desktop.AppHome.dir()

    /**
     * 找一个确定可写的临时目录。
     *
     * ### 为什么要三级回退
     *
     * 1. **程序目录旁的 tmp** —— 绿色版/便携版最理想，临时文件跟程序走，
     *    卸载时一起清掉。开发时和现在的便携部署都是这个路径。
     * 2. **%LOCALAPPDATA%\vault-desktop\tmp** —— MSI 装到
     *    `C:\Program Files` 后程序目录是**只读**的（普通用户没写权限），
     *    这时必须换到用户目录。这是安装版的主路径。
     * 3. **系统 %TEMP%** —— 最后兜底。虽然可能受组策略限制，
     *    但总比没有强。
     *
     * 每一级都**真的写一个字节试试**，不看权限位——
     * 权限位在不同 Windows 版本和 UAC 虚拟化下不可靠。
     */
    fun pickWritableTmp(): File? {
        val candidates = listOf(
            File(appHome, "tmp"),
            File(
                System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"),
                "vault-desktop\\tmp",
            ),
            File(System.getProperty("java.io.tmpdir") ?: ".", "vault"),
        )
        for (dir in candidates) {
            val ok = runCatching {
                dir.mkdirs()
                val probe = File(dir, ".w")
                probe.writeBytes(byteArrayOf(0))
                probe.delete()
                true
            }.getOrDefault(false)
            if (ok) return dir
        }
        return null
    }

    val writableTmp = pickWritableTmp()
    if (writableTmp != null) {
        System.setProperty("java.io.tmpdir", writableTmp.absolutePath)
        System.setProperty("jna.tmpdir", writableTmp.absolutePath)
        // jna.nosys=false 让它用自己解压的版本；jna.boot.library.path 指定解压位置
        System.setProperty("jna.boot.library.path", writableTmp.absolutePath)
        println("[vault] 临时目录 = ${writableTmp.absolutePath}")
    } else {
        println("[vault] 警告：找不到可写临时目录，Windows Hello 可能失败")
    }

    mark("tmpdir 探测完成")

    // ---- JNA 预加载（S5 优化：挪到后台线程）----
    //
    // 原来这里是**同步**加载：启动路径上白白多花 ~130ms，
    // 而且这 130ms 花在「让 Windows Hello 以后能用」上——
    // 用户这会儿还没看到窗口，根本用不到 Hello。
    //
    // 现在扔到后台线程。首次点 Hello 时如果还没加载完，
    // WindowsHelloPort 内部会自己再触发一次（Class.forName 幂等），
    // 所以这里纯粹是预热，失败也不影响任何功能。
    //
    // jna.tmpdir 必须在**任何** JNA 类被触碰之前设好——那部分保持同步。
    Thread {
        runCatching {
            Class.forName("com.sun.jna.Native", true, Thread.currentThread().contextClassLoader)
            println("[vault] JNA 本地库已就绪（后台）")
        }.onFailure {
            println("[vault] JNA 预加载失败（不影响密码解锁）：${it.message?.take(150)}")
        }
    }.apply {
        isDaemon = true
        name = "jna-preload"
        start()
    }

    // ---- 选择数据目录 ----
    //
    // 优先 %LOCALAPPDATA%\vault-desktop，但某些受限环境（沙箱、
    // 或者是被策略限制的进程）会拒绝写入用户目录。这时候回退到
    // exe 旁边的 data\ ——那里至少是程序自己所在的位置，一定能写。
    //
    // 顺序体现取舍：用户数据放系统标准位置更规矩，但能写优先于规矩。
    val userDir = File(
        System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"),
        "vault-desktop",
    )

    fun tryWrite(dir: File): Boolean = runCatching {
        dir.mkdirs()
        val probe = File(dir, ".probe")
        probe.writeBytes(byteArrayOf(0))
        probe.delete()
        true
    }.getOrDefault(false)

    val appDir = File(vault.desktop.AppHome.dir(), "data")
    val dataDir = when {
        // 已有库就读它所在的位置，避免换目录后找不到旧库
        File(userDir, "vault.db").isFile -> userDir
        File(appDir, "vault.db").isFile -> appDir
        tryWrite(userDir) -> userDir
        tryWrite(appDir) -> appDir
        else -> userDir   // 都写不了，还是用标准位置，让错误信息更可诊断
    }

    println("[vault] 数据目录 = ${dataDir.absolutePath}")
    mark("数据目录确定完成")

    // ---- 单实例保护 ----
    //
    // 密码库是独占资源：两个窗口同时写同一个 vault.db 会互相覆盖，
    // 表现成各种「拒绝访问」。这里用文件锁挡住第二个实例。
    // 锁目录用程序目录（确定可写），不用 dataDir（可能只读）
    val instanceLock = SingleInstanceLock(File(appHome, "tmp"))
    if (!instanceLock.tryAcquire()) {
        println("[vault] 已经有一个 PassNote 在运行了，这次启动退出。")
        javax.swing.JOptionPane.showMessageDialog(
            null,
            vault.i18n.AppStrings.of(vault.i18n.StringKey.MAIN_ALREADY_RUNNING),
            "PassNote",
            javax.swing.JOptionPane.WARNING_MESSAGE,
        )
        return
    }
    Runtime.getRuntime().addShutdownHook(Thread {
        // 退出时清剪贴板。
        // 场景：用户复制密码 → 关掉程序 → 密码还留在剪贴板里，
        // 后面任何程序都能读。必须在退出前清掉。
        //
        // 这里是**无条件清空**，包括用户后来复制的非密码内容。
        // 取舍：退出时拿不到 ClipboardGuard（它在 Compose 作用域里），
        // 无法判断「还是不是我们放的那份」。清掉用户刚复制的文字是损失，
        // 但比密码残留一整天便宜得多。
        runCatching { Win32Clipboard.clear() }
        instanceLock.release()
    })

    mark("准备进入 application{}")

    // 桌面端设置（主题、锁定时长等），要在 UI 之前创建
    val desktopSettings = DesktopSettings(dataDir)

    application {
        Window(
            onCloseRequest = ::exitApplication,
            title = "PassNote",
            state = rememberWindowState(width = 940.dp, height = 720.dp),
        ) {
            // ---- 主题（D1）----
            //
            // 顺序很关键：
            // 1. 读用户选的主题模式（SYSTEM/LIGHT/DARK）
            // 2. 问系统当前是不是深色
            // 3. 决定用哪套配色
            // 4. 用 CompositionLocalProvider 下发，整棵树都能读到
            //
            // 「问系统」这一步在桌面端稍微麻烦：AWT 没有跨平台的深浅色 API。
            // Windows 上读注册表的 AppsUseLightTheme。
            val themeMode = remember {
                mutableStateOf(
                    vault.ui.ThemeMode.fromName(desktopSettings.themeMode())
                )
            }
            val systemDark = rememberSystemDark()

            val scheme = remember(themeMode.value, systemDark) {
                vault.ui.resolveColors(themeMode.value, systemDark).toComposeScheme()
            }

            // ---- 界面语言（B5）----
            val language = remember {
                mutableStateOf(
                    vault.i18n.Language.fromName(desktopSettings.language())
                )
            }
            val strings = remember(language.value) {
                vault.i18n.stringsFor(language.value)
            }

            // 逻辑层（同步、导入、生物识别）读不到 CompositionLocal，
            // 它们用 AppStrings 这个全局单例。这里跟着界面语言同步一次。
            //
            // 放在 CompositionLocalProvider 之前（同一帧内），
            // 保证界面和逻辑层看到的是同一种语言。
            vault.i18n.AppStrings.set(strings)

            CompositionLocalProvider(
                LocalVaultColors provides scheme,
                LocalStrings provides strings,
                LocalLanguage provides language.value,
            ) {
            MaterialTheme(
                colors = if (scheme.fgBase == Color.White) darkColors(
                    primary = scheme.accent,
                    surface = scheme.surface,
                ) else lightColors(
                    primary = scheme.accent,
                    surface = scheme.surface,
                ),
            ) {
                // ---- 窗口最小尺寸 ----
                //
                // 没有它的话，窗口能被拉到很窄，界面会崩得很难看：
                // 标题「NAS」被挤成一字一行、搜索框断成两行、
                // 一行里的三个按钮跑出可视区。
                //
                // Compose 的 Window() 没有 minimumSize 参数，
                // 但 FrameWindowScope 能拿到底层的 ComposeWindow（继承 java.awt.Window），
                // 直接设 AWT 的 minimumSize 就行。
                LaunchedEffect(Unit) {
                    runCatching {
                        window.minimumSize = java.awt.Dimension(720, 520)
                    }
                    // 窗口图标（任务栏、Alt+Tab、标题栏左上角）。
                    //
                    // 这个图标**必须从 classpath 读**，不能读文件路径：
                    // 装到 Program Files 后程序目录是只读的，
                    // 而且 jpackage 会把 resources 放到别处。
                    // classpath 里的东西由 jpackage 打进 app/ 目录，一定能找到。
                    //
                    // 打包时 jpackage 的 --icon 已经给 exe 设了图标，
                    // 但那是**文件图标**；运行时窗口图标要单独设这一处。
                    runCatching {
                        val stream = object {}.javaClass.classLoader
                            ?.getResourceAsStream("icon.png")
                        if (stream != null) {
                            stream.use {
                                window.iconImage = javax.imageio.ImageIO.read(it)
                            }
                        }
                    }
                }

                // ---- 标题栏同色（D4）----
                //
                // 深色界面上顶一根浅色系统标题栏，视觉上是割裂的。
                // Windows 11 的 DwmSetWindowAttribute 能直接改，
                // 但要等窗口真正创建出来（HWND 有效）才能设。
                //
                // 用 key 绑定 scheme：用户切主题时要跟着变。
                LaunchedEffect(scheme) {
                    // 等窗口出现。maximize 状态或首帧没画时 HWND 可能还没好。
                    kotlinx.coroutines.delay(120)
                    runCatching {
                        TitleBarColor.apply(
                            windowTitle = "PassNote",
                            background = scheme.background.value.toLong().let { (it shr 32).toInt() },
                            foreground = scheme.fgBase.value.toLong().let { (it shr 32).toInt() },
                        )
                    }
                }

                mark("首帧开始渲染")
                VaultApp(
                    dataDir = dataDir,
                    themeMode = themeMode.value,
                    onThemeModeChange = { m ->
                        themeMode.value = m
                        desktopSettings.setThemeMode(m)
                    },
                    language = language.value,
                    onLanguageChange = { l ->
                        language.value = l
                        desktopSettings.setLanguage(l)
                    },
                )
            }
            }
        }
    }
}

/**
 * 读系统当前是不是深色（桌面端）。
 *
 * AWT 没有跨平台的深浅色 API，所以走各平台自己的办法：
 * - Windows：读注册表 `HKCU\...\Themes\Personalize\AppsUseLightTheme`
 * - 其它平台先当作深色（这是本项目的默认主题）
 *
 * 只在启动时读一次。系统主题在程序运行中改变的情况，
 * 用户手动切换就能覆盖——不像手机那样需要实时响应。
 */
@androidx.compose.runtime.Composable
private fun rememberSystemDark(): Boolean = androidx.compose.runtime.remember {
    runCatching {
        // 用 reg query 读注册表——java.util.prefs 读不到 HKCU 的 DWORD，
        // 而且它初始化时会打一条 WindowsPreferences 日志，没必要。
        val proc = ProcessBuilder(
            "reg", "query",
            "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
            "/v", "AppsUseLightTheme",
        ).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().readText()
        proc.waitFor()
        // 输出里形如 "AppsUseLightTheme    REG_DWORD    0x1"
        // 0x1 = 浅色（说明系统不是深色），0x0 = 深色
        val isLight = out.contains("0x1")
        !isLight
    }.getOrDefault(true)   // 读不到就当深色
}

/**
 * 桌面剪贴板（AWT）。
 */
/**
 * Windows 剪贴板实现。
 *
 * ### 关键改动：写入时标记为「不记录」
 *
 * 之前用裸的 `StringSelection`，结果**密码会被 `Win+V` 历史永久保留**。
 * 2026-11-25 实测确认过：剪贴板历史开启状态（`EnableClipboardHistory=1`）下，
 * 复制一次密码，它就躺在系统历史里，重启都还在。
 *
 * 现在优先走 [Win32Clipboard.writeExcluded]——它会同时写入
 * `ExcludeClipboardContentFromMonitorProcessing` 和
 * `CanIncludeInClipboardHistory=0` 两个排除标记，系统就不再记录。
 *
 * 读和清空仍然走 AWT，因为那两个操作没有敏感性问题。
 */
class DesktopClipboard : ClipboardPort {

    private val cb = java.awt.Toolkit.getDefaultToolkit().systemClipboard

    override fun write(text: String) {
        // 优先走 Win32 路径（带排除标记）
        val ok = runCatching { Win32Clipboard.writeExcluded(text) }.getOrDefault(false)
        if (ok) return

        // 退路：Win32 不可用（比如非 Windows 或 API 失败）时落回 AWT。
        // 这时内容会进剪贴板历史——但总比复制不了强。
        // 这个分支在 Windows 上正常不该走到。
        runCatching { cb.setContents(java.awt.datatransfer.StringSelection(text), null) }
    }

    override fun read(): String? =
        runCatching { Win32Clipboard.readText() }.getOrNull()
            ?: runCatching {
                cb.getData(java.awt.datatransfer.DataFlavor.stringFlavor) as? String
            }.getOrNull()

    override fun clear() {
        val ok = runCatching { Win32Clipboard.clear() }.getOrDefault(false)
        if (!ok) {
            runCatching { cb.setContents(java.awt.datatransfer.StringSelection(""), null) }
        }
    }
}

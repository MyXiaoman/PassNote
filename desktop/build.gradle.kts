import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    id("org.jetbrains.compose") version "1.12.2"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.0"
}

kotlin { jvmToolchain(21) }

/**
 * 双端共用的界面组件。
 *
 * 直接把同一个源码目录挂进编译，而不是建独立 Gradle 模块。
 *
 * ### 为什么不建模块
 *
 * 试过 `:ui-shared` 模块，但它在 Android 上会把 CMP 的坐标解析成
 * `animation-core-android:1.12.1`，而那个版本要求 compileSdk 37
 * （项目是 35）。为了让一个 96 行的文件工作去升 compileSdk，
 * 代价远大于收益。
 *
 * 挂目录的好处：源码只有一份（`shared-ui/`），改动双端同时生效，
 * 且用的是各端已有的依赖版本，不会引入版本冲突。
 */
sourceSets {
    main {
        kotlin.srcDir("../shared-ui/src/main/kotlin")
    }
}

repositories {
    mavenCentral()
    google()
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material)
    // 眼睛图标（Icons.Default.Visibility）。
    // core 里只有最基础的几个图标，Visibility 在 extended 包里。
    implementation(compose.materialIconsExtended)
    // 二维码解码的 BufferedImage 支持（core 里只有纯 Java 核心部分）
    implementation("com.google.zxing:javase:3.5.3")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.bouncycastle:bcprov-jdk18on:1.79")
    // 调 Win32 API（DPAPI / CredUI）用
    implementation("net.java.dev.jna:jna:5.14.0")
    implementation("net.java.dev.jna:jna-platform:5.14.0")
}

compose.desktop {
    application {
        mainClass = "vault.desktop.MainKt"

        // jpackage 默认只带一个最小模块集，**不含 java.net.http**。
        // 少了它的症状是运行时报：
        //   NoClassDefFoundError: java/net/http/HttpClient
        // 编译期发现不了，因为开发时用的是完整 JDK。
        //
        // 必须显式列出全部需要的模块。改这个列表要重新打包验证。
        nativeDistributions {
            modules(
                "java.net.http",      // WebDAV 同步
                "java.naming",        // HttpClient 内部依赖
                "java.desktop",       // AWT 剪贴板、Swing 对话框
                "java.logging",
                "jdk.crypto.ec",      // TLS 椭圆曲线套件（HTTPS 必需）
                "jdk.unsupported",    // sun.misc.Unsafe，Compose 依赖
                // 启动打点用了 ManagementFactory.getRuntimeMXBean()。
                // 少了它在打包版里会抛 NoClassDefFoundError——
                // 又是「编译期发现不了、运行时才炸」那类问题。
                "java.management",
            )
            includeAllModules = false

            // ---- 安装包（E1）----
            //
            // 之前只产出 app/ 目录（172MB 的解压文件夹），用户得自己
            // 找 exe、自己建快捷方式。MSI 能像正常软件一样安装/卸载。
            //
            // 注意 targetFormats 是**必需**的：不写的话
            // packageDistributionForCurrentOS 会显示 UP-TO-DATE 却什么都不产出。
            targetFormats(TargetFormat.Msi)

            // Compose 的官方资源机制：这个目录下的 common/ 会打进
            // <安装目录>/resources/，运行时用 compose.application.resources.dir 找。
            //
            // 为什么不用手工拷到 build/compose/tmp/resources：
            // Compose 在准备阶段会**清空重建**那个目录，
            // 拷进去的文件随后就没了（实测 MSI 里 resources/ 是空的）。
            appResourcesRootDir.set(project.layout.projectDirectory.dir("appresources"))

            packageName = "PassNote"
            packageVersion = "1.0.0"

            // 必须和 Signature.VERSION 保持一致，改版本时两处都要改。
            description = "本地加密的密码管理器"
            vendor = "黄小满"

            windows {
                // 安装包图标 / exe 图标 / 快捷方式图标。
                //
                // 这是一个多尺寸 .ico（16/24/32/48/64/128/256），
                // Windows 会按显示位置自动挑合适的那一档：
                //   16 → 任务栏、文件列表
                //   32 → 桌面小图标
                //   256 → 大图标视图、Alt+Tab
                //
                // 小尺寸是**单独画的**（去掉锁梁只留锁体+钥匙孔），
                // 不是把 256 缩下来——后者在 16px 下会糊成一块脏斑点。
                iconFile.set(rootProject.file("build-assets/icons/PassNote.ico"))

                // 菜单里显示的名字
                menuGroup = "密码库"
                // 让用户能选安装目录（默认 Program Files，但公司电脑
                // 常常没权限，允许改到用户目录）
                dirChooser = true
                // 每个用户装一份，不需要管理员权限
                perUserInstall = true
                // 桌面快捷方式
                shortcut = true
                // 安装完自动启动
                // （关掉：用户可能想先看安装结果，不强制弹窗）
                // runAfterInstall = false
            }
        }
    }
}


// 把 PowerShell 脚本一起打进发行目录（含 MSI）
//
// 为什么要挂 prepareAppResources 而不是 createDistributable：
// `packageMsi` 走的是 jpackage 自己的流程，读的是 prepareAppResources
// 准备好的那个目录。只挂 createDistributable 的话，
// app/ 目录里有脚本、MSI 里没有——安装版 Windows Hello 会静默失效。
//
// 同时保留 createDistributable 那个钩子（便携版仍需要）。

// 把 PowerShell 脚本拷进 jpackage 读取的资源目录。
//
// jpackage 从 `build/compose/tmp/resources` 读 app-resources
// （见 packageMsi.args.txt 里的 --app-resources），
// 装完后落在 `<安装目录>/resources/`。
//
// 必须挂在**必然执行**的任务上：prepareAppResources 常常是
// NO-SOURCE / UP-TO-DATE，doFirst 根本不跑，脚本就漏了。
fun copyResourcesTo(destDir: File) {
    val src = file("resources")
    if (!src.isDirectory) return
    destDir.mkdirs()
    src.listFiles()?.forEach { f ->
        if (f.isFile) f.copyTo(File(destDir, f.name), overwrite = true)
    }
    println("COPIED resources -> " + destDir.absolutePath)
}

// 便携版：脚本落在 exe 旁边的 resources/
tasks.matching { it.name == "createDistributable" }.configureEach {
    doLast {
        copyResourcesTo(file("build/compose/binaries/main/app/desktop/resources"))
    }
}

// MSI：把脚本作为**应用文件**塞进 --input 目录。
//
// 为什么不用 --resource-dir：Compose 会在准备阶段清空重建那个目录，
// 手工拷进去的文件随后就没了（实测 MSI 里 resources/ 是空的）。
// 而 --input 目录（tmp/packageMsi/libs）是 jpackage 直接打包的内容，
// 放进去的东西会原样落到安装目录的 app/ 下。
tasks.matching { it.name == "packageMsi" }.configureEach {
    doFirst {
        copyResourcesTo(file("build/compose/tmp/packageMsi/libs"))
    }
}
// ============================================================
// 构建期签名（b74 补，b75 修正）
//
// ### 为什么必须签
//
// 2026-11-30 用户实测：装完 PassNote 后 Windows Defender 报
// 「特洛伊木马，严重」，把 exe 隔离删除了。
//
// 根因是**从来没签过名**：之前的签名全是装完之后手动补的
// （签 `%LOCALAPPDATA%\PassNote\PassNote.exe`），
// 而 MSI 包里那份是 jpackage 现生成的、未签名的。
//
// ### 一个绕不过去的限制（实测确认）
//
// jpackage **一步直接生成 MSI**，中间没有落地的 exe 文件可签。
// 我试过签 `main/app/PassNote/PassNote.exe` 和
// `main-release/app/desktop/desktop.exe`，两者都不是 MSI 里的那份
// （MSI 里的是 460800 字节，jpackage 打包时重新生成的）。
//
// 而 jpackage 本身**不支持任何签名参数**（`jpackage --help` 里
// 只有 `--win-console` / `--win-shortcut` 这些，没有 sign）。
//
// ### 所以能做的只有
//
// 1. **签 MSI 本身**——Windows 安装时会验 MSI 的签名，
//    这能显著降低「安装包被当成恶意软件」的概率。
// 2. 装完的 exe 仍是未签名（jpackage 的限制），
//    想要彻底解决只能换打包方式（比如自己写 WiX 或改用 NSIS）。
//
// ### 怎么启用
//
// 设置环境变量才签，没设置就跳过（不阻断构建）：
//   PASSNOTE_SIGN_PFX     .pfx 文件路径
//   PASSNOTE_SIGN_PASS    .pfx 密码
// ------------------------------------------------------------

val signPfx: String? = System.getenv("PASSNOTE_SIGN_PFX")
val signPass: String? = System.getenv("PASSNOTE_SIGN_PASS")
val signtoolPath = "C:/Program Files (x86)/Windows Kits/10/bin/10.0.26100.0/x64/signtool.exe"

fun signFile(file: File, label: String) {
    if (signPfx.isNullOrBlank() || signPass.isNullOrBlank()) {
        println("SKIP sign $label（未设置 PASSNOTE_SIGN_PFX / PASSNOTE_SIGN_PASS）")
        return
    }
    if (!file.isFile) {
        println("SKIP sign $label（文件不存在：${file.absolutePath}）")
        return
    }

    // 产出的文件是只读的（-r-xr-xr-x），signtool 改不了会报 "Access is denied"
    if (!file.canWrite()) file.setWritable(true)

    // 用 ProcessBuilder 而不是 providers.exec：
    // 后者在非零退出时**直接抛异常**，下面的 exit 检查根本跑不到，
    // 整个构建会挂在这里（实测过一次）。
    val proc = ProcessBuilder(
        signtoolPath, "sign",
        "/f", signPfx, "/p", signPass,
        "/tr", "http://timestamp.digicert.com", "/td", "sha256", "/fd", "sha256",
        file.absolutePath,
    ).redirectErrorStream(true).start()

    val output = proc.inputStream.bufferedReader().readText()
    val exit = proc.waitFor()

    if (exit == 0) {
        println("SIGNED $label -> ${file.name}")
    } else {
        // 签名失败不阻断构建：可能是证书过期、网络不通拿不到时间戳。
        // 但一定要打出来，否则又会变成「以为签了其实没签」。
        println("SIGN FAILED $label（exit $exit）——产物未签名")
        println(output.lines().take(6).joinToString("\n"))
    }
}

tasks.matching { it.name == "packageMsi" }.configureEach {
    doLast {
        // 只签 MSI。exe 签不了（jpackage 一步到位，没有落地文件），
        // 详见上面那段说明。
        signFile(
            file("build/compose/binaries/main/msi/PassNote-1.0.0.msi"),
            "PassNote-1.0.0.msi",
        )
    }
}

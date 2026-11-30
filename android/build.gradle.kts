plugins {
    id("com.android.application")
    kotlin("android")
    kotlin("plugin.serialization")
    kotlin("plugin.compose")
}

android {
    namespace = "vault.android"
    compileSdk = 35

    sourceSets["main"].java.srcDir("../shared-ui/src/main/kotlin")

    defaultConfig {
        // 包名改成 PassNote（用户要求）。
        // namespace 保持 vault.android 不动——它只决定 R/BuildConfig 的包名，
        // 改了要动所有 import，而用户看到的是 applicationId。
        applicationId = "com.passnote.android"
        minSdk = 31
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    /**
     * 发布签名。
     *
     * ### 为什么必须有自己的 keystore
     *
     * 现在用的是 debug 证书（`CN=Android Debug`）。它有三个致命问题：
     *
     * 1. **不能上架**任何应用商店
     * 2. **换电脑 / 重装 SDK 后 key 会变** → 用户无法覆盖安装，
     *    必须先卸载；而卸载会删掉 `/data/data/.../files/vault.db`
     * 3. 显示「未知发布者」
     *
     * ### 密码从哪来
     *
     * 从环境变量读，**绝不写进仓库**：
     *
     * ```
     * VAULT_KEYSTORE        keystore 文件路径（默认在 ~/.passnote-keys/）
     * VAULT_KEYSTORE_PASS   keystore 密码
     * VAULT_KEY_PASS        密钥密码（PKCS12 里和 store 密码相同）
     * ```
     *
     * ### ⚠️ keystore 丢了等于用户数据全丢
     *
     * 同一应用的所有版本必须用同一个证书签名。keystore 丢了：
     * - 无法给已安装用户推送更新
     * - 用户必须卸载重装 → **本地 vault.db 被删**
     * - 没同步过的话所有密码全没了
     *
     * **所以 keystore 的备份等级 = 主密码的备份等级。**
     */
    signingConfigs {
        create("release") {
            val ksPath = System.getenv("VAULT_KEYSTORE")
                ?: "${System.getProperty("user.home")}/.passnote-keys/passnote-release.jks"
            storeFile = file(ksPath)
            storePassword = System.getenv("VAULT_KEYSTORE_PASS") ?: ""
            keyAlias = System.getenv("VAULT_KEY_ALIAS") ?: "passnote"
            keyPassword = System.getenv("VAULT_KEY_PASS") ?: ""
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            // 只有 keystore 存在时才绑签名配置，
            // 否则没有密钥的机器上连 `assembleRelease` 都会失败，
            // 而它本可以打出一个未签名的包来做其他验证。
            val ks = System.getenv("VAULT_KEYSTORE")
                ?: "${System.getProperty("user.home")}/.passnote-keys/passnote-release.jks"
            if (file(ks).isFile) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = false
        }
    }

    packaging {
        resources.excludes += setOf(
            "META-INF/AL2.0", "META-INF/LGPL2.1",
            "META-INF/*.kotlin_module", "META-INF/DEPENDENCIES",
        )
    }
}

dependencies {
    implementation(project(":core"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.bouncycastle:bcprov-jdk18on:1.79")

    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    // 眼睛图标（Icons.Filled.Visibility）
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.biometric:biometric:1.1.0")

    // 强制把 fragment 升到新版。
    //
    // ### 为什么必须这么做
    //
    // `biometric:1.1.0` 依赖 **fragment 1.2.5**（2020 年的版本），
    // 而 `activity-compose:1.9.3` 用的是新的 ActivityResult API。
    //
    // 老版 `FragmentActivity.checkForValidRequestCode` 会检查 requestCode
    // 的低 16 位，而新 ActivityResultRegistry 生成的是随机大整数——
    // 一调用 `launcher.launch()` 就抛：
    //
    //   IllegalArgumentException: Can only use lower 16 bits for requestCode
    //
    // 症状就是「扫码秒闪退、也不弹权限框」：崩在 launch() 那一刻，
    // 权限请求根本没发出去。
    //
    // fragment 1.8.x 的 checkForValidRequestCode 已放宽（支持新的
    // 大整数 requestCode），且对 biometric 1.1.0 向后兼容。
    implementation("androidx.fragment:fragment:1.8.5")
    // WebDAV 需要 LOCK/UNLOCK/MOVE/PROPFIND 等非标准 HTTP 方法，
    // HttpURLConnection 的 requestMethod 只允许标准方法，会抛
    //   Expected one of [OPTIONS, GET, HEAD, POST, PUT, DELETE, ...] but was LOCK
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // 扫码（B3）：CameraX 负责取帧，ZXing（在 core 里）负责解码。
    // 用 CameraX 而不是 Camera2：Camera2 要自己管生命周期和状态机，
    // 为了「扫个二维码」写那套东西不值得。
    implementation("androidx.camera:camera-core:1.4.1")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")
    implementation("androidx.core:core-ktx:1.15.0")
}

// 强制 fragment 用新版（见上面依赖处的说明）。
// 光加 implementation 不够：biometric 会把它拉回 1.2.5。
configurations.all {
    resolutionStrategy {
        force("androidx.fragment:fragment:1.8.5")
        force("androidx.fragment:fragment-ktx:1.8.5")
    }
}


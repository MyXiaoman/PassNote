plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    // 密码学原语：不自己实现任何算法
    implementation("org.bouncycastle:bcprov-jdk18on:1.79")
    // 序列化：注意调用顺序永远是「先序列化、再加密」，明文绝不落盘
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    // 二维码解码（B3 扫码添加 OTP）。
    // 用 ZXing 的 core 而不是 ML Kit：core 是纯 Java、零 Android 依赖，
    // 两端能共用同一套解码逻辑，也不会让 APK 多背一个 Play Services。
    implementation("com.google.zxing:core:3.5.3")

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    // 只在测试里用：生成自签证书做真实 TLS 握手测试（P6）。
    // 不放进 implementation，生产包里不该有证书构造代码。
    testImplementation("org.bouncycastle:bcpkix-jdk18on:1.79")
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
    }
}

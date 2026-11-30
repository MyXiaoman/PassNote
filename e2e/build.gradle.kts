plugins {
    kotlin("jvm")
    application
}

kotlin { jvmToolchain(21) }

dependencies {
    implementation(project(":core"))
    implementation(project(":desktop"))
    implementation("org.bouncycastle:bcprov-jdk18on:1.79")
    implementation("net.java.dev.jna:jna:5.14.0")
    implementation("net.java.dev.jna:jna-platform:5.14.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
}

sourceSets {
    main {
        kotlin.srcDirs(".")
    }
}

application {
    // 默认跑哪个由 -Pmain 指定
    mainClass.set(project.findProperty("main")?.toString() ?: "E2ETestKt")
}

import java.util.Properties
import java.io.File

// ============================================================
// shell-core —— 非界面共享层（M2）
//
// 形态与边界由规格 §5.4 的 R1–R8 定义，本文件只落实 R1（形态）与 R2（依赖白名单）：
//   R1  com.android.library + Kotlin Android + serialization；minSdk 21 / compileSdk 36 /
//       Java 17；buildConfig = false；**不带任何 res**（文案是 Kotlin 常量，布局与
//       drawable 属于 View 侧）。
//   R2  依赖白名单：kotlinx-serialization-json、kotlinx-coroutines-android、retrofit(+转换器)、
//       okhttp(+logging-interceptor)、zxing core、androidx.security:security-crypto、
//       androidx.lifecycle:lifecycle-viewmodel-ktx，以及单测依赖。
//       **禁止任何 project(...) 依赖**；禁止 appcompat / fragment / recyclerview / material /
//       coordinatorlayout / media3 / viewpager2 / coil。
//   R3  反向：core 不得 import 壳层任何东西（android.view./android.widget./androidx.media3./
//       com.jerocine.player./com.jerocine.tv./com.jerocine.app. 等），由 ModuleBoundaryTest 守。
//
// 版本号沿用 :tvshell 的同源取法（scripts/android-versions.properties 或 -P 覆盖）。
// ============================================================

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

fun findRepoFile(relative: String): File? {
    var dir: File? = rootProject.projectDir
    var depth = 0
    while (dir != null && depth < 5) {
        val candidate = File(dir, relative)
        if (candidate.exists()) return candidate
        dir = dir.parentFile
        depth++
    }
    return null
}

val jcVersionsFile = findRepoFile("scripts/android-versions.properties")
    ?: throw GradleException("找不到 scripts/android-versions.properties, 无法确定依赖版本")
val jcVersions = Properties().apply { jcVersionsFile.inputStream().use { load(it) } }

android {
    namespace = "com.jerocine.shell"

    // 与 :app / :tvshell / :player-core 对齐到 36（androidx.core 1.17.0 要求 compileSdk>=36）。
    compileSdk = 36

    defaultConfig {
        minSdk = 21          // 覆盖坚果 Nano (Android 6.0 / API 23)
        // library：无 applicationId / versionCode / versionName / targetSdk
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // 与 player-core / tvshell 同口径：不依赖 desugaring —— core 里只准用 API 1 的写法，
        // 由 player-core 的 Api24MethodGuardTest（已把 shell-core 纳入扫描）守住。
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        buildConfig = false
    }

    lint {
        // 同 player-core / tvshell：minSdk 21 下 API 误用一律断包。
        error.add("NewApi")
        // core 无资源、无 XML 布局，禁用与之无关的检查以免噪声。
        disable.add("MissingTranslation")
        checkDependencies = false
    }
}

dependencies {
    // ---- R2 白名单（版本与 :tvshell 现用一致，均已在本机 Gradle 缓存中）----
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // data 层: Retrofit + kotlinx-serialization 转换器 + OkHttp（版本同 :tvshell）
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-kotlinx-serialization:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")
    // platform 包：加密 prefs（D5：androidx.security. 只准出现在 platform 包）
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    // platform 包：Qr 用 zxing
    implementation("com.google.zxing:core:3.5.3")
    // vm 层：ViewModel / viewModelScope（D10 宽 core 允许 ViewModel）
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")

    // ---- 单测 ----
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
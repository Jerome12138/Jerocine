import java.util.Properties
import java.io.File

plugins {
    // 由 com.android.application 改为 library：合并后它是 :app(宿主) 的子模块
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// ⚠️ 合并后 rootProject 是顶层 android/ 工程的根。与 player-core 相同：
//    向上查找仓库根（5 层内）定位 scripts/android-versions.properties。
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
    ?: throw GradleException("找不到 scripts/android-versions.properties, 无法确定版本号")
val jcVersions = Properties().apply { jcVersionsFile.inputStream().use { load(it) } }
fun jcVersion(key: String, prop: String): String =
    (project.findProperty(prop) as String?) ?: jcVersions.getProperty(key)
        ?: throw GradleException("读不到版本号, 请检查 $jcVersionsFile 里的 $key")

android {
    namespace = "com.jerocine.tv"

    // 与宿主 :app 对齐到 36：宿主依赖 androidx.core:core:1.17.0(要求 compileSdk>=36)，
    // 库若仍用 35 会报 "requires ... compile against version 36 or later"。
    compileSdk = 36

    defaultConfig {
        minSdk = 21          // 覆盖坚果 Nano (Android 6.0 / API 23)
        // library 无 applicationId / versionCode / versionName；targetSdk 对库无意义，删掉。

        // M2 Task 16（2026-12-05）：原四个 buildConfigField（API_BASE_URL / WEB_BASE_URL /
        // VERSION_NAME / VERSION_CODE）已删 —— 全仓 src（含测试）零使用方；
        // 其真实消费全在 :app（JerocineBridge / UpdateChecker 读的是宿主自己的 BuildConfig，
        // 由 :app 的 versionName/versionCode 自动生成）。tvshell 作为 library 不再复制一份，
        // 否则会与真实 APK 版本脱节（R6 口径：运行期以 PackageManager 读到的已安装包版本为准）。
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // core library desugaring: minSdk 21 上补齐 Java 8 API 白名单。
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        buildConfig = true
    }

    testOptions {
        unitTests {
            // Robolectric 要读真实 res（layout/dimen），否则 inflate 会拿不到我们的布局。
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    implementation(project(":player-core"))
    // M2 Task 13: 三个纯类已下沉到 shell-core
    implementation(project(":shell-core"))

    // core library desugaring 运行时（与 player-core 同源版本）
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:${jcVersions.getProperty("dep.desugarJdkLibsVersion")}")

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.fragment:fragment-ktx:1.8.9")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")

    // Coil 加载海报图
    implementation("io.coil-kt:coil:2.7.0")

    // 二维码生成（登录扫码）
    implementation("com.google.zxing:core:3.5.3")

    // token 加密存储
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    // Media3 / ExoPlayer 由 :player-core 以 api 传递，这里不重复声明。
    // ⚠️ IJKPlayer 三件套已删除（死依赖，见执行手册 §1）。

    // 网络：Retrofit + kotlinx-serialization
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-kotlinx-serialization:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")

    // 单测
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")

    // Robolectric：JVM 内真实 measure/layout（几何断言层）
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.6.1")

    // Roborazzi：在 Robolectric 之上把 View 真渲染成 PNG（像素层截图）
    // 版本与上面 Robolectric 4.18.1 配套；1.81.0 的 kotlin-stdlib 是 2.0.21，与本工程一致。
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.30.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-core:1.30.0")
}

// Android Lint 守卫(同 player-core): NewApi 提为 fatal, 出包时强制拦 API 误用。
// 本模块只跑在低配老设备(EntryRouter 路由), API 兼容性是硬要求。
android {
    lint {
        error.add("NewApi")
        // androidx @RestrictTo 误报: NativeShellActivity 覆写 dispatchKeyEvent 调 super 是
        // 标准 Activity 模式, androidx.core 把 ComponentActivity#dispatchKeyEvent 标了
        // @RestrictTo(LIBRARY_GROUP) —— 不是 API 兼容性问题, 显式豁免。
        disable.add("RestrictedApi")
    }
}

// Roborazzi 截图任务（recordRoborazziDebug / verifyRoborazziDebug）
apply(plugin = "io.github.takahirom.roborazzi")

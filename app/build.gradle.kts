plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "io.wren.ministream"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.wren.ministream"
        minSdk = 23
        targetSdk = 35
        versionCode = 23
        versionName = "0.9.5"
    }

    buildTypes {
        release {
            // v0.9.0 起开启 R8：dex 从 28MB（未压缩）压到几 MB，资源也一起裁掉
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    // AGP 8.7.3 的 lint 与 Kotlin 2.0.21 UAST 不兼容，会在 release 构建时崩溃。
    // lint 只是静态检查，不影响 APK 功能，这里关闭以免阻塞出包。
    lint {
        checkReleaseBuilds = false
        disable += "NullSafeMutableLiveData"
    }
}

dependencies {
    // 本地源码模块：Media3 FFmpeg 扩展（MP2 等音轨软解）
    implementation(project(":decoder-ffmpeg"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.material3)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.exoplayer.dash)
    implementation(libs.media3.ui)
    implementation(libs.media3.common)

    implementation(libs.nanohttpd)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
}

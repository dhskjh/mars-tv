// Media3 FFmpeg 扩展（本地源码模块）。
//
// 上游 androidx/media 不发布 media3-decoder-ffmpeg 的 AAR，必须自己编译 FFmpeg 再打包。
// 这里的 Java 源码取自 androidx/media 1.5.1 的 libraries/decoder_ffmpeg，
// 唯一改动是 FfmpegLibrary.getCodecName：把 audio/mpeg-L2 映射到 mp2 解码器
// （上游映射成 mp3，而 FFmpeg 的 mp3 解码器只吃 Layer III，广电组播的 Layer II 会一直无声）。
//
// 原生库（libffmpegJNI.so）由 scripts/build_ffmpeg.sh 预编译后放进
// app/src/main/jniLibs/<abi>/，所以本模块不做 externalNativeBuild。
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "androidx.media3.decoder.ffmpeg"
    compileSdk = 35

    defaultConfig {
        minSdk = 23
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.decoder)
    implementation(libs.media3.common)
    implementation("androidx.annotation:annotation:1.9.1")
    compileOnly("org.checkerframework:checker-qual:3.48.3")
}

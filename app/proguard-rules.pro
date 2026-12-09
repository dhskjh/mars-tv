# v0.9.0 起 release 构建开启了 R8（minify + 资源裁剪），这里是必须保留的部分。

-keepattributes *Annotation*, InnerClasses, Signature

# 配置是 kotlinx.serialization 的 @Serializable 数据类：字段名要原样保留，
# 否则老版本写进 SharedPreferences 的 JSON 读回来会全部变成默认值。
-keepclassmembers class io.wren.ministream.model.** { *; }
# 升级检查返回的 JSON 也用 @Serializable
-keepclassmembers class io.wren.ministream.data.UpdateInfo { *; }
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# FFmpeg 扩展：native 方法名不能被混淆，且有一个方法由 JNI 反射回调
-keepclasseswithmembernames class * {
    native <methods>;
}
-keep, includedescriptorclasses class androidx.media3.decoder.ffmpeg.FfmpegAudioDecoder {
  private java.nio.ByteBuffer growOutputBuffer(androidx.media3.decoder.SimpleDecoderOutputBuffer, int);
}

# NanoHTTPD 的路由靠方法名匹配（serve / handleAdd 等），别被裁掉
-keep class fi.iki.elonen.NanoHTTPD { *; }
-keep class io.wren.ministream.pairing.** { *; }

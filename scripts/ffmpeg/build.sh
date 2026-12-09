#!/usr/bin/env bash
#
# 编译 Media3 FFmpeg 扩展的原生库（libffmpegJNI.so）。
#
# 用法：
#   bash scripts/ffmpeg/build.sh <ffmpeg 源码目录> [ABI...]
#
# 环境变量：
#   ANDROID_HOME  Android SDK 根目录（默认 $HOME/Android/Sdk）
#   NDK_VERSION   NDK 版本（默认 26.1.10909125）
#   API_LEVEL     Android API 级别（默认 21，不能超过 app 的 minSdk）
#   DECODERS      空格分隔的 FFmpeg 解码器（默认 mp1 mp2 mp3 aac flac vorbis opus）
#
# 产物：app/src/main/jniLibs/<ABI>/libffmpegJNI.so
#
# Windows 下的三个坑（都已在脚本里处理）：
#   1. TMPDIR 必须是 MSYS 路径。默认的 C:\Users\...\Temp 会被 configure 的
#      「sanity test」判定成不可执行，直接失败。
#   2. 不要把 NDK 的 prebuilt/windows-x86_64/bin 放进 PATH：里面有 cmp.exe / echo.exe，
#      会顶掉 Git Bash 的同名工具，configure 结尾会刷一串 "ERROR: can't open file"。
#      make.exe 用绝对路径调用即可。
#   3. 头文件目录不能直接用 FFmpeg 源码根：根目录下有个叫 version 的文本文件（内容 6.0），
#      会把 libc++ 的 #include <version> 抢走。这里单独拼一个只含 libav*/ + config.h 的目录。
#
# FFmpeg 用 --disable-everything 裁剪，只保留列出的解码器 + swresample。
set -euo pipefail

FFMPEG_SRC_ARG="${1:?需要 ffmpeg 源码目录}"
shift
ABIS=("$@")
[ ${#ABIS[@]} -eq 0 ] && ABIS=(armeabi-v7a arm64-v8a)

ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
NDK_VERSION="${NDK_VERSION:-26.1.10909125}"
API_LEVEL="${API_LEVEL:-21}"
DECODERS="${DECODERS:-mp1 mp2 mp3 aac flac vorbis opus}"

NDK="$ANDROID_HOME/ndk/$NDK_VERSION"
CMAKE_BIN="$ANDROID_HOME/cmake/3.22.1/bin"
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin"
MAKE_BIN="$NDK/prebuilt/windows-x86_64/bin/make.exe"
NINJA_BIN="$CMAKE_BIN/ninja.exe"

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT="$(cd "$HERE/../.." && pwd)"
FFMPEG_SRC="$(cd "$FFMPEG_SRC_ARG" && pwd)"

for f in "$TOOLCHAIN/clang.exe" "$MAKE_BIN" "$NINJA_BIN" "$CMAKE_BIN/cmake.exe"; do
  [ -e "$f" ] || { echo "缺少工具：$f" >&2; exit 1; }
done
[ -x "$FFMPEG_SRC/configure" ] || { echo "不是 ffmpeg 源码目录：$FFMPEG_SRC" >&2; exit 1; }

# make.exe 是 Windows 原生程序，指到 Git Bash 的 sh，否则退回 cmd.exe
SH_WIN="$(cygpath -m "$(command -v sh)")"
export TMPDIR=/tmp

COMMON_OPTIONS="
    --target-os=android
    --enable-static
    --disable-shared
    --disable-doc
    --disable-programs
    --disable-everything
    --disable-avdevice
    --disable-avformat
    --disable-swscale
    --disable-postproc
    --disable-avfilter
    --disable-symver
    --enable-swresample
    --extra-ldexeflags=-pie
    --disable-v4l2-m2m
    --disable-vulkan
"
for d in $DECODERS; do
  COMMON_OPTIONS="$COMMON_OPTIONS --enable-decoder=$d"
done

abi_flags() {
  case "$1" in
    armeabi-v7a)
      echo "--arch=arm --cpu=armv7-a --libdir=android-libs/armeabi-v7a --cross-prefix=$TOOLCHAIN/armv7a-linux-androideabi${API_LEVEL}- --extra-cflags=-march=armv7-a --extra-ldflags=-Wl,--fix-cortex-a8" ;;
    arm64-v8a)
      echo "--arch=aarch64 --cpu=armv8-a --libdir=android-libs/arm64-v8a --cross-prefix=$TOOLCHAIN/aarch64-linux-android${API_LEVEL}-" ;;
    x86)
      echo "--arch=x86 --cpu=i686 --libdir=android-libs/x86 --cross-prefix=$TOOLCHAIN/i686-linux-android${API_LEVEL}- --disable-asm" ;;
    x86_64)
      echo "--arch=x86_64 --cpu=x86-64 --libdir=android-libs/x86_64 --cross-prefix=$TOOLCHAIN/x86_64-linux-android${API_LEVEL}- --disable-asm" ;;
    *) echo "未知 ABI：$1" >&2; exit 1 ;;
  esac
}

# ---- 1. 编译 FFmpeg 静态库 ----
cd "$FFMPEG_SRC"
for abi in "${ABIS[@]}"; do
  if [ -f "android-libs/$abi/libavcodec.a" ]; then
    echo "=== FFmpeg → $abi 已存在，跳过 ==="
    continue
  fi
  echo "=== FFmpeg → $abi ==="
  ./configure $(abi_flags "$abi") \
      --nm="$TOOLCHAIN/llvm-nm" \
      --ar="$TOOLCHAIN/llvm-ar" \
      --ranlib="$TOOLCHAIN/llvm-ranlib" \
      --strip="$TOOLCHAIN/llvm-strip" \
      $COMMON_OPTIONS
  "$MAKE_BIN" -j"$(nproc)" SHELL="$SH_WIN"
  "$MAKE_BIN" install-libs SHELL="$SH_WIN"
  "$MAKE_BIN" clean SHELL="$SH_WIN"
done

# ---- 2. 编译 JNI 壳，链上静态库 ----
WORK="$FFMPEG_SRC/../jni-work"
INC="$WORK/ffmpeg-inc"
mkdir -p "$WORK" "$INC"
cp "$HERE/CMakeLists.txt" "$HERE/ffmpeg_jni.cc" "$WORK/"
# CMakeLists 用 ${CMAKE_CURRENT_SOURCE_DIR}/ffmpeg 找 android-libs，用目录联接指过去
if [ ! -e "$WORK/ffmpeg" ]; then
  cmd.exe //c mklink //J "$(cygpath -w "$WORK/ffmpeg")" "$(cygpath -w "$FFMPEG_SRC")" >/dev/null
fi
# 头文件目录：只放 libav*/ 和 config.h，避开根目录的 version 文件
for d in libavcodec libavutil libswresample; do
  [ -e "$INC/$d" ] || cmd.exe //c mklink //J "$(cygpath -w "$INC/$d")" "$(cygpath -w "$FFMPEG_SRC/$d")" >/dev/null
done
cp "$FFMPEG_SRC/config.h" "$FFMPEG_SRC/config_components.h" "$INC/"

for abi in "${ABIS[@]}"; do
  echo "=== libffmpegJNI → $abi ==="
  build="$WORK/build-$abi"
  rm -rf "$build"
  "$CMAKE_BIN/cmake.exe" -S "$(cygpath -m "$WORK")" -B "$(cygpath -m "$build")" -G Ninja \
      -DCMAKE_MAKE_PROGRAM="$(cygpath -m "$NINJA_BIN")" \
      -DCMAKE_TOOLCHAIN_FILE="$(cygpath -m "$NDK/build/cmake/android.toolchain.cmake")" \
      -DANDROID_NDK="$(cygpath -m "$NDK")" \
      -DANDROID_ABI="$abi" \
      -DANDROID_PLATFORM="android-$API_LEVEL" \
      -DCMAKE_BUILD_TYPE=Release
  "$CMAKE_BIN/cmake.exe" --build "$(cygpath -m "$build")"
  out="$PROJECT/app/src/main/jniLibs/$abi"
  mkdir -p "$out"
  cp "$build/libffmpegJNI.so" "$out/"
  ls -la "$out/libffmpegJNI.so"
done

echo "完成：$PROJECT/app/src/main/jniLibs"

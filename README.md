# MARS TV

一个从零自研的 Android TV / IPTV 播放器。面向机顶盒与大屏设备，主打**本地组播 + 硬件解码优先 + 流畅换台**。

用 Kotlin + Jetpack Compose + Media3 ExoPlayer 编写，支持 M3U 播放列表、XMLTV 电子节目单、FCC 快速切台、EPG 融合选台浮层、局域网配对推送、配置备份恢复等。

> 前身是 MiniStream，v0.9 起更名为 MARS TV。代码全部原创编写，未复用任何第三方 TV 项目的代码或品牌素材。

## 下载安装

不想自己编译的话，直接到 [Releases](https://github.com/dhskjh/mars-tv/releases) 下载最新版的 `MARS-TV-v*.apk`，传到机顶盒/电视上安装即可（Android 5.0+）。Release 里的 APK 都是**已签名**的正式包，可以覆盖安装升级。

> 每次打 `v*` tag，GitHub Actions 会自动构建、签名并发布到 Releases；签名私钥只存在仓库 Secrets 中，不会出现在源码里。

---

## 功能特性

### 播放
- **M3U 播放列表**：支持 `#EXTINF` / `#EXTGRP` / `tvg-id` / `tvg-logo` / `group-title`，同名频道自动合并多线路
- **本地组播**：`udp://239.x.x.x:port` 直接入组收包，自动识别并剥离 RTP 封装头；支持 SSM `?src=`
- **三档解码模式**：自动（硬解优先，可回落）/ 纯系统硬解 / 纯软解
- **音频软解**：内置 Media3 FFmpeg 扩展，解决广电组播常见的 MP1/MP2 音轨无声问题
- **换台定格**：新画面出现前保留上一帧，避免黑屏
- **起播提速**：预连接预热下一个频道、降低缓冲阈值、FCC 快速切台协议

### 界面
- 全屏播放 + OSD（频道名、画质标签、频道号、时间、实时网速，6 秒自动隐藏）
- 选台浮层三栏：栏目 / 频道 / 节目单，节目单跟随频道光标
- EPG 节目单：流式解析 XMLTV（支持 gzip），智能匹配频道，显示已播/正在播出/稍后与进度条
- 数字键选台、长按收藏、遥控器全键盘操作
- 冷启动占位图，启动/加载/失败不黑屏
- **多画面同看**：1 / 2 / 四宫格，每格独立播放器，方向键切格、确认键单独换台
- **画中画**：按 HOME 切后台时小窗继续播放（Android 8+，设置里可开关）
- **开机自启**：开机广播后自动打开（视系统策略，设置里可开关）

### 数据与配置
- 收藏 / 观看历史 / 线路记忆（SharedPreferences）
- 三级请求头规则（频道 > 列表 > 全局）
- 配置整体备份与恢复（序列化到 JSON 文件，支持自定义本地备份目录）
- **局域网配对**：浏览器打开电视显示的二维码/地址，即可推送直播源、节目单、备份恢复
- **应用内升级**：设置 → 关于 → 检查更新，直连本仓库 GitHub Releases，发现新版本可下载安装

---

## 性能与设计亮点

### 起播为什么快
IPTV 组播换台的等待主要来自两处：IGMP 入组，以及等组播里下一个关键帧（可能几秒才来一个）。MARS TV 从三个方向压缩这段等待：

- **FCC 快速切台**：按下换台键的同时向运营商 FCC 服务器发 RTCP Feedback 请求，服务器立即用**单播**下发一个含关键帧的码流，首帧到齐后无缝切回组播；支持服务器重定向、NAT 打洞，服务器不可达时自动降级为纯组播，不会卡住换台。
- **预连接预热**：不依赖 FCC 时，提前为「下一个很可能切到的频道」入组，把含关键帧的前几包缓存起来；切台时直接拿缓存喂解码器，等于「按下即连」。只预热一个频道、收够关键帧就停，预热失败不影响正常播放。
- **起播缓冲阈值 150ms**：实时组播攒缓冲没有意义，把 `bufferForPlayback` 从常见的 1500ms 降到 150ms，实测首帧从 1 秒以上压到几百毫秒量级。

配套轻量 TS 关键帧扫描（PAT → PMT → IDR，兼容 H.264 / HEVC），只定位时间点、不做完整 PES 解析，开销极低。

### 起播耗时可观测
内置起播指标拆解：**首字节 → 关键帧 → 解码就绪 → 首帧**（以及 FCC 单播包数），在 OSD / 日志中显示。没测到的项显示 `-`，不把「没测到」当成 0 毫秒，便于定位瓶颈到底卡在哪一段。

### 换台不黑屏
新频道首帧渲染前用 FrameFreezer 保留上一帧画面，避免切台闪烁黑屏（4K HEVC 硬件叠加层读回黑帧有兜底处理）。

### 遥控操作跟手
选台浮层与设置列表直接定位、不做逐行滚动动画，设置行列表缓存复用；方向键连续移动不卡顿，适合遥控器长按快速浏览。

### 解码兼容
硬解优先、可按设备切换纯硬解 / 纯软解 / 自动；内置 FFmpeg 音频软解，解决广电组播常见 MP1 / MP2 音轨无声问题。

---

## 构建

需要 Android SDK 35 + build-tools 35.0.0 + JDK 17 + Gradle 8.9。

```bash
export ANDROID_HOME=/path/to/android-sdk
export ANDROID_SDK_ROOT=$ANDROID_HOME

gradle assembleRelease --no-daemon
```

产物在 `app/build/outputs/apk/release/app-release-unsigned.apk`（未签名）。签名后即可安装：

```bash
apksigner sign --ks my.keystore --out mars-tv-signed.apk app-release-unsigned.apk
```

`jniLibs/` 里已包含预编译的 FFmpeg JNI 库（arm64-v8a / armeabi-v7a），开箱即可构建出带音频软解的完整 APK。

GitHub Actions（`.github/workflows/build-apk.yml`）在 push / PR / tag 时自动构建并上传 APK 构建产物。

### 自行编译 FFmpeg 原生库（可选）

仓库自带的 `libffmpegJNI.so` 由 `scripts/ffmpeg/build.sh` 编译，脚本在 Windows（MSYS/Git Bash）环境下使用。若需为其他 ABI 或自行定制解码器编译：

```bash
export ANDROID_HOME=/path/to/android-sdk
bash scripts/ffmpeg/build.sh /path/to/ffmpeg-6.0 arm64-v8a armeabi-v7a
```

脚本用 `--disable-everything` 裁剪，只保留 `mp1 mp2 mp3 aac flac vorbis opus` 解码器与 swresample。详见脚本内注释。

---

## 使用

1. 首次进入，按**菜单键**打开设置，填入 M3U 播放列表地址（或整段粘贴 `#EXTM3U...` 文本）；也支持本地文件 `file:///sdcard/...`
2. 节目单：填入 XMLTV 地址（支持 `.xml` / `.gz`），支持列表头部的 `x-tvg-url` 自动发现
3. 打开配对服务，手机/电脑连同一局域网，扫描屏幕二维码或浏览器访问显示的地址，即可远程推送源
4. 遥控器选台：上下键换台，确认/返回键开选台浮层，菜单键进设置，数字键直接跳台

> 组播播放通常需要光猫/路由器开启 IGMP 透传，并按运营商网络配置 VLAN。本应用只负责"拿到组播流并解码"这一段。

---

## 已知限制

- 回看 / 时移未实现，EPG 仅显示节目预告
- 4K HEVC 画面走硬件叠加层时，换台定格可能读回黑帧（已做兜底处理）
- 部分低性能盒子用软解会卡顿，建议用硬解模式
- 触摸点击偶发不灵，TV 端以遥控器操作为主

---

## 技术栈

Kotlin · Jetpack Compose · Media3 ExoPlayer · MediaCodec · FFmpeg (LGPL) · NanoHTTPD · kotlinx.serialization

---

## 许可证

本项目采用 [MIT License](LICENSE)。

第三方组件：
- Media3 ExoPlayer — Apache-2.0
- NanoHTTPD — BSD-2-Clause
- kotlinx.serialization — Apache-2.0
- FFmpeg 音频解码扩展 — **LGPL v2.1+**；其原生库 `libffmpegJNI.so` 随仓库提供，源码与构建脚本见 `scripts/ffmpeg/`。如你重新分发含该库的 APK，需遵守 LGPL 关于动态库替换与源码可得性的要求。

M3U / XMLTV 中的频道内容版权归各自内容方所有；本项目只提供播放能力，不内置任何频道或节目数据。

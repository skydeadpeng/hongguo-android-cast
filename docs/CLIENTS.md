# 红果短剧客户端总览（全平台下载与安装指南）

红果短剧（Hongguo Drama / 红果免费短剧）的多平台第三方客户端合集：手机、电视、电脑都能看。本项目是独立开源客户端，非官方出品；播放、下载、收藏与进度同步能力与官方接口一致。

## 已发布客户端

| 平台 | 版本线 | 下载 | 一句话说明 |
| --- | --- | --- | --- |
| Android 手机 | 0.13.x（当前 `0.13.38`） | [Releases](https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.13.38) `Hongguo-0.13.38-phone-*.apk` | Android 8.0+；红果短剧（Media3 1.8.0 流畅解码管线/红果原生直投/热搜实时联想/趋势雷达/批量下载/小窗连播/无 Surface 息屏听剧）、29 省纯单播每日更新 IPTV（EPG/回看/DRM/原画投屏）、TVBox（设置直配接口/WebDAV 云盘 4K 直连/五大网盘扫码/弹幕/双模式投屏）、25 源热更新与 WebDAV 自动双向同步 |
| Android TV / 盒子（WebView） | 0.13.x（当前 `0.13.38`） | [Releases](https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.13.38) `Hongguo-0.13.38-tv-*.apk` | Android 8.0+；Media3 1.8.0 流畅解码管线、内置 DLNA DMR 与红果直投接收端、横竖屏画面旋转、热搜实时联想、开机直进直播（长辈模式）、IPTV EPG/回看/DRM/台标兜底、TVBox（设置直配接口/WebDAV 云盘直连）、25 源热更新与 WebDAV 自动双向同步 |
| Android 原生 TV（无 WebView 全功能） | 0.1.x（当前 `0.1.62`） | [Releases](https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.1.62) `HongguoNative-0.1.62-*.apk` | **Android 5.0+**；零系统 WebView 依赖，Android 5–7 默认直启 Media3 1.8.0 硬解管线（HEVC Main@L6.2 放宽、换集复用硬解 Codec、提前弃非参考帧、单集隔离兜底与 Android 6.0 本地代理回环兼容），支持横竖屏画面旋转与防花屏模式，完整同步内置 DLNA DMR / 红果直投接收端、IPTV、25 源热更新、TVBox 与 WebDAV 自动双向同步，内置 Conscrypt 根证书与 libVLC 软解 |
| Android 4.2–4.4 老盒子专版 | `0.1.48`（长期保留） | [Releases v0.1.48](https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.1.48) `HongguoNative-0.1.48-*-armeabi-v7a.apk` | **Android 4.2–4.4（`minSdk 17`）**；专为早期天猫魔盒 M19 等远古 32 位盒子打造，专注红果短剧播放并支持远端热切换线路 |
| Windows 电脑 | 以上游为准 | [上游 Releases](https://github.com/jackotom/hongguo-drama/releases/latest) `hongguo-downloader-*-win-x64-setup.exe` / `*-win-x64.zip` | 电脑看短剧，批量下载 + 一键合并导出 mp4；由上游项目发布 |
| macOS 电脑（Apple Silicon / Intel） | 以上游为准 | [上游 Releases](https://github.com/jackotom/hongguo-drama/releases/latest) `Hongguo-*-mac-*.dmg` / `.zip` | 同 Windows 版功能，macOS 13+；由上游项目发布 |
| Linux 电脑 | 以上游为准 | [上游 Releases](https://github.com/jackotom/hongguo-drama/releases/latest) `hongguo-downloader-*-linux-x64.AppImage` | AppImage 双击即用；由上游项目发布 |

Android 客户端由本仓库发布；桌面三端（Windows / macOS / Linux）由上游项目 [jackotom/hongguo-drama](https://github.com/jackotom/hongguo-drama) 构建与发布，版本与更新以上游为准。

### 安装要点

- **Android 手机 / 平板**：下载 phone APK 直接安装（需允许安装未知来源应用）；覆盖安装保留本地记录；要求 Android 8.0+。
- **Android TV / 投屏盒子 / 电视**：U 盘拷入 TV APK 用电视自带文件管理器安装，或通过 adb 安装：`adb install Hongguo-*-tv-*.apk`。TV 版与手机版应用 ID 不同，互不影响。
- **Windows**：setup.exe 安装版（开始菜单 / 桌面快捷方式）或 zip 免安装绿色版（解压即用）。上游 EXE 未做代码签名，SmartScreen 首次提示选「仍要运行」。
- **macOS**：Apple Silicon 选 `mac-arm64`，Intel 选 `mac-x64`。上游 Mac 包已完成开发者签名与公证，可直接打开。内置 ffmpeg，无需 Homebrew。
- **Linux**：`chmod +x *.AppImage && ./…AppImage`。内置 ffmpeg。
- 桌面三端的合并导出、兼容格式转码所需 ffmpeg / ffprobe 均已随包内置，来源与许可见各包 `resources/bin` 内说明文件。

## 实验冻结与规划中的客户端

- **webOS 电视版（LG 电视，实验冻结）**：位于 `webos/`，仍基于 2026-11 中旬旧版官网分集协议，尚未同步 11-27 `v1_` 分集令牌与 12-03 V5 `f21=369` 签名取源链路，暂不作正式发布。
- **Apple TV 版（tvOS，规划中）**：面向 Apple TV 的原生 tvOS 应用（SwiftUI + AVPlayer），取源签名链按黄金向量测试移植到 Swift。发布形式为 Xcode 源码工程：tvOS 应用必须经 Xcode 签名才能安装到设备（免费 Apple ID 亦可），无法像 APK 一样直接分发安装包。

## 核心能力（所有客户端一致）

- 红果短剧集库浏览、搜索、换一批发现
- 多画质播放（自动 / 1080P / 720P / 540P / 360P）与倍速
- 按剧分组下载、批量下载、整部无损合并导出单个 mp4（桌面版）/ 合并版入库（Android 版）
- 扫码登录红果账号，收藏与观看进度云同步
- Android 版支持 DLNA / 浏览器投屏到电视

## 常见搜索入口

红果短剧 TV 版下载 · 红果短剧 APK · 红果短剧 投屏 · 短剧 DLNA · Android IPTV 电视直播 · IPTV M3U8 播放器 · 电视直播 DLNA 投屏 · IPTV 智能测速 · TVBox TXT 直播源 · 苹果CMS 多源播放器 · 爱看机器人 · 韩小圈 · 黄果短剧 · 红果短剧 电脑版 · 红果短剧 Windows / Mac / Linux · 红果短剧 合并下载 · 红果短剧 离线缓存 · 红果短剧 webOS · 红果短剧 Apple TV

## 相关文档

- [Android 详细说明](../ANDROID.md)
- [桌面版原说明](../README.desktop.md)
- [应用内更新机制](ANDROID-UPDATES.md)

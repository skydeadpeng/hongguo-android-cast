# Android 手机 / TV WebView `0.13.27` 与原生 TV `tvNative 0.1.50` 联合发行记录（2026-12-08）

## 发行标识

- **冻结源码提交**：`b5e69ee`
- **发布仓库**：`skydeadpeng/hongguo-android-cast`
- **手机版 & TV WebView 版**：`0.13.27`（`versionCode = 150`，`minSdk = 26`，标签 `v0.13.27`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.13.27
  - 更新清单：`android/update-phone.json`、`android/update-tv.json`（均含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段）
- **原生 TV 版（无 WebView）**：`0.1.50`（`versionCode = 51`，`minSdk = 21`，标签 `v0.1.50`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.1.50
  - 更新清单：`android/update-tvnative.json`（`minSdk = 21`，含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段；Android 4.2–4.4 老设备由 `UpdatePolicy` 自动保留在 `0.1.48`）
- **签名证书**：沿用兼容证书（SHA-256 `3a883cc41a4ce34b462a8c12c0d289e6c985d3e2c0d6ecf2b516b5cc75e353ab`），各端设备可直接覆盖升级并完整保留本机数据。

## 核心改动

### 一、TV 内置 DLNA DMR 接收端与红果局域网一碰直投
1. **标准 UPnP/DLNA `MediaRenderer:1` 接收服务**（`TvCastReceiver`、`TvBoxEngine`、`TvBoxPlayerActivity`）：
   - `tv` 与 `tvNative` 开箱在局域网广播 SSDP `urn:schemas-upnp-org:device:MediaRenderer:1` 并实现 `AVTransport:1`、`RenderingControl:1` 与 `ConnectionManager:1` SOAP 控制服务（支持哔哩哔哩、夸克等任意第三方 App 投屏，可在设置页「局域网投屏接收」一键开关）。
2. **红果手机 ↔ 红果 TV 免中转原生直投**（`PeerDirectCast`、`PlayerActivity`、`IptvPlayerActivity`、`TvBoxPlayerActivity`、`TvBoxLanPushServer`）：
   - 手机点击「投屏」探测到红果 TV（`/hongguo-peer/info`）时置顶「⚡ 红果原生直投」，支持将红果整剧选集队列 + 毫秒进度 + 弹幕开关、25 个外部源、IPTV 多线路直播及直链视频直接交由电视独立取源连播（严格校验并拦截回环 SSRF）。
   - 局域网手机扫码伴侣新增红果短剧分享口令/链接识别（`hongguo_open`），粘贴分享文本即可让电视直接打开对应剧集详情。

### 二、25 源远端 SHA-256 热更新、独立收藏夹与 WebDAV 自动双向增量同步
1. **25 源热更新与收藏夹**（`SourceModulesHotUpdater`、`SourceModuleRuntime`、`SourceService`、`SourceFavoritesStore`、`android/source-modules-hot.json`）：
   - 支持从多镜像拉取远端热补丁清单，经模块白名单、版本号严格递增、双文件 SHA-256 校验与零网络 Rhino 沙箱预检后落盘 `files/source-modules-hot/` 优先加载；APK 升级至更高内置版本时自动清理旧补丁，支持一键恢复内置模块。
   - 新增外部源独立收藏夹（`files/android-source-favorites-v1.json`，与红果官方剧库/云同步物理隔离）。
2. **WebDAV 后台自动双向 LWW 增量同步**（`WebDavAutoSync`、`TvBoxStore`、`TvSyncHelper`、`LibraryStore`）：
   - 修复 `TvBoxStore.importBackup()` 未比较 `updatedAt` 时间戳导致本机旧进度覆盖云端新进度的缺陷，并将备份升级至 `schemaVersion: 3`（新增外源收藏与红果游客本机剧库）。
   - 应用启动与退出三套播放器（`PlayerActivity` / `TvBoxPlayerActivity` / `IptvPlayerActivity`）时防抖触发后台拉取 → LWW 合并 → 规范化 JSON SHA-256 指纹比对去重回传。

### 三、TVBox WebDAV/Alist 云盘 4K 直连挂载、IPTV DRM/长辈模式与全端搜索实时联想
1. **TVBox 内置「📂 WebDAV / Alist 云盘」站源**（`TvBoxWebDavSite`、`TvBoxHttp`、`TvBoxStore`、`TvBoxEngine`、`TvBoxPage.jsx`、`TvSyncHelper`）：
   - 配置 WebDAV 后自动挂载内置云盘站源（公网强制 HTTPS 防明文泄露 Basic Auth，家庭局域网放行 `192.168.x.x` / `10.x.x.x` / `.local` 等私有 NAS/Alist HTTP，生产环境严禁回环与路径穿越）。
   - 流式 SAX 解析 `207 Multi-Status` 目录层级、`S01E01` 自然集序与多季子目录自动分线、同目录 `.srt/.ass/.ssa/.vtt` 外挂字幕自动挂载、`206 Range` 4K 代理播放；`TvBoxHttp` 在跨源 `302` 跳转（如 Alist 跳转阿里云盘/OSS/S3 预签名直链）时自动剥离 `Authorization` 头。
2. **IPTV DRM/DASH、标准高清台标库与长辈模式**（`IptvDrmHelper`、`IptvParser`、`IptvMediaProxy`、`IptvExoSurface`、`IptvLogoResolver`、`IptvStore`、`NetworkSpeedMeter`）：
   - 支持 `#KODIPROP` ClearKey（`kid:key` 自动转 RFC 7517 无填充 Base64URL JWK + Media3 `LocalMediaDrmCallback`）/ Widevine（含 `|Header=Value` 鉴权头）与 `#EXTHTTP` JSON 请求头，以及 DASH `.mpd` 清单与 `<BaseURL>` 本地回环改写。
   - 内置 `fanmingming/live` HTTPS 镜像标准高清台标兜底、自动清洗 `"默认分组"` 与码率后缀；新增「启动应用直进电视直播（长辈模式）」、`+6 dB` `LoudnessEnhancer` 音量均衡增强及播放器实时缓冲网速显示。
3. **全端搜索实时联想、历史批量删除与扫码时钟修复**（`search-suggestions.mjs`、`App.jsx`、`TvSearchActivity`、`OfficialWebAccount`、`AccountSync`）：
   - 手机、TV WebView 与原生 `tvNative` 搜索页均新增 10 分钟缓存的「热播热搜」榜单芯片与输入实时联想（前缀 > 子串 > 有序字序列 > 题材标签匹配）；观看历史支持多选批量删除；二维码过期判定改用单调时钟，消除电视壁钟漂移导致的 `qrcode_expired` 误报。

## 产物与 GitHub Releases 公开 API 回读核对（8/8 一致）

| 通道 / 标签 | 文件名 | 字节数 | 本地与 GitHub API 服务端 SHA-256 |
| --- | --- | ---: | --- |
| `phone` (`v0.13.27`) | `Hongguo-0.13.27-phone-release-compatible.apk` | `8,937,079` | `439e02066c7ac19a0801950d5b31c35462ee07119780976fa8482e92699aa946` |
| `phone` (`v0.13.27`) | `Hongguo-0.13.27-phone-release-compatible-arm64-v8a.apk` | `7,025,011` | `5fcfcfc70ac8e243d679899c2668e17a3ad9f5c2f556fb25198947610f78ca50` |
| `phone` (`v0.13.27`) | `Hongguo-0.13.27-phone-release-compatible-armeabi-v7a.apk` | `7,164,032` | `3b1c3457905a1b3bf15ca5aa1416f040a5e12a1c2d5f1f8ca09c62e3d2abdbc5` |
| `tv` (`v0.13.27`) | `Hongguo-0.13.27-tv-release-compatible.apk` | `8,926,675` | `af99f8d23c50fee53feb381f50adc099e0aa6763e40f976fba85d0278736a23f` |
| `tv` (`v0.13.27`) | `Hongguo-0.13.27-tv-release-compatible-arm64-v8a.apk` | `7,014,607` | `1638bd2291a6199f4ae28ed1c9fbcc340a07ad4052c45841af4467ece437c255` |
| `tv` (`v0.13.27`) | `Hongguo-0.13.27-tv-release-compatible-armeabi-v7a.apk` | `7,153,624` | `7c57d9a0491082f8604f83126972045c0a89e7c51679ba4409472ae4ea06a9e6` |
| `tvNative` (`v0.1.50`) | `HongguoNative-0.1.50-tvNative-release-compatible-arm64-v8a.apk` | `28,468,095` | `c6ce64c13e1659d5d4fe30c513648d79ecf29ecca712fee8af1e300d178b7e8b` |
| `tvNative` (`v0.1.50`) | `HongguoNative-0.1.50-tvNative-release-compatible-armeabi-v7a.apk` | `28,260,908` | `34175999bff3c625eded6d72e6b52261c9ac6b0f3d1e150651357f3238d0376a` |

## 验证汇总

- `P3FeaturesTest`（35/35）、`P2FeaturesTest`（31/31）、`IptvTest`（507/507）、`TvBoxCoreTest`（146/146）、`OfficialWebAccountTest`（13 组/48 项）、`IptvPlayerHudFocusTest`（39/39）、`DLNA_UI`（74/74）、`BROWSER_CAST_UI`（25/25）、`ANDROID_BROWSER_RECEIVER`（9 组/48 项）、`ANDROID_SOURCE_RHINO`（25/25 模块）。
- `npm run check:android`（66/66 + `ANDROID_PROJECT_OK`）、`npm run check:android:playback`（10 组/56 项）、`npm run check:android:playback-native`（128 + 78 + 351 + 338 + 77 项）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs` + `check-android-search-suggestions.test.mjs`（40/40）、`UpdatePolicy`（87）+ `UpdateIntegrity`（14）。
- `lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease` 零错误通过；6 个手机/TV 包均通过 `check-android-release.mjs`（11/11），全部 8 个包通过 `apksigner verify` 与 `aapt dump badging` 核验。

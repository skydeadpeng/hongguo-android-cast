# Android 原生 TV 版 `tvNative 0.1.49` 发行记录（2026-12-08）

## 发行标识

- **冻结源码提交**：`43392c4`
- **发布仓库**：`skydeadpeng/hongguo-android-cast`
- **原生 TV 版（无 WebView）**：`0.1.49`（`versionCode = 50`，`minSdk = 21`，标签 `v0.1.49`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.1.49
  - 更新清单：`android/update-tvnative.json`（`minSdk = 21`，含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段）
- **手机 / TV WebView 版**：无改动，维持手机 `0.13.25`（`code 148`）与 TV WebView `0.13.26`（`code 149`），`android/update-phone.json` 与 `android/update-tv.json` 保持不变
- **签名证书**：沿用兼容证书（SHA-256 `3a883cc41a4ce34b462a8c12c0d289e6c985d3e2c0d6ecf2b516b5cc75e353ab`），Android 5.0+ 设备可直接覆盖升级，不迁移不清理数据；Android 4.2–4.4 老设备由 `UpdatePolicy` 的 `minSdk <= deviceSdk` 规则自动跳过并停留在 `0.1.48`。

## 核心改动

### 一、升级 `minSdk 21` 与共享子系统底座
1. **依赖与构建统一**（`android/app/build.gradle`、`HongguoApplication`、`scripts/generate-android-update.mjs`）：
   - `tvNative` 最低系统要求由 `minSdk 17` 提升至 `minSdk 21`（Android 5.0+），统一使用 `OkHttp 4.12.0` 并移除 `MultiDex`；继续保留 `Conscrypt 2.5.3` + 41 份现代公开根证书（`LegacyTlsCompat`）与内置 `libVLC 3.6.2` 软解，保障 Android 5.0–7.1 老电视 HTTPS 与 HEVC 播放体验。
   - 接入 `tvboxDeps`（Rhino 1.8.1、Jsoup 1.23.2、Media3 1.5.1、QuickJS 3.2.3、Gson 2.11.0、ZXing 3.5.3）、`src/tvbox/java` 源码集、78 份校验锁定的 `assets/source-modules/` 资源（仍剥离 `web`/`receiver`/`third-party`），以及 32 位 64 位内核设备专用摘要子进程 `libhongguo_sdkx.so`（开启 `useLegacyPackaging = true`）。
   - 移除旧 `src/tvNative/java` 下的 `SourceService` / `TvBoxHook` 空壳，在 `HongguoApplication` 进程级初始化 `TvBoxPanVault`、`SourceRuntimeState` 与 `PlaybackSources.share(SourceService.shared(this))`。
2. **API 21–22 安全与网络加固**（`TvBoxPanVault`、`SourceRuntimeState`、`WebDavSyncClient`、`TvBoxHttp`、`IptvHttp`、`IptvMediaProxy`、`SourceMediaProxy`、`SourceImageLoader`、`SourceModuleRuntime`、`Media3VodLayer`、`TvPosterLoader`）：
   - 为 `Build.VERSION.SDK_INT < 23` 补齐 Encrypt-then-MAC（`v0:cbc:` / `v0:` AES-256-CBC + HMAC-SHA256 + AAD）凭据与状态加密保险箱；全部子系统 OkHttp 客户端统一挂载 `LegacyTlsCompat.configure(builder)` 并在 `WebDavSyncClient` 改为懒加载初始化。
   - `TvPosterLoader` 支持 `SourceImageLoader` 加密封面字节解码与 `TvBoxHook` 代理图片解码，实现 25 源与 TVBox 全部海报原生大屏出图。

### 二、完整对齐 TV WebView 版全部功能（全原生大屏遥控 UI）
1. **IPTV 电视直播**（`TvIptvActivity`、`IptvPlayerActivity`）：
   - 导航栏新增直达「直播」，空库自动导入默认精选直播源（`vbskycn`），支持 M3U/M3U8/TVBox TXT 订阅管理、分组筛选、频道搜索、收藏/常看、单条失效线路隐藏与恢复、以及「智能测速精选」（省份/运营商锁定）。
   - 复用 `IptvPlayerActivity`（Media3）全屏播放、左侧频道抽屉、遥控器上下键静默换台、线路切换与 4 档画面比例。
2. **25 个外部影视来源**（`TvSourcesActivity`、`TvExternalDetailActivity`、`TvNativePrefs`）：
   - 在设置页提供「显示影视来源」按需开关（默认关闭）；开启后主导航展示「影视来源」，支持 25 源切换、中文题材分类、4 路并发全源聚合搜索、独立续播历史（`SourceHistoryStore`，与红果书架完全隔离）、选集/线路/清晰度切换及 `PlayerActivity` 原生大屏播放。
3. **TVBox 订阅、网盘扫码与 Media3 点播**（`TvBoxNativeActivity`、`TvBoxDetailActivity`、`TvBoxPlayerActivity`、`TvBoxPanLoginActivity`）：
   - 在设置页提供「显示 TVBox」按需开关（默认关闭）；支持单仓/多仓/嵌套仓库 URL 订阅、一键导入精选直连仓、站点健康测速与自动切活、分类筛选、全站搜索、收藏/历史隔离存储、`lives` 一键同步至 IPTV、以及 Media3 独立全屏点播播放器 `TvBoxPlayerActivity`。
   - 完整接入夸克 / UC / 阿里云盘 / 115 / 百度 5 大网盘大屏扫码登录（在 `NATIVE_UI` 下隐藏网页登录按钮并优雅捕获无 WebView 场景）。
4. **红果核心体验、局域网扫码伴侣与 WebDAV 同步**（`TvNativeActivity`、`TvDetailActivity`、`TvSearchActivity`、`BatchDownloadQueue`、`SoftDecoder`、`PlayerActivity`、`TvSyncHelper`、`TvUi`）：
   - 首页新增**新剧雷达**（6 大子榜 + 热度/排名趋势徽标）；详情页接入后台**批量下载队列**（顶部进度卡片 + 无外置权限时内部目录兜底）；播放器升级为 **4 档解码模式**（自动 / Media3 / 硬件 / libVLC 软解，`tvNative` 自动档保留 `libVLC` HEVC 软解回落）。
   - 设置页新增**局域网手机扫码伴侣**（ZXing 二维码，同 Wi-Fi 手机扫码推送搜索词、IPTV 源与 TVBox 源）与 **WebDAV 云同步**（加密密码存储，支持测试连接、上传与拉取全量备份）。

## 产物与 GitHub Releases 公开 API 回读核对（2/2 一致）

| 通道 / 标签 | 文件名 | 字节数 | 本地与 GitHub API 服务端 SHA-256 |
| --- | --- | ---: | --- |
| `tvNative` (`v0.1.49`) | `HongguoNative-0.1.49-tvNative-release-compatible-arm64-v8a.apk` | `28,396,060` | `3d7b31ddd78b530ac0f8309b88e1da0bd00425cbadb9c9cfc84cb859829930fc` |
| `tvNative` (`v0.1.49`) | `HongguoNative-0.1.49-tvNative-release-compatible-armeabi-v7a.apk` | `28,188,865` | `32442bcaca212736ecc6dcf4f570112007f54d03775574577e09ba32f1f44af6` |

## 离线测试与静音模拟器端到端验收

- **三端构建与离线回归测试（全绿）**：
  - `assembleTvNativeRelease`、`lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease` 全通过（零 `NewApi`，零错误）。
  - `npm run check:android`（66/66 + `ANDROID_PROJECT_OK`）、`generate-android-update.test.mjs`（32/32，含 `tvnative minSdk = 21` 校验）、`TvBoxCoreTest`（140/140，含 API 21–22 `v0:cbc:` 保险箱与 `TvPosterLoader` 单测）、`IptvTest`（471/471）、`IptvPlayerHudFocusTest`（39/39）、`DramaRadarClientTest`（20/20）、`PlayerOptionsTest`（155/155 + SDK35）、`AdaptiveQualityTest`（17）+ `AdaptiveActivityTest`（51）+ SDK35、`LegacyCompatTest`（35/35）、`UpdatePolicyTest`（87）+ `UpdateIntegrityTest`（14）、`SourceModuleRuntimeTest`（25 模块离线校验）、`SourceCastProxyTest`（44）、`ExternalQueueConnectTest`（5）、`SourcePlaybackSessionsTest`（46）、`BackgroundAudioPolicyTest`（62）。
  - 分架构产物 `apksigner verify`（v1+v2，兼容证书 SHA-256 一致）、`aapt dump badging`（`versionCode=50`、`versionName=0.1.49`、`sdkVersion=21`、非 debuggable）与 `aapt list`（78 份 `assets/source-modules/`、`0` 份 `web`/`receiver`/`third-party`、`arm64-v8a` 含 `libhongguo_sdk.so`、`armeabi-v7a` 含 `libhongguo_sdkx.so`，两包均含 `libvlc.so`/`libquickjs-android-wrapper.so`/`libconscrypt_jni.so`）核对全部通过。
- **静音 `tv34_dpad`（Android 14 TV API 34）端到端实测**（全程 `-no-audio` 静音，真剧/真实直播流，验收后已关闭模拟器）：
  - 首页热播榜、新剧雷达（6 子榜、趋势徽标 `潜力 92`）、红果详情页（批量下载入口）、设置页（影视来源/TVBox 开关 + 局域网扫码伴侣二维码 + WebDAV 同步）、IPTV 直播（自动导入 `精选直播（vbskycn）` 333 频道 + `IptvPlayerActivity` 播放）、25 影视来源（`魔都资源` 中文题材分类 + 封面出图 + `TvExternalDetailActivity` + `PlayerActivity`）、TVBox（一键导入精选直连仓 + `红牛资源` + `TvBoxDetailActivity` + `TvBoxPlayerActivity` Media3 1080P H.264 硬件解码与续播持久化）、夸克网盘大屏扫码页（无网页登录按钮）以及红果 `LibraryStore` 历史隔离（`0 部`）全部通过，全程 `ZERO_CRASHES`。

## 已知边界

- `tvNative` 自 `0.1.49` 起最低系统要求为 **Android 5.0（API 21）**；Android 4.2–4.4 老设备由 `UpdatePolicy` 自动保留在 `0.1.48`，不会误触发不兼容更新。
- 手机端专属的 DLNA / 浏览器投屏与息屏听剧不在电视端范围，其余 TV WebView 功能已全部对齐。
- `API < 23` 系统不提供 `MediaPlayer.PlaybackParams`，非 Media3/libVLC 系统解码模式下倍速保持 1× 原速不报错。

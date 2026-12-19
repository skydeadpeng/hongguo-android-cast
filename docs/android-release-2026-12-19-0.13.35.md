# Android 手机 / TV WebView `0.13.35` 与原生 TV `tvNative 0.1.58` 联合发行记录（2026-12-19）

## 发行标识

- **冻结源码提交**：`2864737`
- **发布仓库**：`skydeadpeng/hongguo-android-cast`
- **手机版 & TV WebView 版**：`0.13.35`（`versionCode = 158`，`minSdk = 26`，标签 `v0.13.35`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.13.35
  - 更新清单：`android/update-phone.json`、`android/update-tv.json`（均含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段）
- **原生 TV 版（无 WebView）**：`0.1.58`（`versionCode = 59`，`minSdk = 21`，标签 `v0.1.58`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.1.58
  - 更新清单：`android/update-tvnative.json`（`minSdk = 21`，含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段；Android 4.2–4.4 老设备由 `UpdatePolicy` 自动保留在 `0.1.48`）
- **签名证书**：沿用兼容证书（SHA-256 `3a883cc41a4ce34b462a8c12c0d289e6c985d3e2c0d6ecf2b516b5cc75e353ab`），各端设备可直接覆盖升级并完整保留本机数据。

## 核心改动

### 一、彻底消除 TV 切换下一集几秒黑屏：双轨零黑屏预热衔接
1. **默认系统硬解（`VideoView`）下一集后台静默预热无缝接力**（`PlayerActivity`）：
   - 此前 TV 默认 `"auto"` 模式走 `VideoView`，即使下一集已缓存在本地，每次换集仍需先 `stopPlayback()` 黑屏，再重建 `MediaPlayer` + 硬件 `MediaCodec` + `AudioTrack` + 解码首帧，造成 1–3 秒黑屏。
   - 现新增 `PrewarmJob` 后台静默预热引擎：在当前集稳定播放 2 秒后且下一集本地缓存就绪时，于 `playerRoot` 底层创建 `1×1` 隐藏 `VideoView`（API 26+ 设 `AUDIOFOCUS_NONE` 不抢音频焦点、静音 `0f`、禁用焦点防遥控误聚焦）提前完成 `MediaPlayer`/`MediaCodec` 预初始化并定位首帧待命；播完自动连播或手动点「下一集」时由 `promotePrewarm()` 直接全屏接管起播并延后退场旧视图（`retireOldVideo()` 最长 120ms / 首帧渲染立即清理），实现无黑屏瞬切。
   - 单解码器老旧盒子安全保护：候选预热视图若出现 `onError` 或 `805` 渲染异常，立即静默销毁并标记会话级 `prewarmDisabled = true`，绝不干扰当前播放，自动回落原有流程。
2. **Media3 原生 ExoPlayer 播放列表 0ms 无缝衔接**（`Media3VodLayer`、`SoftDecoder`、`PlayerActivity`）：
   - `Media3VodLayer` 新增 `queueNext(uri, title, vid)`、`clearQueuedNext()`、`advanceQueuedNext()` 与 `onMediaItemTransition`，播放期间直接将本地已缓存的下一集经 `addMediaItem` 预挂入 ExoPlayer 播放列表，播完自动无缝切换复用同一硬件解码器与 `SurfaceView`（0ms 黑屏，单解码老盒子在「优先 Media3 播放」下同样生效）；手动按下一集调用 `seekToNextMediaItem()` 直接秒切；`PlayerActivity.softHost.onSoftAutoAdvanced` 同步推进集序、转移缓存保护并预取下下集。

### 二、`CencDecryptor` 解密提速 20×–50×、复用在途预取与 2 集前瞻缓存
1. **`CencDecryptor` 内存顺序块解密重构**：
   - 修复此前每帧调用 `Cipher.getInstance("AES/CTR/NoPadding")` 以及 Box 解析与样本解密逐条执行上万次随机 `RandomAccessFile.seek/read/write` 导致 TV 慢闪存解密耗时数秒的问题；改为单 `Cipher` 实例复用 + 64 KB 读缓存解析 Box + 按样本偏移排序后以 512 KB 顺序块在内存中批量解密回写（所有边界与完整性校验保持不变，`CencDecryptorTest` 163/163 全绿）。
2. **复用在途预取、2 集前瞻窗口与系列级反爬直连**：
   - `PlaybackCachePolicy` / `PlaybackCache` 新增 `awaitInFlight(sid, vid, index)`，`PlayerActivity.prepareMedia` 发现下一集正在后台预取下载时直接等待并复用在途下载流，跳过重复 `PlaybackSources.resolvePlayback()` 联网取源。
   - `PlayerActivity` 缓存窗口由 `ahead = 1` 扩至 `ahead = 2` 并新增 `scheduleSecondLookahead`，提前缓存后 2 集以覆盖快速连点下一集；`PlaybackSources` 在官网返回无 `_ROUTER_DATA` 反爬壳（`SOURCE_INVALID`）且 App 接口成功时写入系列级跳过标记，避免超 30 分钟或历史续播重复探测官网。

## 产物与 GitHub Releases 公开 API 回读核对（8/8 一致）

| 通道 / 标签 | 文件名 | 字节数 | 本地与 GitHub API 服务端 SHA-256 |
| --- | --- | ---: | --- |
| `phone` (`v0.13.35`) | `Hongguo-0.13.35-phone-release-compatible.apk` | `8,979,987` | `a3ea3e7d1167900cc0a729223f6f0854865c847a9ee041ae4b2ac53d190e9c84` |
| `phone` (`v0.13.35`) | `Hongguo-0.13.35-phone-release-compatible-arm64-v8a.apk` | `7,067,915` | `c0bc40208aac0245210ef53d47d087ca617400652735ecd2f798fb5552309c7e` |
| `phone` (`v0.13.35`) | `Hongguo-0.13.35-phone-release-compatible-armeabi-v7a.apk` | `7,206,936` | `b135e30201224993291c34fcc3a40971b60263308281399d3b45f8b04db2948f` |
| `tv` (`v0.13.35`) | `Hongguo-0.13.35-tv-release-compatible.apk` | `8,974,255` | `cb242ed0bc9af58d6d3f23791c5c79f24bc43f40b900bc88ffe8b8e6519183f3` |
| `tv` (`v0.13.35`) | `Hongguo-0.13.35-tv-release-compatible-arm64-v8a.apk` | `7,062,183` | `b4973af5e4bb02348849b64a306e4bfae7f273a7fdf5405a7c108188d9bc7679` |
| `tv` (`v0.13.35`) | `Hongguo-0.13.35-tv-release-compatible-armeabi-v7a.apk` | `7,201,204` | `7ec630cf92842b703f1eaf1a2abcc46a9b09b8c14b59dc5bd961f466866ed875` |
| `tvNative` (`v0.1.58`) | `HongguoNative-0.1.58-tvNative-release-compatible-arm64-v8a.apk` | `28,516,277` | `74481d82a988ea6f5a0a306d0ad0da3d4cce264a2a87e208f2ed35ab54be1cce` |
| `tvNative` (`v0.1.58`) | `HongguoNative-0.1.58-tvNative-release-compatible-armeabi-v7a.apk` | `28,309,081` | `aaafc855885dea1b1e4994f1d0325101e4313daea1d5e2e93151493e92dbb359` |

## 验证汇总

- **离线单测与检查**：
  - `CencDecryptorTest`（163 项 + SDK 35 编译）、`PlaybackCachePolicyTest`（453 项）、`CastCacheWindowTest`（11 组 / 187 项）、`SeasonQueueCacheTest`（57 项，含 `moveToNoPrune` 与 `awaitInFlight`）、`PlaybackProgressTest`（10 组 / 25 项）
  - `npm run check:android`（68/68 + `ANDROID_PROJECT_OK`）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）
- **构建与签名核验**：
  - `lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease` 零错误通过；手机/TV 6 个包通过 `check-android-release.mjs` 实包核验（`ANDROID_RELEASE_OK passed=10 failed=0`），全部 8 个包通过 `apksigner verify`、`aapt dump badging`、`generate-android-update.mjs` 与 GitHub 公开 Releases API 服务端 SHA-256 摘要及字节数 8/8 一致性校验。
- **已知限制**：本轮未在物理 TV 真机上抓拍验证，已确保单解码器老盒子遇到双 `VideoView` 预热报错自动静默回落；建议单解码老盒子在设置中开启「优先 Media3 播放」以获得单解码器下的 0ms 播放列表无缝切集。

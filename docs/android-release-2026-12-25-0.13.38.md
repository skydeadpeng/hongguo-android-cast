# Android 手机 / TV WebView `0.13.38` 与原生 TV `tvNative 0.1.61` 联合发行记录（2026-12-25，Issue #40）

## 发行标识

- **冻结源码提交**：`75d5679`（`75d5679c8eb4b67399545982711d3aabca4d47b6`）
- **发布仓库**：`skydeadpeng/hongguo-android-cast`
- **手机版 & TV WebView 版**：`0.13.38`（`versionCode = 161`，`minSdk = 26`，标签 `v0.13.38`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.13.38
  - 更新清单：`android/update-phone.json`、`android/update-tv.json`（均含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段）
- **原生 TV 版（无 WebView）**：`0.1.61`（`versionCode = 62`，`minSdk = 21`，标签 `v0.1.61`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.1.61
  - 更新清单：`android/update-tvnative.json`（`minSdk = 21`，含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段；Android 4.2–4.4 老设备由 `UpdatePolicy` 自动保留在 `0.1.48`）
- **签名证书**：沿用兼容证书（SHA-256 `3a883cc41a4ce34b462a8c12c0d289e6c985d3e2c0d6ecf2b516b5cc75e353ab`），各端设备可直接覆盖升级并完整保留本机数据。

## 核心修复与升级（P0 + P1，Issue #40）

### 一、P0：根治 Android 5–7 老电视播一集后自动切入 `libVLC` 且黑屏有声
1. **修正 `auto` 回落优先级与 `tvNative` 老系统默认直启 Media3（`SoftDecoder`、`PlayerActivity`、`TvDetailActivity`、`TvNativeActivity`）**：
   - `SoftDecoder.resolveLayerClass("auto")` 由历史遗留的先查 `VlcSoftLayer` 改为**始终优先 `Media3VodLayer`**，仅在显式 `"sw"` 或单集最后兜底时启用 `VlcSoftLayer`。
   - `tvNative` 在 Android 5.0–7.1（API < 26）的 `"auto"` 模式下默认直启 **Media3（`SurfaceView` 硬解直出）**，且初始化 `buildViews()` 时即隐藏底层 `VideoView`（`View.GONE`），彻底消除同窗双 `SurfaceView` 冲突与 Android 5–6 单进程 `mediaserver` / `VideoView` 换集 `-38`、`805` OMX 竞态；Android 8.0+ 的 `"auto"` 保持系统优先、异常切 Media3（不回归 #39 TCL MStar 机型）。
   - 将 `libVLC` 兜底收敛为**单集隔离**（`episodeVlcFallback`）：仅当前集 Media3 自动降档后仍失败才临时启用 `VlcSoftLayer`，下一集自动清零并恢复 Media3 硬解；修复命中本地播放缓存（`media.plan == null`）时 `sourceShortEdge` 归零的漏判。
2. **修复 `VlcSoftLayer` 黑屏有声**：
   - 改用 libVLC 官方非废弃 `VLCVideoLayout` + `player.attachViews(videoLayout, null, false, false)`（恢复 `VideoHelper` 布局回调与 `setVideoScale` 缩放），在挂入窗口前对内部 `SurfaceView` 设置 `setZOrderMediaOverlay(true)` 消除 Z-Order 遮挡，移除过于激进的 `--skip-frames`。

### 二、P1：全面升级 Media3 `1.8.0` 流畅硬解与低配老电视自愈管线（三端共享）
1. **Media3 依赖升级至 `1.8.0`**（`media3-exoplayer`、`hls`、`dash`、`rtsp`、`datasource-okhttp`），保持 `tvNative` `minSdk 21` 兼容。
2. **自定义硬解优选渲染器与 GOP 提前弃帧（`Media3DecoderPolicy`、`Media3PlaybackRenderers`）**：
   - 针对红果 HEVC 片源常见虚标 `Main@L6.2`（`level=186`），在 `≤1080p@30fps` 且满足硬件 `profile + 8px对齐尺寸 + 帧率` 能力时自动放宽 level 校验，**严格将硬件解码器排在 `OMX.google.hevc.decoder` 软解之前**；`canReuseCodec` 拦截不兼容格式与硬/软模式切换，防跨集复用黑屏。
   - 启用 `Mp4Extractor.FLAG_READ_WITHIN_GOP_SAMPLE_DEPENDENCIES | FLAG_READ_WITHIN_GOP_SAMPLE_DEPENDENCIES_H265` 与 `experimentalSetLateThresholdToDropDecoderInputUs(50_000)`，视频落后 50ms 直接在送入解码器前丢弃非参考帧；Android 5（API ≤ 22）音频 `AudioSink` PCM 缓冲加大至 `650ms`。
3. **热 Codec 复用、预缓冲与运行时自愈（`Media3VodLayer`、`HardwareCodecGuard`、`HongguoApplication`）**：
   - `Media3VodLayer` 开启 `player.setForegroundMode(true)`（换集 `stop()` 刷新复用兼容硬件 Codec）、`PreloadConfiguration(2s)` 预缓冲与分级缓冲（API ≤ 22 为 50s/60s，API ≥ 23 为 15s/30s，12 MB 缓冲上限），退播改为先 `player.release()` 后撤 Surface（规避 TV 端 `Surface.forceScopedDisconnect` 阻塞）。
   - 接入 `EpisodeSoftwareFallback`（单集硬解失败自动在 Media3 内重试软解，16 集 LRU 隔离不污染下一集）、`SoftwareDropGuard`（HEVC 软解连续大丢帧自动降档）、`SyncDriftGuard`（持续落后 ≥150ms 就地校准）、`VideoStallGuard`（首帧黑屏/画面停滞自愈）与 Android 5 `onAudioUnderrun` 时钟恢复；顶部信息条实时展示 `Media3 硬解` / `Media3 软解`。
   - `HardwareCodecGuard.init(context)` 接入 32 位低内存（`isLowRamDevice` 或总内存 ≤1.5 GB）自动 720p 保护。

## 产物与 GitHub Releases 公开 API 回读核对（8/8 一致）

| 通道 / 标签 | 文件名 | 字节数 | 本地与 GitHub API 服务端 SHA-256 |
| --- | --- | ---: | --- |
| `phone` (`v0.13.38`) | `Hongguo-0.13.38-phone-release-compatible.apk` | `9,072,179` | `578b434f1508e3138c6cfe2c376ccb8e69f5914cf6e9f82c5163d9762e806534` |
| `phone` (`v0.13.38`) | `Hongguo-0.13.38-phone-release-compatible-arm64-v8a.apk` | `7,160,107` | `b0730ba78b8799c6413a8581d78eff5b15546ff9303c5aa2d89d9cd1b3e42f6d` |
| `phone` (`v0.13.38`) | `Hongguo-0.13.38-phone-release-compatible-armeabi-v7a.apk` | `7,299,128` | `27a6857674ed76696624208d33b4a5215a3bfc56e1b70b8bcd37d183b1a1d37d` |
| `tv` (`v0.13.38`) | `Hongguo-0.13.38-tv-release-compatible.apk` | `9,066,259` | `3f8659060fae5f056b9749cca205165a7e6bfd36b14e76c071dc1bd8eff697a1` |
| `tv` (`v0.13.38`) | `Hongguo-0.13.38-tv-release-compatible-arm64-v8a.apk` | `7,154,187` | `b67bdc8240c95cd777e831b2d8c950c2d8f02d08f482b4016b29914ac9836b7a` |
| `tv` (`v0.13.38`) | `Hongguo-0.13.38-tv-release-compatible-armeabi-v7a.apk` | `7,293,208` | `469a47473bc504540fe590f76a567053e93cf42eea1bbfc40595cf29e9537295` |
| `tvNative` (`v0.1.61`) | `HongguoNative-0.1.61-tvNative-release-compatible-arm64-v8a.apk` | `28,618,094` | `ec219fdba0e98aa456f7b89a6e2cf0bca819cc6772f10294266c6224cdb55241` |
| `tvNative` (`v0.1.61`) | `HongguoNative-0.1.61-tvNative-release-compatible-armeabi-v7a.apk` | `28,410,905` | `eb46ee75a34db6aaad4c87a694907fa6f67464d43250d09cf5485bd7e59a0135` |

## 验证汇总

- **离线单测与静态门禁**：
  - `Media3DecoderPolicyTest`（47/47）、`SoftDecoderPriorityTest`（13/13）、`HardwareCodecGuardTest`（27/27）、`AppMediaSourceTest`（45/45）、`PlayerOptionsTest`（170/170）
  - `PlaybackFailureActivityTest`（26 组 / 94 项）、`AdaptiveActivityTest`（65/65）、`PlaybackAutoplayActivityTest`（11 组 / 30 项）、`PlaybackProgressTest`（10 组 / 25 项）、`PlayerHudActivityTest`（106/106）+ `PlayerHudTest`（79/79）
  - `npm run check:android`（68/68 + `ANDROID_PROJECT_OK`）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）
- **洁净 worktree 构建与实包核验**：
  - 基于最新 `publish/main`（`efcf1ed`）洁净临时 worktree 仅合入本次修复并冻结 `75d5679`，完成 `scripts/build-android.sh --phone-release-compatible`、`--tv-release-compatible`、`--tvnative-release-compatible` 与三端 `lintVitalPhoneRelease` / `lintVitalTvRelease` / `lintVitalTvNativeRelease`（零错误）；手机/TV 6 个包通过 `check-android-release.mjs` 实包核验，全部 8 个包通过 `apksigner verify`、`aapt dump badging`、`generate-android-update.mjs` 与 GitHub 公开 Releases API 服务端 SHA-256 摘要及字节数 8/8 一致性校验。
- **已知限制**：本轮未在物理 Android 6.0 电视真机上实测，需由 Issue #40 反馈者升级 `tvNative 0.1.61` 后在真机验证确认。

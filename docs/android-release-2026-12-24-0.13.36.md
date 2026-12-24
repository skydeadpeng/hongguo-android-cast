# Android 手机 / TV WebView `0.13.36` 与原生 TV `tvNative 0.1.60` 联合发行记录（2026-12-24）

## 发行标识

- **冻结源码提交**：`9fd3445`
- **发布仓库**：`skydeadpeng/hongguo-android-cast`
- **手机版 & TV WebView 版**：`0.13.36`（`versionCode = 159`，`minSdk = 26`，标签 `v0.13.36`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.13.36
  - 更新清单：`android/update-phone.json`、`android/update-tv.json`（均含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段）
- **原生 TV 版（无 WebView）**：`0.1.60`（`versionCode = 61`，`minSdk = 21`，标签 `v0.1.60`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.1.60
  - 更新清单：`android/update-tvnative.json`（`minSdk = 21`，含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段；Android 4.2–4.4 老设备由 `UpdatePolicy` 自动保留在 `0.1.48`）
- **签名证书**：沿用兼容证书（SHA-256 `3a883cc41a4ce34b462a8c12c0d289e6c985d3e2c0d6ecf2b516b5cc75e353ab`），各端设备可直接覆盖升级并完整保留本机数据。

## 核心修复

### 一、修复 Android 6.0 TV 播部分剧集卡顿与直接卡死无响应（Issue #38，如《国师定大明第十一季》第 1 集）
1. **本机硬件解码分辨率上限守卫（`HardwareCodecGuard`、`AppMediaSource`、`RegisteredPlaybackLookup`）**：
   - 实测抓包及 `ffprobe` / HEVC SPS 核实：《国师定大明第十一季》全 5 档仅提供 `bytevc1`（HEVC Main / `level=186` Level 6.2 / 4 层 B 帧 / 8 帧 DPB），且 1080p 档为横屏超宽 `1924×1080`（`pic_width_in_luma_samples = 1928 > 1920`，非 16 对齐），在 1080p 上限的 Android 6.0 老电视上易触发 OMX 拒收挂死或跌落系统 CPU 软解 `OMX.google.hevc.decoder`。
   - 新增 `HardwareCodecGuard` 探测本机硬件 HEVC/AVC 解码器能力（过滤 `OMX.google.*`/`c2.android.*` 软解并按 HEVC 8px 编码块 `alignUp8` 校验），经纯 Java `AppMediaSource.CodecConstraint` 在 `auto` 清晰度下优先选中硬件可解的最高档（1080p 上限电视播 `1924×1080` 自动优选 `1282×720`；标准 `1920×1080`/`1080×1920` 与 4K 电视保持 1080p；无硬件 HEVC 的 Android 5.0–6.0 设备软解自动封顶 720p；用户显式选 `1080p` 不覆盖）。
2. **Android 6.0（API 23）防 `mediaserver` 死锁 ANR 与降档优先（`SoftDecoder`、`PlayerActivity`、`VlcSoftLayer`）**：
   - 将 `SoftDecoder.detachBrokenNuPlayer()` 由 API 21–22 扩展至 **API 21–23（覆盖 Android 6.0 单进程 `mediaserver`）**，并在 `onError`、`805`、20s 起播超时、30s 缓冲超时及起播卡住时按返回键 `exitPlayer()` 均先异步摘除并后台 `release()`，避免主线程 `stopPlayback()` / `surfaceDestroyed()` 死锁 ANR。
   - Android 6.0 及以下具备硬件 HEVC 的设备在 1080p 硬解报错或 `805` 时优先降档至 720p 重试硬解，再视情况回落软解；`VlcSoftLayer` 新增 `--avcodec-skiploopfilter=1`/`--avcodec-fast`/`--drop-late-frames`/`--skip-frames` 减负，并将 `stop()/release()` 移至后台守护线程防退播卡死。

### 二、修复 TCL MStar `tcl_m7642` 等电视倍速不可用、Media3 与软解花屏（Issue #39）
1. **消除同窗双 `SurfaceView` 叠放冲突（`PlayerActivity`）**：
   - 切入 `Media3VodLayer` / `VlcSoftLayer` 时将底层 `VideoView`（`SurfaceView`）设为 `View.GONE`，退出返回系统硬解时恢复 `View.VISIBLE`，解决 MStar HWC 单硬件视频叠加层同窗双 `SurfaceView` 打洞层冲突。
2. **新增 Media3 `TextureView`（GL）防花屏渲染模式（`Media3VodLayer`、`SoftDecoder`、`PlayerOptions`、`TvNativeActivity`、`TvDetailActivity`、`src/android/App.jsx`）**：
   - 新增 `"media3_gl"`（「Media3 兼容解码（TextureView 防花屏）」）解码选项，`Media3VodLayer` 通过 `player.setVideoTextureView(textureView)` 改走 GPU OpenGL ES 合成，绕开 MStar HWC `SurfaceView` 横向撕裂，同时保留硬件解码与 ExoPlayer `SonicAudioProcessor` 0.5×–3.0× 全倍速能力。
3. **系统 `MediaPlayer` 不支持倍速精准识别与 UI 降级（`PlayerOptions`、`PlayerActivity`）**：
   - `PlayerOptions.setVerifiedSpeed` 新增 `SpeedUnsupportedException`，精准捕获系统 `MediaPlayer` 抛出 `IllegalStateException`/`UnsupportedOperationException`（及 API < 23 非 1×）；`PlayerActivity` 首次命中后标记 `systemSpeedUnsupported = true`、禁用倍速按钮并展示「倍速 不支持」与切换 Media3 提示，后续换集与长按倍速不再重复报错弹窗。
4. **手机 / TV WebView `0.13.36` 同步合入 `0.1.59` 切集预热加固**（`newPrewarmVideoView()`、`currentPreparedAtMs` 稳帧判断与 `armPrewarmRenderWatchdog()` 自愈）。

## 产物与 GitHub Releases 公开 API 回读核对（8/8 一致）

| 通道 / 标签 | 文件名 | 字节数 | 本地与 GitHub API 服务端 SHA-256 |
| --- | --- | ---: | --- |
| `phone` (`v0.13.36`) | `Hongguo-0.13.36-phone-release-compatible.apk` | `8,982,971` | `af2058592e2cba759ad6bf32d7ca6f1a92bbe4c13d8a4b61b8803c77e689ccd7` |
| `phone` (`v0.13.36`) | `Hongguo-0.13.36-phone-release-compatible-arm64-v8a.apk` | `7,070,899` | `973f1362a4d616f191b768c1abdfea8884db23446640c894b34228146ea16ebb` |
| `phone` (`v0.13.36`) | `Hongguo-0.13.36-phone-release-compatible-armeabi-v7a.apk` | `7,209,920` | `0e20bd824afddef43cbc8b6e5a4bada56db178d2bdd9aa78bbb0621f4d55b422` |
| `tv` (`v0.13.36`) | `Hongguo-0.13.36-tv-release-compatible.apk` | `8,978,031` | `635e1322dbbf01559073c05fd8bddf33df7421beb355df9ecee44f13ad29c224` |
| `tv` (`v0.13.36`) | `Hongguo-0.13.36-tv-release-compatible-arm64-v8a.apk` | `7,065,963` | `1096c3ee4003568535fcb623093b9c598d890f1ec2883fab50c8f858eafc2a83` |
| `tv` (`v0.13.36`) | `Hongguo-0.13.36-tv-release-compatible-armeabi-v7a.apk` | `7,204,984` | `404b4687fe242189409e28bba5d799578f6e7bdfb0fb74a245a2074b699ddca3` |
| `tvNative` (`v0.1.60`) | `HongguoNative-0.1.60-tvNative-release-compatible-arm64-v8a.apk` | `28,520,725` | `7af0235e41bee571d29bb724f0521d4982e5a63b24d4c860bdcd5d63430a2c7d` |
| `tvNative` (`v0.1.60`) | `HongguoNative-0.1.60-tvNative-release-compatible-armeabi-v7a.apk` | `28,313,533` | `f64a6d66bdba9b639de0b0520a74c1dfa17dfcc50ba5b669d7a07af4fbffebcb` |

## 验证汇总

- **离线单测与检查**：
  - `AppMediaSourceTest`（45/45）、`HardwareCodecGuardTest`（22/22）、`PlayerOptionsTest`（170/170）
  - `PlaybackFailureActivityTest`（26 组 / 91 项）、`AdaptiveActivityTest`（65/65）、`PlaybackAutoplayActivityTest`（11 组 / 30 项）、`PlaybackProgressTest`（10 组 / 25 项）
  - `PlayerHudActivityTest`（106/106）+ `PlayerHudTest`（79/79）
  - `npm run check:android`（68/68 + `ANDROID_PROJECT_OK`）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）
- **独立洁净构建与实包核验**：
  - 基于 `HEAD`（`9d7d88c`）洁净临时 worktree 仅合入本次修复，依次完成 `scripts/build-android.sh --phone-release-compatible`、`--tv-release-compatible`、`--tvnative-release-compatible` 与三端 `lintVitalPhoneRelease` / `lintVitalTvRelease` / `lintVitalTvNativeRelease`（零错误）；手机/TV 6 个包通过 `check-android-release.mjs` 实包核验，全部 8 个包通过 `apksigner verify`、`aapt dump badging`、`generate-android-update.mjs` 与 GitHub 公开 Releases API 服务端 SHA-256 摘要及字节数 8/8 一致性校验。
- **已知限制**：本轮未在物理 Android 6.0 电视或 TCL `tcl_m7642` 真机上实测，需由 issue #38、#39 反馈者在真机升级验证确认。

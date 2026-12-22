# Android 原生 TV 版 `tvNative 0.1.59` 发行记录（2026-12-22）

## 发行标识

- **冻结源码提交**：`17d0d54`
- **发布仓库**：`skydeadpeng/hongguo-android-cast`
- **原生 TV 版（无 WebView）**：`0.1.59`（`versionCode = 60`，`minSdk = 21`，标签 `v0.1.59`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.1.59
  - 更新清单：`android/update-tvnative.json`（`minSdk = 21`，含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段）
- **手机 / TV WebView 版**：本轮未单独发包，维持 `0.13.35`（`versionCode = 158`），`android/update-phone.json` 与 `android/update-tv.json` 保持不变
- **签名证书**：沿用兼容证书（SHA-256 `3a883cc41a4ce34b462a8c12c0d289e6c985d3e2c0d6ecf2b516b5cc75e353ab`），Android 5.0+ 设备可直接覆盖升级并完整保留本机数据；Android 4.2–4.4 老设备由 `UpdatePolicy` 自动保留在 `0.1.48`。

## 核心修复（Issue #37：Android TV 5.1.1 更新 `0.1.58` 后继播/续播有声黑屏）

1. **双 `VideoView` 预热补齐 `singleDecoderSwitch()` 守卫**（`PlayerActivity`）：
   - `0.1.58` 新增的 `PrewarmJob` 后台双 `VideoView` 预热未校验 `singleDecoderSwitch()`（`BuildConfig.NATIVE_UI || Build.VERSION.SDK_INT < 26`），在 Android 5.1.1 等单硬解 / 单视频叠加层老电视上并发准备第二个 `VideoView` 且 `promotePrewarm()` 先 `start()` 再延迟 120ms 退场旧视图时，新集音频正常播放但视频无法绑定叠加层（且 API 22 NuPlayer 不上报 `805` 或 `onError`，无法触发 `prewarmDisabled` 自动回落）。
   - 现新增 `canPrewarmVideoView()`（`!singleDecoderSwitch() && !prewarmDisabled`），在 `tvNative` 与 Android < 8.0 设备上彻底关闭双 `VideoView` 并发预热，恢复 `0.1.57` 稳定的单 `VideoView` 切集路径，同时完整保留 `0.1.58` 的 `CencDecryptor` 块解密提速（20×–50×）、`awaitInFlight` 在途预取复用、2 集前瞻缓存与官网反爬系列级快速直连。
2. **修复 `1×1` 预热视图零宽截断、断点续播误触发与渲染看门狗自愈**（`PlayerActivity`）：
   - 在支持多解码器的 API 26+ 通道上，通过 `newPrewarmVideoView()` 保证 `onMeasure` 下限不低于 `1×1`（避免 AOSP `VideoView.onMeasure` 对 9:16 竖屏短剧整数截断为 `0×1` 零宽表面）；改用 `currentPreparedAtMs` 判断当前集稳帧 2 秒后再预热（避免断点续播刚起播即抢占解码器）；移除预热期提前调用 `setVerifiedSpeed`；在 `promotePrewarm()` 先绑定回调再调速起播，并新增 `armPrewarmRenderWatchdog()`（2.2 秒内音频/进度推进却未触发 `MEDIA_INFO_VIDEO_RENDERING_START` 时自动关闭预热并按原进度重建单 `VideoView` 自愈）。
3. **Android 5.x Media3 播放列表兜底**（`Media3VodLayer`）：
   - `Media3VodLayer.queueNext()` 在 `Build.VERSION.SDK_INT < 23` 直接返回 `false`，避免 API 21–22 缺少 `setOutputSurface` 的老 OMX 硬解在播放列表跨 MP4 复用解码器时出现黑屏，继续使用 `0.1.57` 稳定的 `switchMedia()` 热实例复用路径；Android 6.0+ 仍保持 0ms 无缝播放列表衔接。

## 产物与 GitHub Releases 公开 API 回读核对（2/2 一致）

| 通道 / 标签 | 文件名 | 字节数 | 本地与 GitHub API 服务端 SHA-256 |
| --- | --- | ---: | --- |
| `tvNative` (`v0.1.59`) | `HongguoNative-0.1.59-tvNative-release-compatible-arm64-v8a.apk` | `28,517,228` | `f39f21d02a87026f63c28dc9223200d939c86590f13049cff12ba21d25fcb43c` |
| `tvNative` (`v0.1.59`) | `HongguoNative-0.1.59-tvNative-release-compatible-armeabi-v7a.apk` | `28,310,034` | `52b715fa5492c418c522435b3d5f871850b5c42f3181da82bb2561ca9b7e5a38` |

## 验证汇总

- **离线单测与检查**：
  - `AdaptiveActivityTest`（65 项，新增 `singleDecoderSwitch` 禁预热且保留 2 集前瞻、断点续播 2s 稳帧保护与 `prewarmRenderWatchdog` 有声黑屏自愈回归用例）、`AdaptiveQualityTest`（17 项）
  - `PlaybackAutoplayActivityTest`（11 组 / 30 项）、`PlaybackFailureActivityTest`（24 组 / 84 项）、`PlaybackProgressTest`（10 组 / 25 项）、`CencDecryptorTest`（163 项 + SDK 35 编译）、`PlaybackCachePolicyTest`（453 项）
  - `npm run check:android`（68/68 + `ANDROID_PROJECT_OK`）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）
- **独立洁净构建与实包核验**：
  - 基于 `HEAD` 洁净临时 worktree 仅合入本次修复并执行 `scripts/build-android.sh --tvnative-release-compatible` 与 `lintVitalTvNativeRelease`（零错误）；`apksigner verify`（兼容证书 SHA-256 一致）、`aapt dump badging`（`versionCode=60`、`versionName=0.1.59`、`sdkVersion=21`、非 debuggable）、分架构原生库检查及 GitHub 公开 Releases API 服务端 SHA-256 摘要与字节数 2/2 一致性校验全部通过。
- **已知限制**：本轮未在物理 Android 5.1.1 电视真机上实测，需由 issue #37 反馈者在真机升级验证确认。

# Android 手机 / TV WebView `0.13.30` 与原生 TV `tvNative 0.1.53` 联合发行记录（2026-12-11）

## 发行标识

- **冻结源码提交**：`662bae6`
- **发布仓库**：`skydeadpeng/hongguo-android-cast`
- **手机版 & TV WebView 版**：`0.13.30`（`versionCode = 153`，`minSdk = 26`，标签 `v0.13.30`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.13.30
  - 更新清单：`android/update-phone.json`、`android/update-tv.json`（均含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段）
- **原生 TV 版（无 WebView）**：`0.1.53`（`versionCode = 54`，`minSdk = 21`，标签 `v0.1.53`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.1.53
  - 更新清单：`android/update-tvnative.json`（`minSdk = 21`，含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段；Android 4.2–4.4 老设备由 `UpdatePolicy` 自动保留在 `0.1.48`）
- **签名证书**：沿用兼容证书（SHA-256 `3a883cc41a4ce34b462a8c12c0d289e6c985d3e2c0d6ecf2b516b5cc75e353ab`），各端设备可直接覆盖升级并完整保留本机数据。

## 核心改动

### 一、自动连播静默切集不弹出控制栏（GitHub Issue #21）
1. **新增 `PlayerHud.quiet()` 静默隐藏态**（`PlayerHud`）：
   - 与 `hide()` / `suspend()` 不同，`quiet()` 在隐藏 HUD 并取消 4 秒定时器的同时将 `eligible = false` 且不因加载中（`!canHide`）反向唤出控制栏，直到用户显式轻点/按键（`interact()`）、暂停/报错（`suspend()`）或进入正常起播后的常规态。
2. **三套播放链路全覆盖静默自动切集**（`PlayerActivity`、`SoftDecoder`、`Media3VodLayer`、`VlcSoftLayer`、`TvBoxPlayerActivity`）：
   - `SoftDecoder.start(...)` 新增带 `startHidden` 参数的 9 参反射重载（自动兼容旧 7 参回落），`Media3VodLayer` 与 `VlcSoftLayer` 同步接入 8 参 `start(..., boolean startHidden)` 与 `silentStart` 状态；软解播完（`STATE_ENDED` / `EndReached`）改调用 `hud.destroy()` 而非 `hud.suspend()`，消除切集卸载前控制栏瞬间闪烁。
   - `PlayerActivity` 在系统硬解 `onCompletion`、`softHost.onSoftEnded()`、纯音频后台 `audioOnlyPlayer` 播完自动切集，以及手机全屏控制栏隐藏态上下滑切集时全面启用静默过渡（`quietEpisodeSwitch` / `silentEpisodeTransition`），加载与缓冲状态回显统一经 `showControlsUnlessQuiet()` 守卫，且切集进入软解层时保持底层顶/底栏隐藏、尊重锁屏与画中画状态并避免隐藏态误抢焦点；首帧渲染（`MEDIA_INFO_VIDEO_RENDERING_START` / `onRenderedFirstFrame`）、播放超过 500ms、用户轻点/遥控按键、暂停或报错时立即恢复正常唤出。
   - `TvBoxPlayerActivity.applyDmrNewStream()` 在 DLNA DMR 连续接流时收起控制栏（`setHudVisible(false)`），防止投屏自动换集残留 HUD。

### 二、热播剧前几集自动高清直出，不再默认锁死 360p（GitHub Issue #20）
1. **根因确认**：
   - 线上实测 6 部热播榜短剧的官网页面（`hongguoduanju.com/player/<sid>`）均只暴露前 3–8 集 `v1_...` 试看令牌，其官网游客回落接口（`/api/video/protected/fallback-play-info`）被上游限死在 `360p`（`640×360` / `360×640`），而签名 App 接口返回 `1080p`（`1920×1080` / `1080×1920`）或上游最高 `720p`（`1280×720`）。
2. **App 优先 + `<720p` 游客流高清提档**（`EpisodeResolver`、`PlaybackSources`）：
   - `EpisodeResolver` 新增 `hasTokenizedWebPreview(seriesId, vid)` 识别前导 `v1_` 令牌试看分集（保持非试看集的 `hasKnownNoWebRoute` 语义不变）。
   - `PlaybackSources.resolve(...)` 在 `"auto"` 画质下，对命中令牌试看集的前导分集优先走签名 App 高清取源（App 失败自动回落网页游客流）；并增加纵深防御 `isLowResGuestWeb(Plan)`（`guestPlayback && min(w, h) < 720`）+ `isHigherResolution(appPlan, webPlan)`，确保任意低清游客网页流都会尝试通过 App 无损提档至高清，App 失败或分辨率未提升时安全保留原可播网页流。

### 三、硬解「有声黑屏（`MEDIA_INFO_VIDEO_NOT_PLAYING = 805`）」自动切换 Media3 / 软解（GitHub Issue #22）
1. **根因确认**：
   - 部分红果短剧（如 `7711272664203004952`）仅第 1 集带有官网 H.264 360p 试看流，第 2 集起回落为 App 下发的 HEVC `1080×1920` 流；在特定手机/系统 ROM 上，原生 `VideoView` / `NuPlayer` 音频轨正常播放但视频解码器无法出帧，仅回调 `MediaPlayer info/warning (805, -2147483648)`（`MEDIA_INFO_VIDEO_NOT_PLAYING`）而不触发 `onError`，导致用户每集都遇到有声黑屏且无法触发原有软解兜底。
2. **拦截 `805` + 同会话记忆软解降级**（`PlayerActivity`）：
   - 在 `bindPlayback` 与无缝切清晰度 `prepareQualitySwitch` 的 `VideoView` `OnInfoListener` 中拦截 `MEDIA_INFO_VIDEO_NOT_PLAYING (805)`（自动忽略非活跃、纯听剧、已软解或纯音频态，并清空监听防重复触发）。
   - 在「自动」与「兼容」解码模式下立即卸载故障 `NuPlayer` 并启动内置 `SoftDecoder`（Media3 / libVLC）恢复画面，同时置位 `sessionSoftFallback = true`（`onError` 解码失败软解回落同样置位），让本次 `PlayerActivity` 会话内第 3、4…集在「自动」模式下直接走 Media3 / 软解连播，不再每集重复黑屏；显式锁定「硬解」模式时调用 `failCurrentMedia(..., true)` 执行清晰度降档并给出切换兼容播放入口。

## 产物与 GitHub Releases 公开 API 回读核对（8/8 一致）

| 通道 / 标签 | 文件名 | 字节数 | 本地与 GitHub API 服务端 SHA-256 |
| --- | --- | ---: | --- |
| `phone` (`v0.13.30`) | `Hongguo-0.13.30-phone-release-compatible.apk` | `8,951,111` | `787e47fcb88fc1d5c4976b4e5f03733015670d7982eb4945cc0d0d03d1733018` |
| `phone` (`v0.13.30`) | `Hongguo-0.13.30-phone-release-compatible-arm64-v8a.apk` | `7,039,043` | `ed113b7e7c5710190552ef5f3b27cf31126ce4328cd7d236840ebb891cf32631` |
| `phone` (`v0.13.30`) | `Hongguo-0.13.30-phone-release-compatible-armeabi-v7a.apk` | `7,178,064` | `4b1fcc48347b166b45f21922b36c98aaee8ef6809658ccf2fe4b62957d64a084` |
| `tv` (`v0.13.30`) | `Hongguo-0.13.30-tv-release-compatible.apk` | `8,942,895` | `277a7497e3c1596b4fb5ba82cc55c8dfcef4873f38b66b3252c1d76beed9a0bc` |
| `tv` (`v0.13.30`) | `Hongguo-0.13.30-tv-release-compatible-arm64-v8a.apk` | `7,030,823` | `54fc732f250d222e99acc2eaab6ead61877178024dbe2c38db2f86a1c0fb794d` |
| `tv` (`v0.13.30`) | `Hongguo-0.13.30-tv-release-compatible-armeabi-v7a.apk` | `7,169,844` | `d8cb60468deb4a52a706ca09c293efd2f4686bc7feeb41264d2421e4f1e1dada` |
| `tvNative` (`v0.1.53`) | `HongguoNative-0.1.53-tvNative-release-compatible-arm64-v8a.apk` | `28,487,060` | `ef598b2f46dd2af3b6b2e37f1d8f59bce39f2e0685c9bdc6666c78b8418a6aa1` |
| `tvNative` (`v0.1.53`) | `HongguoNative-0.1.53-tvNative-release-compatible-armeabi-v7a.apk` | `28,279,869` | `85010faeeb967658ffbba054aae8c65d772cbb5953a63c3eaae87dff16c8275d` |

## 验证汇总

- **离线单测与行为契约**：
  - `PlayerHudTest`（79/79）+ `PlayerHudActivityTest`（104/104，`run-player-hud-tests.sh` -> `PLAYER_HUD_OK`）
  - `PlaybackAutoplayActivityTest`（9 组 / 26 项 -> `PLAYBACK_AUTOPLAY_ACTIVITY_OK`）
  - `PlaybackFailureActivityTest`（24 组 / 84 项，含 Issue #22 `805` 自动/硬解模式与同会话降级用例 -> `PLAYBACK_FAILURE_ACTIVITY_OK`）
  - `EpisodeResolverTest`（305/305）+ `EpisodeResolverTransportTest`（50/50，`run-episode-resolver-tests.sh`）
  - `GuestPlaybackResolverTest`（679 + 223，`run-guest-playback-resolver-tests.sh`）与 `GuestPlaybackIntegrationTest`（`low-res-guest-and-token-preview-upgrade` 及全部 28 个运行时用例通过）
  - `run-native-media-contract-tests.sh`（`SOURCE_LOOKUP_OK` 6/34、`NATIVE_LOOKUP_OK` 7/18、`SOURCE_RECOVERY_OK` 9/50）、`run-playback-progress-tests.sh`（9/24）、`run-dlna-ui-tests.sh`（74）、`run-browser-cast-ui-tests.sh`（25）、`run-iptv-player-hud-tests.sh`（39）
  - `npm run check:android`（66/66 + `ANDROID_PROJECT_OK`）、`npm run check:android:playback`（10 组 / 56 断言 -> `ANDROID_PLAYBACK_OK`）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）
- **安装包校验**：`lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease` 零错误通过；6 个手机/TV 包全部通过 `check-android-release.mjs`（10 项静态 + 实包核验），全部 8 个包通过 `apksigner verify`、`aapt dump badging` 与 GitHub 公开 Releases API 服务端 SHA-256 摘要及字节数 8/8 一致性校验。

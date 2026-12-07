# Android 0.13.25 手机版发行记录（2026-12-07，息屏听剧无 Surface 音频接管、音频焦点与可选自动听剧）

冻结源码：`036041c`（标签 `v0.13.25`，手机版提版至 `0.13.25 / code 148`）。本轮仅发手机版 3 个兼容签名正式包（`arm64-v8a`、`armeabi-v7a`、通用双架构），均在冻结源码上构建并通过 `lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease`、`aapt`、`apksigner` 与 `ANDROID_RELEASE_OK (11/11)` 校验（含全部 25 个模块资源与兼容证书 `3a883cc4…53ab` 一致性）；TV WebView 版无行为改动维持 `0.13.24 / code 147`（`android/update-tv.json` 不变），原生电视版 `tvNative` 维持 `0.1.48 / code 49`（`android/update-tvnative.json` 不变）。

> 致谢：本次息屏听剧增强吸收并致谢社区贡献者 `@ufxyufxy` 在 PR #5 中的思路与启发。

## 改动汇总

- **纯 Java 后台听剧策略状态机与持久化偏好**（`BackgroundAudioPolicy.java`、`PlayerOptions.java`）：
  - 抽离零 Android 依赖的 `BackgroundAudioPolicy` 统一管理自动听剧守卫（严格排除 TV、开关关闭、投屏、PiP / 正在进入 PiP、主动暂停、播完、缓冲未就绪与配置变更/销毁）、`VideoView →` 无 Surface 音频交接、后台切集直走无 Surface、回前台自动停服 vs 手动保持、锁屏倍速（暂停态恒 `0f`）、时长防归零以及 `AudioFocusTracker` 焦点/拔耳机状态机。
  - `PlayerOptions` 新增可选开关 `autoBackgroundAudio`（默认 `false`，原子 `.commit()` + 失败回滚）。
- **增强 `BackgroundAudioService` 音频基础能力**（`BackgroundAudioService.java`）：
  - 补齐 `AudioFocusRequest`（API 26+，兼顾低版本避免 `tvNative` `minSdk 17` `NewApi`）：来电等暂态失焦自动暂停并在重获焦点后自动恢复；导航/提示音 ducking 自动降音量至 `0.25f` 随后还原至 `1.0f`；永久失焦暂停且不误拉起。
  - 注册 `ACTION_AUDIO_BECOMING_NOISY` 在拔出有线耳机或断开蓝牙时自动暂停，防止外放。
  - 持有 Android 10+ `WIFI_MODE_FULL_LOW_LATENCY`（低版本 `WIFI_MODE_FULL_HIGH_PERF`）Wi-Fi 锁与 4 小时超时兜底 `PARTIAL_WAKE_LOCK`。
  - 修复锁屏 `PlaybackState` 同步真实倍速（暂停恒 `0f`）与按集保留有效 `METADATA_KEY_DURATION`。
- **解决默认 `VideoView` 切后台 / 熄屏断音与全场景适配**（`PlayerActivity.java`、`Media3VodLayer.java`、`SoftDecoder.java`、`MainActivity.java`）：
  - 开启「听剧」或触发自动听剧切后台（`onUserLeaveHint`）/ 熄屏（`ACTION_SCREEN_OFF` + `onPause`/`onStop` 非交互态兜底）时，将默认 `VideoView` 无缝交接给无 Surface `MediaPlayer`（`deselectTrack` 剥离视频轨），绕开 `VideoView.surfaceDestroyed()` 释放停播；Media3 模式同步通过 `setVideoDisabled(true)` 禁用视频轨省电。
  - 统一兼容红果缓存 mp4、离线 `content://` 下载与 25 个外部源 `SourceMediaProxy` 流（继续隔离写入 `SourceHistoryStore`，绝不污染红果 `LibraryStore`/云同步）；黑屏后台切集/连播与睡眠定时均完整生效。
  - 回前台 `onResume()` 无缝停掉纯音频并复用已就绪片源秒恢复视频画面，严格保留后台暂停态；`enterPipMode()` 增加 `enteringPip` 守卫防止小窗误触；长按底栏「听剧」可直调全局开关；`MainActivity.onCreate()` 补齐 `!isTaskRoot()` 守卫，后台听剧期间点桌面图标直回栈顶 `PlayerActivity`。
- **手机端设置入口**（`src/android/App.jsx`）：
  - 仅手机端（`!isTv`）在「关于 → 息屏听剧」与详情页「播放设置」暴露「切后台 / 熄屏自动听剧」开关（默认关闭），TV 与 `tvNative` 无侵入。

## 验证

- **离线单测与静态校验**：
  - `bash android/tests/run-background-audio-tests.sh`（`PASS BackgroundAudioPolicyTest checks=62`）；
  - `bash android/tests/run-player-options-tests.sh`（`PASS PlayerOptionsTest checks=155` + SDK35 全生产编译）；
  - `AdaptiveQuality`（17+51）、`PlaybackProgress`（9 组/24 项）、`PlayerHud`（84+65）、`PlaybackFailureActivity`（23 组/76 项）、`PlaybackAutoplayActivity`（9 组/25 项）、`npm run check:android`（66/66 + `ANDROID_PROJECT_OK`）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）全绿。
- **构建与发布校验**：`npm run build:android:ui`、`lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease`（`minSdk 17` 零 `NewApi`）及 3 个兼容签名手机正式包 `ANDROID_RELEASE_OK (11/11)`（对比 `0.13.24` 兼容证书一致）全绿。
- **静音手机模拟器（`phone36` API 36，`-no-audio` + `STREAM_MUSIC = 0`）真剧端到端实测**：
  - 真实红果短剧《灵葫仙缘：凡夫问道》（默认 `decoder=auto` 系统 `VideoView` 模式）：验证「关于」开关默认关闭且开启后持久写入 `player_options.xml`；
  - 按 Home 切后台自动以 `FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK`（`uidState: TOP`）拉起 `BackgroundAudioService`，持有 `PARTIAL_WAKE_LOCK` + `WifiLock(type=4, LOW_LATENCY)` 并申请 `USAGE_MEDIA/CONTENT_TYPE_SPEECH` 音频焦点，无 Surface 持续推进（`20.2s → 21.9s → 24.9s → 47.5s`）；
  - 后台 `MediaSession` 暂停后切至 `STATE_PAUSED` / `speed=0.0`，点通知卡片回前台自动停服、释放焦点、画面恢复至 `00:47 / 02:24` 并保持暂停态；主动暂停后按 Home 不触发听剧；
  - `KEYCODE_SLEEP` 熄屏自动转纯音频，黑屏状态下 `dispatch next` 自动拉取并推进第 2 集（`6.4s → 9.4s`），亮屏回前台自动停服并无缝恢复画面；
  - 点击「小窗」进入真实 PiP（`mode=pinned`）期间 `BackgroundAudioService` 未被触发；全程 `logcat` 零崩溃与零 `ForegroundServiceStartNotAllowedException`（验收完毕已关机）。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.25/code148（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.25/Hongguo-0.13.25-phone-release-compatible-arm64-v8a.apk) | `6cee862064bfe56f4debc5bd281d798f2accea9a727472f32e22431692f76ea7` | 6858163 |
| [phone 0.13.25/code148（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.25/Hongguo-0.13.25-phone-release-compatible-armeabi-v7a.apk) | `cfc19d52e4a7c9e315e7362ffc68c4dc45bc454cc4e4fd7e866c2da19a380469` | 6997184 |
| [phone 0.13.25/code148（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.25/Hongguo-0.13.25-phone-release-compatible.apk) | `9529af96e60acd7c84c4ee25e3155cbac3c176d736e17ea47553370daadba4af` | 8770235 |

全部 3 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物及 `android/update-phone.json` 完全一致；`android/update-tv.json` 维持 `0.13.24`、`android/update-tvnative.json` 维持 `0.1.48` 不变。

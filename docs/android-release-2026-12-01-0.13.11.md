# Android 0.13.11 / tvNative 0.1.43 发行记录（2026-12-01，全端播放进度保存与续播修复）

冻结源码：`131ebd3`（标签 `v0.13.11` 与 `v0.1.43`，修复全端红果播放进度丢失、自动切集清零、首页「继续观看」过滤过严、游客态云探测竞态导致 `tvNative` 详情页卡死「读取记录…」、libVLC 软解续播与落盘缺失，以及桌面新版壳 `main-android.js` 续播失效；手机 / TV WebView 提版 `0.13.11 / code 134`，原生电视 `tvNative` 提版 `0.1.43 / code 44`）。本轮同步发布手机版、TV WebView 版与原生电视版共 8 个兼容签名安装包，均在冻结源码上构建并通过证书兼容性校验与 `lintVital`。

## 内容

- **消除游客态前台云探测竞态**（`AccountSync.java`、`OfficialWebAccount.java`）：
  - `AccountSync.foreground()` 仅在已登录且云端未就绪时触发 `probeWeb()`；`OfficialWebAccount.probeCloud()` 在未登录（`profile == null`）时直接返回，且探测失败仅在之前已就绪时递增 `cloudGeneration`。彻底消除未登录时每次返回前台触发 `official_web_cloud_probe_rejected` 并取消 `TvDetailActivity.refreshLibrary()`（导致原生电视详情页主按钮永久卡死在置灰「读取记录…」）及与 WebView 读库竞态的问题。
- **修复自动连播、手动切集、Surface 销毁回零与退出丢盘**（`PlayerActivity.java`、`LibraryStore.java`、`SourceHistoryStore.java`）：
  - `onCompletion` / `softHost.onSoftEnded` 在自动连播切换至下一集前立即同步落盘目标下一集；手动换集亦立即记录目标集，不再因在加载/缓冲窗口内按返回把观看历史清回「上一集 · 0:00」。播完最后一集时保留完整时长 `dur` 以准确识别「已看完」，重播时仍自动从 `00:00` 起播。
  - 新增 `safeCurrentPosition()`、`safeDuration()`、`pendingSeekTarget`、`lastKnownDuration`，防止 `VideoView` 退出销毁返回 `pos=0, dur=-1` 或初始 `seekTo` 未完成时以 `0` 覆写已存进度。
  - `LibraryStore.history()` 与 `SourceHistoryStore.record()` 支持同步 `.commit()` 刷盘；`exitPlayer()`、`onPause()`、`onSaveInstanceState()` 统一走 `flushProgress()`，确保强杀或断电不丢最后进度。
- **首页「继续观看」阈值适配短剧时长**（`src/android/App.jsx`）：
  - 将 `continueRows` 显示条件由 `positionMs > 30_000` 调整为 `((index || 1) > 1 || positionMs >= 3_000) && !completedEpisode(row)`，60–90 秒短剧观看 3 秒或进入第 2 集起即在手机与 TV 首页展示「继续观看」。
- **`tvNative` libVLC 软解续播与落盘修复**（`SoftDecoder.java`、`VlcSoftLayer.java`）：
  - 将初始 `startAtMs` 延后至 `MediaPlayer.Event.Playing` / `LengthChanged` 生效后执行，修复启动前 `setTime()` 被 libVLC 忽略导致从头重播；补充暂停、进度条拖动结束与退出 `stop()` 主动刷盘，`onSoftProgress` 保留真实总时长并同步 `lastGoodPosition` / `resumeAt`。
- **TVBox 播放器未就绪覆盖保护**（`TvBoxPlayerActivity.java`）：
  - 在 `STATE_IDLE` 且存在未落地的待续播 `pendingSeekMs` 时阻止暂停/退出以 `0` 覆写进度。
- **桌面新版壳 (`main-android.js`) 续播与历史修复**（`src/native/android-bridge.js`、`desktop-android-player/player.html`）：
  - `play` 桥接按当前分集附加已存 `resumeMs`，保留封面字段并补齐 `removeHistory` / `clearHistory`；修复 `applyInitialSeek()` 毫秒与秒单位错配，补齐暂停、返回、Esc、`beforeunload` 与连播切集落盘。

## 验证

- 离线单测与门禁：
  - `android/tests/run-playback-progress-tests.sh`（`PlaybackProgressHarness`）：**9 组 / 24 项通过**（新增 Surface 回零保护、初始 Seek 保护、终集完成态与同步 `flush` 校验）。
  - `android/tests/run-official-account-flow-tests.sh`：**17 组 / 107 项 + `OfficialSessionStore` 13 项通过**。
  - `android/tests/run-iptv-tests.sh`（`IptvTest`）：**205 / 205 通过**；`android/tests/run-tvbox-core-tests.sh`（`TvBoxCoreTest`）：**101 / 101 通过**；`npm run check:android`：**62 / 62 通过** + `ANDROID_PROJECT_OK`；`check-android-history-view` + `check-android-account`：**14 / 14 通过**；`scripts/check-android-browser-receiver.mjs`：**9 组 / 48 项通过**。
  - 桌面端：`check-watch-history-backend`（6/6）+ `check-watch-history-integration`（12/12）+ 新版壳进度与续播自动化校验（14/14）全绿。
  - `lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease` 零报错；6 个手机/TV 兼容签名正式包经 `check-android-release.mjs --compatible-with`（对比 `0.13.10` 同端正式包）均全项通过，签名证书 `3a883cc4…53ab` 一致。
- 静音模拟器真机实测（随机红果真实剧集，全程静音，测试结束全部关机清理）：
  - **Phone (`phone36`)**：已有 `0:10` 观看记录立刻展示于首页「继续观看」并续播至 `01:37`；按下一集后 1s 内立即返回并冷启，稳定保留「第 2 集 · 0:00」；`logcat` 零 `official_web_cloud_probe_rejected`。
  - **TV WebView (`tv34_dpad`)**：观看《少夫人来自东北3》第 1 集 `00:07` 返回首页即显示「继续观看 · 第 1 集 0:07」；续播至片尾自动切第 2 集后返回并冷启，仍稳定保留「看到第 2 集 · 0:04」；`logcat` 零 `official_web_cloud_probe_rejected`。
  - **Native TV (`tvNative`, `tv34_dpad`)**：观看《初见玫瑰》第 1 集 `00:08` 按返回，详情页立刻显示可用「继续第 1 集」与「1 续看」（不再卡死「读取记录…」），历史精确保存 `0:09`，冷启后成功从 `00:09` 续播至 `00:14`。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.11/code134（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.11/Hongguo-0.13.11-phone-release-compatible-arm64-v8a.apk) | `f6d9826a09701f6eb2885ebabf8da745538fe6cf2ec8d225143371457cad64c5` | 6620156 |
| [phone 0.13.11/code134（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.11/Hongguo-0.13.11-phone-release-compatible-armeabi-v7a.apk) | `11700bbc55e87903cd992983d13bf25a7045868a6afcc5566b9e7160df865e28` | 6759177 |
| [phone 0.13.11/code134（通用多架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.11/Hongguo-0.13.11-phone-release-compatible.apk) | `a70c0a95839210e7d48908297d04cab6a8db2f7ce644c2bd24851e5452cc7b42` | 8532228 |
| [tv 0.13.11/code134（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.11/Hongguo-0.13.11-tv-release-compatible-arm64-v8a.apk) | `0491bf940e8a5fc125cf1965262f645178abf9ee683ed98b75a4394d9b339101` | 6612780 |
| [tv 0.13.11/code134（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.11/Hongguo-0.13.11-tv-release-compatible-armeabi-v7a.apk) | `a7b05520d60313c35ec7e62b699601682ce242d9aea4b93c5b1b9e41e8eec8e4` | 6751797 |
| [tv 0.13.11/code134（通用多架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.11/Hongguo-0.13.11-tv-release-compatible.apk) | `ca3af0019a5b18b4f53a8a51c7fec03441ff321ad0166ad31c1ddd003e1b8342` | 8524848 |
| [tvNative 0.1.43/code44（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.1.43/HongguoNative-0.1.43-tvNative-release-compatible-arm64-v8a.apk) | `4d5ac26a4bf71c0489cca533b47f2a995093a43565d8732ead742a4b1cf31db7` | 48431634 |
| [tvNative 0.1.43/code44（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.1.43/HongguoNative-0.1.43-tvNative-release-compatible-armeabi-v7a.apk) | `afa3a0e0f1e543cb0d7cf5f823e81cd9bdfba53a860a93158afae84681b9212e` | 44671087 |

全部 8 个资产均已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物及 `android/update-{phone,tv,tvnative}.json` 完全一致。

## 限制

- `webos/js/app.js` 为早期演示原型，本身未接入观看历史持久化，本轮未作改动。
- 桌面新版壳（`main-android.js`）续播与历史落盘已合入源码并通过自动化端到端校验，本轮仅发布 Android 三端安装包（未打桌面安装包）。

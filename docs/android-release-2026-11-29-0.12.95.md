# Android 0.12.95 发行记录（2026-11-29，手机切其他 App 投屏自动下一集修复）

冻结源码：`8534a46`（功能提交 `56ce581` + 0.12.95/code118 提版）。两个安装包均在 `8534a46` 的干净工作树中构建。`tvNative` 本轮无改动，维持 `0.1.42 / code 43`。

## 内容

- **后台纯 Java 取源**（`HongguoApplication.java`）：应用启动时挂载 `PlaybackSources.attachNative(RegisteredPlaybackLookup::resolve)`，使 `DlnaCastService`、`BrowserCastService` 及后台下载不再回落至 `MainActivity` 的 WebView（`window.__androidAppResolve`）。解决手机进入播放器或切到其他 App 后 WebView 暂停/挂起导致第 4 集及之后或高画质分集取源超时、无法切集的问题。
- **DLNA 后台延迟轮询片尾判定与系统时钟**（`DlnaSession.java`、`DlnaCastService.java`、`BrowserCastService.java`）：
  - 结合实机 TCL/雷鸟电视（`FF 75S365C-33CE`，`Platinum/1.0.5.13`）播完后约 0.4s 立即退出并清零 `TrackURI`/`RelTime`/`TrackDuration` 的行为，新增 15 秒窗口内的壁钟推进片尾判定（`isProjectedNearEnd`，需两次连续终态确认；中途手动停止、超时盲区、反向正进度与外源 URI 仍严格拦截）。
  - 投屏调度时钟由 `System.nanoTime()` 改为 `SystemClock.elapsedRealtime()`，避免 CPU 休眠导致时间差失真。
- **前台服务保活加固**（`android/app/src/phone/AndroidManifest.xml`、`DlnaCastService.java`、`BrowserCastService.java`、`CastMediaControls.java`）：
  - 投屏前台服务类型升级为 `connectedDevice|mediaPlayback`（新增 `FOREGROUND_SERVICE_MEDIA_PLAYBACK` 与 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`），通知补齐 `CATEGORY_TRANSPORT`。
  - 首次提升为前台服务后，后台切集/状态变更改为 `NotificationManager.notify(...)` 更新通知，不再重复调用 `startForeground(...)` 触发 Android 14+ / OEM 后台限制。
- **一键后台保活与诊断补齐**（新增 `CastBackgroundGuard.java`，更新 `PlayerActivity.java`）：
  - 「投屏中」管理菜单与「投屏诊断」新增「后台保活：关闭省电限制」一键跳转系统电池优化豁免页；投屏连接时若电池省电仍受限，弹出一次性非阻塞提示。
  - 「投屏诊断」新增电池省电放行状态与通知权限状态，便于真机排障；同时修正 `castStatusDetail` 断开文案与 `DlnaUiTest` 一致。

## 验证

- 离线测试：`DlnaSessionTest` 188 项（新增后台延迟清零 URI、同 URI 清零临界窗口及 4 组防误跳守卫）、`DlnaSessionDiagnosticsTest` 27 项、`DlnaSessionFileTest` 19 项、`DlnaAutoplayCompatibilityTest` 26 组 94 项、`DlnaPausedEofCompatibilityTest` 10 组 162 项、`DlnaIntegrationTest` 55 项、`DlnaServiceLifecycleTest` 24 项、`DlnaPrefetchTest` 10 组 73 项、`BrowserCastSessionTest` 220 项、`DlnaUiTest` 74 项、`BrowserCastUiTest` 25 项、`CastPlaylistSourceTest` 93 项、`check-android-browser-receiver.mjs` 8 组 42 项、`npm run check:android` 56 项、`lintVitalPhoneRelease`、`lintVitalTvRelease` 均通过。
- 发行校验：手机与 TV 兼容包 `check-android-release.mjs --compatible-with` 对比 0.12.94 各 10/10，签名证书 `3a883cc4…53ab` 与 0.12.94 一致；`aapt` 确认手机包 `foregroundServiceType=0x12`（`connectedDevice|mediaPlayback`）及新增权限完整。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.12.95/code118](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.95/Hongguo-0.12.95-phone-release-compatible.apk) | `266b657a165ad6842466a1206252d8a7efcfd520bbc0050bcb159f419e7dce6d` | 2773366 |
| [tv 0.12.95/code118](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.95/Hongguo-0.12.95-tv-release-compatible.apk) | `d4c4d49f908d8f74cce5b9622dee812807961bf900a0f9549314079fbf1bb479` | 2773110 |

两个包均已匿名整包下载回读，SHA256 与冻结构建产物一致。

## 限制

- 本轮未在实体手机上做切 App 投屏连播验收（当前未连接手机 ADB）。
- 国产 ROM（HyperOS/MIUI、ColorOS、OriginOS、HarmonyOS 等）若未将红果设为电池「无限制」，系统仍可能冻结后台进程；首次投屏建议通过「投屏中 → 后台保活」放行省电限制。
- TV WebView 包随版本号同步提升；32 位电视芯片的 SDK 子进程适配改动另行暂存，未合入本版。

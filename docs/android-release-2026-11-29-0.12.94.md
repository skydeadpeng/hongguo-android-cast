# Android 0.12.94 发行记录（2026-11-29，投屏后台切集与断线重连）

冻结源码：`34f8ef9`（功能提交 `31e4aa5` + 0.12.94/code117 提版）。两个安装包均在 `34f8ef9` 的干净工作树中构建。`tvNative` 本轮无改动，维持 `0.1.42 / code 43`。

## 内容

- **锁屏 / 通知栏切集**（新增 `CastMediaControls.java`）：DLNA 投屏与浏览器投屏都接入系统 `MediaSession` 和 `MediaStyle` 通知。媒体卡片显示剧名、设备、集数（如 `3/60 集`）和连播状态，按钮有上一集、播放/暂停、下一集、停止投屏；蓝牙耳机、车机媒体键也走同一套回调。通知按内容变化才重发，避免进度推进触发系统限流。
- **后台保活**（`DlnaCastService.java`、`BrowserCastService.java`）：前台服务叠加活跃 `MediaSession`；Android 10 及以上 Wi-Fi 锁改为 `WIFI_MODE_FULL_LOW_LATENCY`（原 `WIFI_MODE_FULL_HIGH_PERF` 在新系统上已废弃）。`onStartCommand` 新增上一集/播放暂停/下一集动作；停播后迟到的动作不会让前台服务复活。
- **DLNA 断线被动重连**（`DlnaSession.java`）：连续 3 次取不到电视状态仍按原规则标记断开、不误跳集；之后按 10s → 15s → 22.5s → 30s 退避做只读状态探测，电视仍在播本次片源就恢复轮询并重新启用片尾自动下一集。电视已换成别的媒体、或断开期间已停止，都不会自动切集。播放器里的断开提示同步改为「后台自动重连中」。
- 21 个外部影视来源仍不支持投屏（本地回环代理 + HLS），本版未改。

## 验证

- 离线测试：`DlnaSessionTest` 165 项（新增后台重连续播、电视切走、盲区停止 3 组）、`DlnaServiceLifecycleTest` 24 项（新增通知栏播放暂停/下一集/上一集与停播后迟到动作）、`DlnaSessionDiagnosticsTest` 27 项、`DlnaSessionFileTest` 19 项、`BrowserCastSessionTest` 220 项、`SourcePlaybackSessionsTest` 43 项、`npm run check:android` 56 项、`lintVitalPhoneRelease` 均通过。
- 发行校验：手机与 TV 兼容包 `check-android-release.mjs` 各 10/10，签名证书 `3a883cc4…53ab` 与 0.12.93 一致；解包确认 dex 含 `CastMediaControls` 与新动作（dex 比 0.12.93 大约 9 KB，APK 字节数相同是压缩对齐巧合，SHA256 不同）。
- 模拟器（`emulator-5554`，Android 16，全程静音，素材为首页随机选取的红果短剧《痴爱如故》）：
  - 调试包：开启浏览器投屏后按 Home 退到后台，下拉通知栏出现媒体卡片（上一集 / 播放 / 下一集 / 停止投屏）；后台点下一集由 `2/60` 切到 `3/60`；点停止投屏后 `MediaSession` 与前台服务全部释放。
  - 发行包：覆盖安装后首次冷启动出现一次「首页启动未完成 · timeout」，当时模拟器负载 16.9、内存吃满并使用约 600 MB 交换区；点重新加载 6 秒进入首页，随后强杀冷启动 3 秒进入首页。本版未改首页启动链路，判断为模拟器负载所致。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.12.94/code117](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.94/Hongguo-0.12.94-phone-release-compatible.apk) | `02f7182e89b145e7d6a1a543c2dd129a9252d1d21ef84c712ecabdac48ed954e` | 2773282 |
| [tv 0.12.94/code117](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.94/Hongguo-0.12.94-tv-release-compatible.apk) | `00c58bfecfa87223cc106f667e94bb23e864e1f378203b52531f371b21108c9d` | 2773110 |

两个包均已匿名整包下载回读，SHA256 与冻结构建产物一致。

## 限制

- 没有真实 DLNA 电视，DLNA 断线重连只经离线测试验证；模拟器实测的是浏览器投屏的通知栏切集。
- 国产系统（MIUI/HyperOS/ColorOS/鸿蒙等）可能仍会冻结后台，需要把红果的电池策略设为「无限制」。
- TV WebView 包随版本号同步提升，投屏服务只在手机包内，TV 包功能不变。
- 未在实体设备上验收。

# Android 0.13.0 发行记录（2026-11-30，32 位 SDK 子进程自愈、播放器手势与画面比例、21 源聚合搜索与续播记录）

冻结源码：`85973c0`（标签 `v0.13.0`，落地 32 位 SDK 子进程自动重启恢复与更新最速线路记忆、手机播放器手势操控与手机/TV 画面比例切换、21 源全源并发聚合搜索与外部源独立本地续播记录，并提版 `0.13.0 / code 123`）。6 个安装包均在冻结源码上构建并通过兼容证书校验。`tvNative` 本轮无改动，维持 `0.1.42 / code 43`。

## 内容

- **32 位 SDK 子进程自动拉起与更新最速线路记忆**（`SdkDigestBridge.java`、`SdkAssets.java`、`SdkPlaybackClient.java`、`UpdatePolicy.java`、`AppUpdater.java`）：
  - 32 位电视 / 盒子低内存清理（LMK）杀死空闲 `libhongguo_sdkx.so` 子进程导致管道断开时，自动回读本地已缓存并经 SHA-256 校验的 `libmetasec_ml.so` 重启子进程（最多 2 次），不在 32 位 Java 堆常驻 4.5 MB 副本；调用超时或镜像故障仍立即退役。首次冷启动 SDK 准备预算放宽至 14s。
  - 应用内更新器持久化最近成功线路 `preferred_route`，下次拉取更新清单与下载安装包优先走该线路，同时代理连接超时收敛至 4.5s、清单单代理预算 6s。
- **手机手势操控与画面比例切换**（`PlayerGestures.java`、`PlayerActivity.java`）：
  - 手机端支持长按（≥450ms）临时 2.0× 倍速（松手/取消/`onPause` 立即恢复原速且不写入默认设置）、双击（≤260ms）暂停/继续、横向拖动进度（半透明 HUD 胶囊预览）、左 26% 边上下滑调亮度、右 26% 边上下滑调音量、中区 48% 上下滑切集，完整保留点击即隐/唤出控制栏。
  - 手机顶部栏与 TV 选项栏新增「适应 ↔ 铺满」等比居中裁切放大（上限 2.2×），在切集、分辨率变化与横竖屏切换时自动重新应用。
- **21 源全源并发聚合搜索、记住上次来源与外部源独立续播**（`SourceHistoryStore.java`、`SourceService.java`、`android-sources.mjs`、`SourcesDesktop.jsx`、`android-sources.css`）：
  - 影视来源页顶部新增 4 路并发「全源聚合搜索」（单源 15s 超时、结果流式呈现、按来源芯片筛选、点入详情返回后保留搜索结果）。
  - 独立 `SharedPreferences`（`android-source-history-v1`，最多 40 条）保存外部来源观看进度，与红果官方 `LibraryStore` 及云同步完全隔离；首页展示「继续观看（外部来源）」横滑卡片（支持单条删除与清空），详情页提供「继续播放第 N 集 · MM:SS」主按钮与当前集高亮，同步修复外部源启动播放未传递 `coverUrl` 的问题。
  - 自动记忆上次浏览的外部来源，在全部来源页提供「继续上次 · <源名>」快捷入口。

## 验证

- 离线单测：`PlayerGesturesTest`（38/38）、`UpdatePolicyTest`（85/85）、`PlayerHudActivityTest`（84/84）、`PlayerHudTest`（65/65）、`MobileLayoutTest`（2314 断言）、`RegisteredPlaybackModel` 全通过、`npm run check:android`（57/57）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）。
- 构建与 Lint：`phone` / `tv` / `tvNative` 全风味编译通过，`lintVitalPhoneRelease` 与 `lintVitalTvRelease` 零报错。
- 真实 DOM 双端验收（无头 Chrome TV 1280×720 与手机 390×844）：全源聚合搜索、按源筛选、外部源继续观看/续播/删除清空、分层返回键与记住上次来源全通过，零横向溢出、零报错。
- 静音模拟器真剧实测（`phone36`、`-no-audio` + `STREAM_MUSIC=0`）：随机选取红果真实短剧《重生高三，请停止你的魅力输出》（非彩条），确认 SDK 播放出画面、顶部栏「适应 ↔ 铺满」切换无遮挡、横滑拖进度/双击暂停/长按 2× 松手复原 `1×` 均无崩溃，`SourceService` 返回 21 源与 `history` 接口正常。
- 发行校验：手机与 TV 共 6 个安装包 `check-android-release.mjs --compatible-with` 对比 `0.12.99` 各 10/10，签名证书 `3a883cc4…53ab` 一致。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.0/code123（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.0/Hongguo-0.13.0-phone-release-compatible-arm64-v8a.apk) | `38301feef3ca1da7bffc44cf8a391a6b9d1a9e65bcd178ead569e687bf24d5fb` | 2773878 |
| [phone 0.13.0/code123（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.0/Hongguo-0.13.0-phone-release-compatible-armeabi-v7a.apk) | `627b08ef3dc36121ead2940c662c23c3bc4c4865dd9121b5430fbd77dde7af6d` | 2960949 |
| [phone 0.13.0/code123（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.0/Hongguo-0.13.0-phone-release-compatible.apk) | `6442ca95b30a1a92121fbb49f682fd39cab4dff1a5a98f95ce2ce8b94503a30a` | 2969874 |
| [tv 0.13.0/code123（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.0/Hongguo-0.13.0-tv-release-compatible-arm64-v8a.apk) | `0e1511a10bacfb896d36471d9bde1fe32e15e6572e43349bad838c5984a10aa4` | 2770150 |
| [tv 0.13.0/code123（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.0/Hongguo-0.13.0-tv-release-compatible-armeabi-v7a.apk) | `8a649d3ead31e869d52d55dcc21dbb4711c4ecef9916ed3513838716f03a6a6c` | 2957217 |
| [tv 0.13.0/code123（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.0/Hongguo-0.13.0-tv-release-compatible.apk) | `0d350ff25e0a1c6fb64edc0b34e71073a9e554fed058e044871dbea007f10674` | 2966142 |

全部 6 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物完全一致。

## 限制

- 外部影视来源观看记录仅存于本机独立存储，不参与红果官方账号云同步，也不支持外部源下载、收藏与 DLNA 投屏。
- 本机网络下 `release-assets.githubusercontent.com` 夜间直连限速严重，已以 GitHub 公开 API 服务端 `sha256` 摘要及匿名直链响应校验替代全量 6 包直连下载。
- 原生电视版 `tvNative` 保持专注红果短剧，维持 `0.1.42`。

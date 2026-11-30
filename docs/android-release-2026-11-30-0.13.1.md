# Android 0.13.1 手机版发行记录（2026-11-30，21 个外部影视来源 DLNA 与浏览器投屏）

冻结源码：`ad1a228`（标签 `v0.13.1`，在手机端为全部 21 个内置影视来源接入 DLNA 电视投屏与浏览器接收，提供「代理直投 / 转 MP4 兼容」双模式，并提版 `0.13.1 / code 124`）。本轮仅发手机版 3 个安装包（`arm64-v8a`、`armeabi-v7a`、`universal`），均在冻结源码上构建并通过兼容证书校验；TV WebView 无改动，维持 `0.13.0 / code 123`；`tvNative` 无改动，维持 `0.1.42 / code 43`。

## 内容

- **21 源手机投屏核心链路**（`SourceCastProxy.java`、`SourceCastRemuxer.java`、`SourceCastSource.java`、`SourceService.java`、`DlnaMediaServer.java`、`DlnaControl.java`、`DlnaService.java`、`DlnaSession.java`）：
  - **代理直投（默认）**：手机端启动局域网 HLS 本地代理（`/ext/<64位随机token>/...`），透明重写分片地址、剥离上游 `#EXT-X-KEY` 并按需执行 AES-128 解密，同时补充源站鉴权头与 `Referer`（不向外暴露真实上游链接），实现秒开与低存储占用。
  - **转 MP4 兼容模式**：面向不支持 HLS 的老旧 DLNA 电视，后台拉取解密分片并由 Android 原生 `MediaExtractor + MediaMuxer` 无损转封装为标准 ISO MP4（支持 HTTP 206 Range 拖动），在投屏选设备或「投屏中」菜单内可一键切换。
  - **后台持久取源与独立会话**：`SourceService` 升级为进程级共享实例，并在已缓存详情命中当前集时复用详情，避免切集或切后台反复刷新；外部源投屏遵循单集会话与独立续播存储（`SourceHistoryStore`），与红果官方 `LibraryStore` / 云同步完全隔离，不执行红果分辨率校验与多集预取。
- **浏览器接收页离线 HLS 播放与安全约束**（`BrowserCastServer.java`、`assets/cast/receiver.js`、`assets/cast/hls.light.min.js`）：
  - 内置轻量 `hls.light.min.js`（零外链依赖，局域网离线可用），自动适配 Safari 原生 HLS 与 Chrome / Edge MSE 解码；CSP 收敛至 `media-src 'self' blob:`。
- **交互入口与安全收口**（`PlayerActivity.java`、`AppUpdater.java`、`src/android/App.jsx`）：
  - 手机播放器外部源界面开放「投屏」与「投屏模式」切换入口，接入既有 `MediaSession` 锁屏/通知栏控播与自动下一集；`AppUpdater` 仅对正式官方包名开放更新。

## 验证

- 离线单测与校验：
  - `scripts/run-source-cast-tests.sh`：`SourceCastProxyTest`（31/31）+ `ExternalQueueConnectTest`（5/5）全通过。
  - `check-android-browser-receiver.mjs`（8 组 / 42 项）、`check-android-source-proxy.mjs`（通过）、`npm run check:android`（57/57 + `ANDROID_PROJECT_OK`）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）全通过。
- 构建与 Lint：`lintVitalPhoneRelease` 与 `compileTvReleaseJavaWithJavac` 零报错。
- 静音模拟器实机端到端验收（`phone36`、`-no-audio` + `STREAM_MUSIC=0`，覆盖苹果CMS 与加密源）：
  - **魔都资源**（MacCMS HLS）：验证 1,794 个分片全部重写为局域网代理路径，零上游地址泄漏。
  - **黄果视频**（`huangguo-video`，AES-128 + `X-Preview-Token`，真实剧集《赛博之城：我的名字叫温格》）：
    - 浏览器投屏「代理直投」：校验 `/`、`hls.js`、strip `#EXT-X-KEY`、`/seg/0.ts`（`0x47` 同步字节）及 `ffprobe`（`1280×720 H.264 + AAC` MPEG-TS）；实测 Android Chrome 后台前景服务运行下流畅解码出画面且停止干净。
    - 浏览器投屏「转 MP4 兼容模式」：71 分片无损封装为 `63,177,341 B` ISO MP4（`ftypmp42`），HTTP 206 Range 与 `ffprobe` 验证 `1280×720 H.264 + AAC`、时长 `430.458s`（与原集 07:10 一致）。
    - 自建 `MockDmr` DLNA 验证双模式 SSDP 发现、SOAP `SetAVTransportURI` + `Play` 与媒体抓取。
    - 真实第三方 **Kodi 21.3**（Platinum UPnP DMR，与 TCL/雷鸟/海信同栈）：实测 SSDP 发现并在「代理直投」（`12,548,141 B`、13 解密分片、上游失败 `0`、进度实时递增）与「转 MP4 兼容模式」（`13,028,066 B` HTTP 206）均全屏硬件解码出画面。
    - 真实第三方 **YAACC 6.0.0**（Cling/jUPnP）：实测 SSDP 发现、DIDL-Lite HLS 解析与 `SetAVTransportURI` / `Play` 接收。
    - 隔离性核对：外部源投屏结束后「我的追剧」仍为 `追剧 (0) / 观看历史 (0)`。
- 发行校验：3 个手机安装包 `check-android-release.mjs --compatible-with` 对比 `0.13.0` 各 10/10，签名证书 `3a883cc4…53ab` 一致。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.1/code124（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.1/Hongguo-0.13.1-phone-release-compatible-arm64-v8a.apk) | `6c5dad9754874b572171b7f9c9a9799280f4da0fa756d5599f97188319e85b3d` | 2919835 |
| [phone 0.13.1/code124（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.1/Hongguo-0.13.1-phone-release-compatible-armeabi-v7a.apk) | `e3b72a93cb456643840f1e298f82b140107a3a7ab483253a40aaa3b0a8e726c6` | 3106906 |
| [phone 0.13.1/code124（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.1/Hongguo-0.13.1-phone-release-compatible.apk) | `1a87d7523219d29fa8d65e40a8a779515a77d7e2ba0b679346bdbd08950fb6c1` | 3115831 |

全部 3 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物完全一致。

## 限制

- 本轮仅升级手机版（`android/update-phone.json` 切至 `0.13.1`）；TV WebView 版无改动维持 `0.13.0`（`android/update-tv.json` 不变），原生电视版 `tvNative` 维持 `0.1.42`。
- 外部影视来源观看记录仍仅存于本机独立存储，不支持下载与收藏；部分苹果CMS 采集源受海外 IP 屏蔽限制，实际投屏可用性取决于当前网络环境下片源本身的可播性。
- 已在模拟器真机级第三方 DMR（Kodi 21.3 / YAACC 6.0.0）与 Android Chrome 浏览器接收端验证通过，尚未在多品牌物理电视硬件与 Safari→Apple TV 隔空播放硬件上逐台实测。
- 本机网络下 `github.com` 直链下载存在路由器间歇重置，已通过 GitHub 公开 Releases API 服务端 `sha256` 摘要与精确字节数完成核对。

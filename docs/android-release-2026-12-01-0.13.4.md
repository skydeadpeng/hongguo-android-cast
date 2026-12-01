# Android 0.13.4 发行记录（2026-12-01，手机 + TV WebView 接入 TVBox 订阅与 Media3 播放子系统）

冻结源码：`499d310`（标签 `v0.13.4`，在手机与 TV WebView 端接入完整 TVBox 订阅、多引擎解析、局域网扫码推源、独立隔离存储与 Media3 全屏播放/手机投屏子系统，并提版 `0.13.4 / code 127`）。本轮同步发布手机版与 TV WebView 版共 6 个安装包（各含 `arm64-v8a`、`armeabi-v7a`、`universal`），均在冻结源码上构建并通过兼容证书校验；原生电视版 `tvNative` 零新增依赖且无改动，维持 `0.1.42 / code 43`。

## 内容

- **按需入口、完全隔离存储与 `tvNative` 零依赖隔离**（`android/app/build.gradle`、`src/tvbox/java/**`、`src/tvNative/.../TvBoxHook.java`、`TvBoxStore.java`、`TvBoxPage.jsx`、`tvbox.css`、`App.jsx`）：
  - 在「关于 → TVBox → 显示 TVBox」提供独立开关（默认关闭）；开启后手机底部导航（7 项零溢出）与 TV 左侧导航直达「TVBox」，全面适配遥控器方向键、返回键逐层回退与旧版 TV WebView 焦点/海报比例兼容。
  - 全部配置、多仓、收藏、续播进度、网盘凭证与 Jar/JS 缓存均存储在私有目录 `files/tvbox/` 下，绝不读写红果 `LibraryStore`、`AccountTokenVault` 或官方云同步。
  - `tvNative` 通过空实现 `TvBoxHook` 完全隔离，不含 Media3 / QuickJS / Gson / ZXing 及任何 `TvBox*` / `catvod` 类或原生库。
- **多仓配置解包与多引擎站源体系**（`TvBoxConfigLoader.java`、`TvBoxStandardSite.java`、`TvBoxRuleEngine.java`、`TvBoxJsEngine.java`、`TvBoxJarLoader.java`、`TvBoxSniffer.java`、`TvBoxEngine.java`）：
  - 支持单仓 / 多仓 / 嵌套仓库 URL、粘贴 JSON 与 SAF 本地文件导入；支持注释/尾逗号 JSON、图片伪装 `**Base64`、TVBox AES-128-CBC 十六进制加密配置与中文 IDN 域名 Punycode 规范化，GitHub 源自动走镜像加速，配置内 `lives` 支持一键同步至内置「直播（IPTV）」页。
  - 覆盖苹果CMS XML/JSON（`type 0 / 1`）、远程云 API（`type 4`）、无代码规则源（`XBPQ` / `XYQHiker` / `XPath` / `AppYsV2`，支持链式多锚点 `a&&b&&c`）、QuickJS 沙箱源（`drpy2` / CatVod ESM JS，带 6 站点 LRU 上限、失败资源回收与 Promise 支持）及可选远程 `.jar` 爬虫（默认关闭，需弹窗安全确认开启；线程安全实例化，兼容 `com.github.catvod.*` ABI 与 `127.0.0.1:9978/proxy` 206 Range 协议）。
  - 支持单站/全站并发搜索、同片换源搜、多维筛选，以及收藏/历史封面经 `/tvbox-img` 代理加载以符合严格 WebView CSP。
- **局域网扫码推源与网盘 4K 凭证**（`TvBoxLanPushServer.java`、`TvBoxQr.java`、`TvBoxBridge.java`）：
  - 内置 ZXing 二维码与一次性随机口令局域网推送服务，手机扫码可便捷推送单仓/多仓 URL、JSON、夸克/UC/阿里/115/百度/PikPak 网盘凭证或单条直链播放。
- **独立 Media3（ExoPlayer）全屏播放器、本地代理去广告与手机投屏**（`TvBoxPlayerActivity.java`、`TvBoxHttp.java`、`TvBoxProxyServer.java`、`TvBoxParserResolver.java`、`TvBoxM3u8AdFilter.java`、`TvBoxCastSource.java`）：
  - 新增专用 `TvBoxHttp.playerHttpClient()`，在保持全局 `usesCleartextTraffic="false"` 与外网 Fake-IP DoH / 禁止外部重定向回回环的前提下，仅放行本机 `TvBoxProxyServer` 活动端口回环播放，并统一代理明文流、302 跳转流与外挂字幕。
  - `TvBoxM3u8AdFilter` 支持规则正则与短不连续块去广告，同时保留跨被删分片的 `#EXT-X-KEY` / `#EXT-X-MAP`，并在隐式 IV 的 `AES-128` 分片序号偏移时按 RFC 8216 自动注入显式 128 位 `IV=`。
  - 播放器支持手势操控、TV 遥控焦点高亮边框、倍速、4 档画面比例（铺满上限 `2.2×`）、音轨/字幕选择、片头/片尾跳过、选集抽屉、外部播放器拉起及手机端 DLNA / 浏览器投屏；`TvBoxCastSource.RelayStream` 采用按会话生成的不透明 `seg/s<N>` 映射，消除局域网任意地址 SSRF 风险。

## 验证

- 离线单测与校验：
  - `android/tests/run-tvbox-core-tests.sh`（`TvBoxCoreTest`）：**48/48 通过**（覆盖注释/图片伪装/CBC 配置解包、多仓/仓库、IDN 域名、HLS 去广告及 AES-128 密钥保留与隐式 IV 序列偏移、XBPQ 链式锚点、`pdfh`/`pdfa`、嗅探匹配、隔离存储与网盘脱敏/收藏海报代理、本地 `9978` 代理 `do=ck` 与 206 Range、`playerHttpClient` 回环端口隔离以及 `RelayStream` 局域网 SSRF 拦截与不透明分片转发）。
  - 回归测试：`npm run check:android`（57/57 + `ANDROID_PROJECT_OK`）、`IptvTest`（164/164）、`SourceCastProxyTest`（44/44）、`ExternalQueueConnectTest`（5/5）、`SourcePlaybackSessionsTest`（43/43）、`check-android-browser-receiver.mjs`（8 组 / 42 项）、`check-android-source-proxy.mjs`（通过）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）全通过。
- 构建、`tvNative` 隔离与发行校验：
  - `lintVitalPhoneRelease` 与 `lintVitalTvRelease` 零报错；手机与 TV 共 6 个兼容签名正式包经 `check-android-release.mjs --compatible-with`（对比 `0.13.3` 同端正式包）均 10/10 通过，签名证书 `3a883cc4…53ab` 一致。
  - `tvNative` APK 文件与 DEX 扫描确认 `media3` / `quickjs` / `zxing` / `gson` / `TvBox*` / `catvod` 全部零引入。
- 静音模拟器实测（`phone36`，API 36，`-no-audio` + `STREAM_MUSIC` 静音，音量 0）：
  - 验证「关于 → TVBox」开关默认关闭，开启后手机底栏 7 项零溢出、零截断；验证局域网扫码推送服务启停与 PNG 二维码生成；导入苹果CMS 多站实测配置，跨站聚合搜索返回 16 条结果（非凡资源 / 极速资源）；打开非凡资源首页（20 张封面、32 分类）、进入剧集详情与收藏并核对红果 `LibraryStore` 零写入；启动 `TvBoxPlayerActivity` 经本地代理实播真实 HLS 视频并正常出画面至 `50.7s / 1:34:48`，返回后进度写入隔离文件 `files/tvbox/index.json`。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.4/code127（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.4/Hongguo-0.13.4-phone-release-compatible-arm64-v8a.apk) | `2ffe73911ff4db9c44e0ca99fe7c0936985e77eece1e26fa77d8a260dbf2b97c` | 6547800 |
| [phone 0.13.4/code127（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.4/Hongguo-0.13.4-phone-release-compatible-armeabi-v7a.apk) | `bab3fb09c1ce2acae86322fca6c7bc14fe10ff63eb72f9b4fc82a1e25c930fa5` | 6686821 |
| [phone 0.13.4/code127（通用多架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.4/Hongguo-0.13.4-phone-release-compatible.apk) | `0294ec2d3531f3df83605b2b9e1a2a8eaef08a6c0f040cc31d05555d4dbe82ac` | 8459872 |
| [tv 0.13.4/code127（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.4/Hongguo-0.13.4-tv-release-compatible-arm64-v8a.apk) | `331575d7f344ea798e65c7506e7e233af1d9631c43473676ea4a54482406544b` | 6540876 |
| [tv 0.13.4/code127（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.4/Hongguo-0.13.4-tv-release-compatible-armeabi-v7a.apk) | `bf5d3f3bc367f1ed855412ded877b074c8d7e65f76ec02b3261ad8ed7e70870d` | 6679897 |
| [tv 0.13.4/code127（通用多架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.4/Hongguo-0.13.4-tv-release-compatible.apk) | `8366cb081f400124917a7f1484589dc56660948039f1c885b6e1607916b7dc56` | 8452944 |

全部 6 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物完全一致。

## 限制

- 原生电视版 `tvNative` 本轮无改动，维持 `0.1.42 / code 43`。
- 因引入 Media3 1.5.1（HLS/DASH/RTSP/OkHttp）与 QuickJS 原生引擎，手机与 TV WebView 分架构包体积增至约 6.2–6.4 MB（通用包 8.1 MB）。
- 远程 `.jar` 爬虫默认关闭（需用户在「配置与网盘 → 安全与解析」手动确认开启）；本轮模拟器实测覆盖标准 MacCMS JSON 站源、聚合搜索、收藏/历史隔离、扫码推源与 Media3 实播，未在模拟器上拉取第三方公开仓实测远程 Jar / QuickJS / XBPQ / 网盘 4K 链路（相关解析与代理逻辑已覆盖 48 项离线单测）。

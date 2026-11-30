# Android 0.13.2 发行记录（2026-11-30，手机 + TV WebView IPTV 电视直播、默认源与智能测速精选）

冻结源码：`3223189`（标签 `v0.13.2`，在手机端与 TV WebView 端完整接入 IPTV 电视直播子系统、内置默认精选直播源与智能测速自动源引擎、独立全屏直播播放器及手机端 DLNA / 浏览器实时直播投屏，并提版 `0.13.2 / code 125`）。本轮同步发布手机版与 TV WebView 版共 6 个安装包（各含 `arm64-v8a`、`armeabi-v7a`、`universal`），均在冻结源码上构建并通过兼容证书校验；原生电视版 `tvNative` 无改动，维持 `0.1.42 / code 43`。

## 内容

- **手机与 TV 导航及「直播（IPTV）」界面**（`src/android/App.jsx`、`src/android/IptvPage.jsx`、`src/android/iptv-bridge.mjs`、`src/android/iptv.css`、`src/components/icons.jsx`）：
  - 手机端底部导航采用 6 项均衡排布（`发现 · 直播 · 搜索 · 追剧 · 下载 · 关于`），完整保留原有 5 项入口；TV WebView 端左侧导航新增「直播」，大屏网格采用自适应列宽并完整接入 `useTvNavigation` 遥控器方向键与分层返回键。
  - 支持标准 M3U / M3U8 与常见 TVBox TXT（`分组,#genre#`、`#` 备用流、`$标签`、`|User-Agent=&Referer=`、`#EXTVLCOPT`），支持 URL 订阅、粘贴内容与本机 SAF 文件选择器导入（上限 4 MB）；同名频道自动聚合为多线路；支持收藏、常看、上次频道一键续看与实时搜索；台标采用彩色字母徽章兜底、加载成功后淡入覆盖，避免弱网/失效图床产生空白方块。
- **内置默认直播源、6 省运营商注册表与智能测速自动源**（`IptvDefaults.java`、`IptvAutoEngine.java`、`IptvStore.java`、`IptvBridge.java`）：
  - **两全默认策略**：首次空库进入「直播」页自动经镜像拉取 `精选直播（vbskycn）` 实现开箱即看；用户删除默认源后记录初始化标记不反复强塞，在「订阅源管理」可随时一键「恢复默认精选源」。
  - **智能测速精选**：内置 4 个公开自动源（`vbskycn IPTV4`、`Guovin IPTV-API`、`Meroser IPTV`、`Fanmingming Live`）与 6 省（江苏、北京、山东、四川、新疆、贵州）HTTP 单播/OTT 注册表（支持 `ip-api.com` 自动识别归属与手动锁定省份+运营商）；客户端 16 并发 / 5s 超时测 TTFB（`.m3u8` 读前 1KB 校验 `#EXTM3U` 防伪 HLS），超时线路降为 2 并发 / 8s 超时复测（上限 80 条），同名频道按测速延迟升序保留最快 5 条线路并写入 24h 本地测速缓存（`filesDir/iptv/probe_cache.json`）；支持后台运行进度条与随时停止，全失败或取消不覆盖旧列表。
  - **网络层加固**（`IptvHttp.java`、`IptvParser.java`、`NetworkGuard.java`）：所有 `raw.githubusercontent.com` 订阅自动走 `UpdatePolicy.PROXY_HOSTS` + `jsDelivr` → 直连镜像梯子并记忆最快线路；`IptvStore.safeIptvDns()` 遇到路由代理 Fake-IP（`198.18.0.0/15`）时自动回落可信 DoH 解析真实公网 IP，同时放行 `192.168/10/172.16` 局域网地址供 `udpxy` 正常使用并保持回环地址 SSRF 拦截；`http://` 直播流走独立直连 HTTP/1.1 Socket，维持全局 `usesCleartextTraffic="false"` 与回环限定网络安全策略。
- **独立全屏直播播放器与手机直播投屏**（`IptvPlayerActivity.java`、`IptvMediaProxy.java`、`IptvCastProxy.java`、`IptvCastSource.java`、`DlnaControl.java`、`DlnaMediaServer.java`、`BrowserCastServer.java`、`DlnaCastService.java`、`BrowserCastService.java`、`assets/receiver/receiver.js`）：
  - 独立全屏直播播放器接入更新锁，支持多线路自动故障切换（10s 超时或解码失败）、4 档画面比例（适应 / 铺满 / 16:9 / 4:3）与左侧滑出双栏频道抽屉；手机端支持手势控播与横竖屏切换，TV 端支持上/下静默换台轻提示、OK/左键频道列表、右键切线路与菜单键控栏（白边焦点框）。
  - 手机端支持 DLNA 电视与浏览器接收端直播投屏（`seriesId = "iptv:<sourceId>"`、`autoplay = false`），覆盖滑动窗口 live HLS（含主清单解包与透明 AES-128 解密）及持续 MPEG-TS / `udpxy` 直播流（`video/mp2t:DLNA.ORG_OP=00`，豁免 30 分钟连接上限）；浏览器接收页自动切换为「上一台 / 下一台」并隐藏连播开关。
  - IPTV 全部数据仅存于 `filesDir/iptv/`，与红果官方 `LibraryStore` 及云同步完全隔离。

## 验证

- 离线单测与校验：
  - `android/tests/run-iptv-tests.sh`（`IptvTest`）：**134/134 通过**（覆盖 M3U/TXT 解析与多线路聚合、安全拦截、本地直播代理重写、DLNA/浏览器直播投屏 AES-128 与持续 TS 流、4 公开源 + 6 省注册表、GitHub 镜像路由、Fake-IP DoH 回落 + LAN udpxy 放行、首启不复活与强制恢复、2 轮测速复测、Top-5 延迟排序、24h 缓存与失败保留旧表）。
  - 回归测试：`SourceCastProxyTest`（31/31）、`ExternalQueueConnectTest`（5/5）、`check-android-browser-receiver.mjs`（8 组 / 42 项）、`check-android-source-proxy.mjs`（通过）、`npm run check:android`（57/57 + `ANDROID_PROJECT_OK`）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）全通过。
- 构建与发行校验：`lintVitalPhoneRelease` 与 `lintVitalTvRelease` 零报错；手机与 TV 共 6 个兼容签名正式包经 `check-android-release.mjs --compatible-with`（分别对比 `0.13.1` 手机包与 `0.13.0` TV 包）均 10/10 通过，签名证书 `3a883cc4…53ab` 一致。
- 静音双模拟器端到端实测（`phone36`、`tv34_dpad`，`-no-audio` + `STREAM_MUSIC=0`，真实下载剧集切片与真实公开直播源，无彩条）：
  - **本地直播协议全链路（手机 + TV）**：实测死线路 1 → 活 HLS 自动故障切换、持续 `udpxy` MPEG-TS（4.7 MB）、AES-128 live HLS、`#EXTVLCOPT` 自定义 UA/Referer、播放器频道抽屉、Android Chrome 浏览器接收端直播播放与切台至 AES-128 频道、`MockDmr` SSDP/SOAP DLNA 直播 HLS 解密与持续 `stream.ts`（2.09 MB）播放、TV 遥控器静默换台 OSD / 频道抽屉 / 焦点环。
  - **默认直播源与智能测速实测（手机 + TV）**：
    - 手机 `phone36` 与 TV `tv34_dpad` 清数据冷启动进「直播」约 5 秒经 GitHub 镜像自动拉入 `精选直播（vbskycn）` 336 台 / 11 分组。
    - 手机端触发「开始智能精选」完整跑通 4 公开源去重后的 2,064 条真实线路（含 80 条低并发复测），成功入库 `智能精选（自动测速）` 443 台 / 750 条多线路并落盘 `probe_cache.json`（206 KB）。
    - TV 端点播默认源「卫视频道 → 东方卫视」，`IptvPlayerActivity` 真实解码出 1080p 直播画面（`MEDIA_INFO_VIDEO_RENDERING_START`）；遥控器展开/收起「归属与源清单」及分层返回键正常。
    - 隔离核对：双端 `files/` 均仅包含 `iptv/` 与 `sdk-playback/`，红果「我的追剧」保持 0/0 无污染。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.2/code125（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.2/Hongguo-0.13.2-phone-release-compatible-arm64-v8a.apk) | `afc775a7e198d011747028d30505768196fd38d07b0bb6111a7809542320cebc` | 2995567 |
| [phone 0.13.2/code125（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.2/Hongguo-0.13.2-phone-release-compatible-armeabi-v7a.apk) | `dd3711f6cb4a08c3c130102dc4af2e3dc3fbc2ff6046e3db38fd41b64c0ad1a5` | 3182638 |
| [phone 0.13.2/code125（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.2/Hongguo-0.13.2-phone-release-compatible.apk) | `b117444f8f9ade935be0383b8803d038ffc7b692c931ffa170cb9c62226c1bd1` | 3191563 |
| [tv 0.13.2/code125（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.2/Hongguo-0.13.2-tv-release-compatible-arm64-v8a.apk) | `ae9282ea86f250b2277b416bf96f9db77f37c8019b5e59e9e6de49e129e3061c` | 2992259 |
| [tv 0.13.2/code125（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.2/Hongguo-0.13.2-tv-release-compatible-armeabi-v7a.apk) | `540e52d3dff5dab5485f103cda5d6966b89edad8eadb4cd1c8db8f737de1cdde` | 3179330 |
| [tv 0.13.2/code125（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.2/Hongguo-0.13.2-tv-release-compatible.apk) | `cd7ad67107725783cc3a63d0772bd91d78a2dd4e2f339bbc07a835ec25f10011` | 3188255 |

全部 6 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物完全一致。

## 限制

- 原生电视版 `tvNative` 本轮无改动，维持 `0.1.42 / code 43`。
- 公开直播源的实时可用性随上游维护状态与本地运营商/IPv6 网络条件动态变化；省运营商源中的 `laobaitv` 系地址需用户本地路由器部署 `udpxy`，且挂代理环境下自动归属识别会返回代理出口，建议在「归属与源清单」中手动锁定省份与运营商。
- 本期不内置 EPG 节目单、回看时移与裸 `rtp://` / `udp://` 组播直解（已转换的 `http://<udpxy>/rtp/...` 单播流可直接播放与投屏）。
- 已在静音 Android 手机/TV 模拟器完成默认源首启、全量智能测速、直播播放与 DLNA/Chrome 投屏实测，尚未在多品牌物理电视硬件与 Safari 隔空播放设备上逐台实测。

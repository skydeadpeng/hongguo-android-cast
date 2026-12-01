# Android 0.13.6 发行记录（2026-12-01，界面去噪与 TV 遥控输入守护 + TVBox 抓取与投屏全修复 + Chrome HLS 与 IPTV 测速修复）

冻结源码：`4c677c8`（标签 `v0.13.6`，在手机与 TV WebView 上完成界面精简与 TV 遥控器输入守护、TVBox 多引擎抓取与投屏中继全修复、真机 Android Chrome HLS 浏览器投屏选路修复与 IPTV 归属定位/并发测速修复，并提版 `0.13.6 / code 129`）。本轮同步发布手机版与 TV WebView 版共 6 个安装包（各含 `arm64-v8a`、`armeabi-v7a`、`universal`），均在冻结源码上构建并通过兼容证书校验；原生电视版 `tvNative` 零新增依赖且无改动，维持 `0.1.42 / code 43`。

## 内容

- **TVBox 投屏（DLNA + 浏览器接收）全链路修复与转 MP4 兼容模式**（`TvBoxCastSource.java`、`TvBoxPlayerActivity.java`、`TvBoxLanPushServer.java`、`receiver.js`、`scripts/check-android-browser-receiver.mjs`）：
  - **修复致命路径缺失 `/`**：`DlnaMediaServer` 与 `BrowserCastServer` 传入 `prefix = "/ext/" + token`（无尾斜杠），此前 `TvBoxCastSource` 拼接为 `/ext/<token>seg/s0.ts` 导致全部 TVBox HLS 投屏 100% 404；现统一规范为 `/ext/<token>/seg/s<N>.ts`。
  - **重写 TVBox 投屏中继**：直连上游（`TvBoxHttp.openStream`，免除回环双跳与 `TvBoxProxyServer` 32 会话淘汰，仅自身 `/proxy?do=...` 爬虫地址放行回环）；支持无 `.m3u8` 后缀 HLS 自动嗅探与渐进式 MP4（从 `206 Content-Range` 读取总长）；`HEAD index.m3u8` 零延迟由内存返回避免 CDN 拒收 `HEAD`（403/405）；自动解包多级 HLS 主清单选高画质平坦流，集成广告分片剔除、显式 IV 透明 AES-128 解密与伪 PNG/JPEG 分片头剥离；新增 **「转 MP4 兼容模式」**（`SourceCastRemuxer` 无损 TS → ISO MP4，缓存于 `cacheDir/tvbox-cast-mp4/`）供不支持 HLS 的老旧电视使用。
  - **修复真机 Android Chrome HLS 浏览器投屏 Bug**（同步惠及 TVBox / 21 源 / IPTV）：真机 Android Chrome 对 `video.canPlayType('application/vnd.apple.mpegurl')` 返回 `"maybe"` 导致此前跳过离线 `/hls.js` 并触发 `MEDIA_ERR_SRC_NOT_SUPPORTED`；现仅在 Apple Safari 优先使用原生 HLS（保留 AirPlay），Android Chrome / 桌面浏览器 / WebView 优先加载 `/hls.js` 走 MSE 硬件解码，不支持 MSE 时（如 iOS `CriOS`）再优雅回退原生 HLS，原生触发错误码 4 亦自动回退 `hls.js`。
  - **发端稳定性与交互补齐**：`wifiIpv4()` 与 `TvBoxLanPushServer` 跳过 VPN / 蜂窝虚拟网卡（`TRANSPORT_VPN` / `tun*` / `rmnet*`），不再静默回落 `127.0.0.1`；投屏前停止本地 ExoPlayer 释放单连接高清流，停投自动恢复续播；防 DLNA 与浏览器投屏同时冲突、修复双监听器横幅互清竞态、超 1000 集剧集自动窗口切片，并在投屏横幅与菜单补全「暂停/播放 · 配对码 · 投屏模式（代理直投 / 转 MP4 兼容）· 诊断（含电池省电一键设置）· 停止」。
- **界面去噪与 TV 遥控器输入守护**（`src/android/tv-input-guard.mjs`、`App.jsx`、`TvBoxPage.jsx`、`IptvPage.jsx`、`AccountPanel.jsx`、`style.css`、`tvbox.css`、`MainActivity.java`、`NativeBridge.java`）：
  - 大幅精简各页重复提示条与冗长说明，收紧工具栏层级与视觉节奏。
  - 新增 `tv-input-guard` 遥控器输入守护：TV 端浏览焦点经过 `<input>` / `<textarea>` 时保持 `readOnly` 不拦截方向键上下左右；按确认键进入显式编辑模式并唤起软键盘，按返回键退出编辑并恢复方向键自由导航。
- **TVBox 多引擎抓取修复与热门源刷新**（`TvBoxJsEngine.java`、`TvBoxRuleEngine.java`、`TvBoxConfigLoader.java`、`TvBoxHttp.java`、`TvBoxStandardSite.java`、`TvBoxStore.java`、`TvBoxBridge.java`、`TvBoxPresets.java`、`TvBoxJarLoader.java`）：
  - 修复 QuickJS（drpy2 / CatVod ESM）模块相对路径中文/括号编码、XBPQ / XYQHiker 规则抽取与直播详情、`ac=` 参数重复拼接、GitHub 代理域名双斜杠解包、`pickDefaultSiteKey` 跳过公告/配置伪站点，并刷新社区热门源预设列表。
- **IPTV 归属定位与智能测速修复**（`IptvAutoEngine.java`、`IptvDefaults.java`、`IptvHttp.java`、`IptvStore.java`、`NetworkGuard.java`）：
  - 修复自动归属与运营商检测（毫秒级识别如 `江苏/电信`）、Fake-IP DNS 回落与并发测速超时策略，提升有效直播台检出与排序稳定性。

## 验证

- 离线单测与门禁：
  - `scripts/check-android-browser-receiver.mjs`：**9 组 / 48 项通过**（新增 Android Chrome / Apple Safari / iOS CriOS 三条 HLS 选路回归）。
  - `android/tests/run-tvbox-core-tests.sh`（`TvBoxCoreTest`）：**74 / 74 通过**（新增 8 项 TVBox 投屏路径/解包/AES-128/HEAD/MP4 回归及规则/引擎回归）。
  - `android/tests/run-iptv-tests.sh`（`IptvTest`）：**181 / 181 通过**（实网归属识别 `<1s`，2,336 条线路 80.1s 测出 410+ 有效频道）。
  - `SourceCastProxyTest`（**44 / 44**）、`ExternalQueueConnectTest`（**5 / 5**）、`scripts/check-android-source-proxy.mjs`（**OK**）、`npm run check:android`（**62 / 62** + `ANDROID_PROJECT_OK`）。
  - `lintVitalPhoneRelease`、`lintVitalTvRelease` 零报错；`compileTvNativeDebugJavaWithJavac` 确认 `tvNative` 零改动；`AndroidManifest.xml`（`usesCleartextTraffic="false"`）与 `network_security_config.xml` 零改动。
  - 6 个 `0.13.6` 兼容签名正式包经 `check-android-release.mjs --compatible-with`（对比 `0.13.5` 同端正式包）均 **10 / 10 通过**，签名证书 `3a883cc4…53ab` 一致。
- 两台静音安卓模拟器端到端实测（`tv34_dpad` API 34 + `phone36` API 36，均 `-no-audio` 且 `STREAM_MUSIC=0`，真实 TVBox 魔都资源片源）：
  - **DLNA 代理直投 (HLS)**：SSDP 发现 `Phone36-Android16-DMR`，`phone36` 真 Android 16 `MediaPlayer` 解码 `720×1280` H.264（`163.4s`），自动续播至 `78s`，手机暂停/继续遥控状态 `PAUSED_PLAYBACK ↔ PLAYING` 正常联动。
  - **DLNA 转 MP4 兼容模式**：46 分片无损转封装为 29 MB 标准 ISO MP4，`phone36` 经 4 次 `HTTP 206` 拉流 `49,097,933 B`，`最近供流错误=NONE`、`上游失败=0`，`720×1280` 正常 `PLAYING`。
  - **浏览器接收投屏 (真机 Android Chrome)**：成功加载 `hls.light.min.js`（`hasHls=true`、`blob:`）并经 `c2.goldfish.h264.decoder` 硬解 `720×1280`（`t: 2.40s → 5.48s`），发端诊断 `已配对=true`、`媒体 GET=12`、`正文写出=7,258,288 B`、`清单GET=1`、`分片GET=11`、`上游失败=0`、`播放确认=true`、`有效推进=true`；在 Chrome 内点击「下一集」无缝切换第 2 集并正常推进（`720×1280`、`t: 0.20s → 2.47s`）。
  - **手机发端 `wlan0` 绑定与隔离核查**：`phone36` 作发端正确绑定 `http://10.0.2.16:33605/`；双机 `files/tvbox/` 独立存放，红果 `LibraryStore` 零污染。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.6/code129（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.6/Hongguo-0.13.6-phone-release-compatible-arm64-v8a.apk) | `8dae313289f47923395f64bef47a0f833741d080d0c120c0a0b5a98f78f5012b` | 6587636 |
| [phone 0.13.6/code129（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.6/Hongguo-0.13.6-phone-release-compatible-armeabi-v7a.apk) | `7484620df40b8dad9403e4480128edead35be6d94b985b5153577ae41f271727` | 6726657 |
| [phone 0.13.6/code129（通用多架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.6/Hongguo-0.13.6-phone-release-compatible.apk) | `37dddd7177c03ba780362805175f98be3e2424b603d54818b0f630cffaedc305` | 8499708 |
| [tv 0.13.6/code129（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.6/Hongguo-0.13.6-tv-release-compatible-arm64-v8a.apk) | `3ea38381c4355ebc5a65d1bf619a7adc4554d4e1d6c5acf7aada1d659ab22f57` | 6581984 |
| [tv 0.13.6/code129（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.6/Hongguo-0.13.6-tv-release-compatible-armeabi-v7a.apk) | `351738c168162b5a2fd92d6f5ffd8cdfd5217e0cae936f26963061cf513017d8` | 6721005 |
| [tv 0.13.6/code129（通用多架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.6/Hongguo-0.13.6-tv-release-compatible.apk) | `8fc5d457891a031b70a7768b8320cda1756b11ee52f3c9adeb91d71ef38edeb6` | 8494056 |

全部 6 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物完全一致。

## 限制

- 原生电视版 `tvNative` 本轮无改动，维持 `0.1.42 / code 43`。
- 社区第三方 TVBox 源与公开 IPTV 直播源可用性受上游站源维护与本地运营商网络策略影响；内置「精选采集仓（开箱直连）」与多仓回落 / IPTV 多公开源测速兜底。
- Safari / AirPlay 实体苹果硬件未在本次安卓双模拟器环境中实测，已由 `check-android-browser-receiver.mjs` 离线回归覆盖选路逻辑。

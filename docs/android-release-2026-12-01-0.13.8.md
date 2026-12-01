# Android 0.13.8 发行记录（2026-12-01，TVBox 热门源实测清洗、20 站直连仓、一键测速去失效与 DASH/代理流播放修复）

冻结源码：`2ee4eff`（标签 `v0.13.8`，实测清洗 TVBox 预设仓并扩充免 Jar「精选直连仓」至 20 站、实现苹果CMS 直连 `.m3u8` 线路自动置顶、新增 6 路并发真实探活的「一键测速去失效 / 仅看可用」站源筛选引擎，并修复社区 Jar 代理流 `proxy?do=m3u8` 与 B站 DASH `<MPD>` 在 Media3 1.5.1 下的格式识别与解码异常，提版 `0.13.8 / code 131`）。本轮同步发布手机版与 TV WebView 版共 6 个安装包（各含 `arm64-v8a`、`armeabi-v7a`、`universal`），均在冻结源码上构建并通过兼容证书校验；原生电视版 `tvNative` 零新增依赖且无改动，维持 `0.1.42 / code 43`。

## 内容

- **TVBox 热门预设源实测清洗与 20 站免 Jar 精选直连仓**（`TvBoxPresets.java`、`TvBoxConfigLoader.java`、`TvBoxStandardSite.java`）：
  - 剔除超时、403/失效与臃肿大杂烩旧仓（王小二、香雅情、肥猫、小米、欧歌、巧技、OK猫、菜妮丝、1417 站全量仓、298 站老旧 JS 仓），精简保留 **7 个实测存活预设**。
  - 内置免 Jar「精选直连仓」由 7 站扩充至 **20 个实测存活 HTTPS 苹果CMS 采集站**（红牛、魔都、360、如意、金鹰、樱花、爱坤、非凡、量子、暴风、极速、新浪、无尽、最大、光速、闪电、豪华、速播、茅台、电影天堂），全部启用 `cleanCategories` 自动过滤伦理/福利等杂乱分类。
  - 保留饭太硬、潇洒、摸鱼儿、南风 XC、TVboxorg 多仓（21 线）、noimank 多仓（15 线）6 个活跃社区仓；增强 `TvBoxStore.looksUtilityOrBannerSite()` 识别并跳过社区仓横幅/提示占位站（如 `点我切源`）。
- **苹果CMS 直连 `.m3u8` 线路优先**（`TvBoxEngine.java`）：
  - `parsePlayLines(..., preferDirectMedia)` 对 `maccms_json`/`maccms_xml` 站点稳定将直连 `.m3u8` 线路（如 `hnm3u8`、`ffm3u8`、`lzm3u8`）置于 HTML 分享页线路（`hnyun`、`feifan`、`liangzi`）之前，减少首播失败与慢嗅探卡顿，且不改变 Jar 站点网盘 4K 线路排序。
- **TVBox「一键测速去失效 / 仅看可用」引擎**（`TvBoxEngine.java`、`TvBoxStore.java`、`TvBoxBridge.java`、`tvbox-bridge.mjs`、`TvBoxPage.jsx`、`tvbox.css`）：
  - 6 路并发真实探活（单次上限 60 站，MacCMS 6.5s / Jar 9.0s 超时）：严格校验存在真实影片列表（必要时自动补探 `homeVideoContent` 与首个分类第 1 页），诚实区分 `可用 (ms)`、`仅搜索`、`需开Jar` 与 `失效`（不再把无片空壳站误标为可用置顶）。
  - 结果持久化于隔离目录 `files/tvbox/site_health.json`（24h 有效，切换子仓或删除配置自动清空，与红果 `LibraryStore`/云同步完全隔离）；测速后自动按延迟升序排列并切离失效当前站，全站聚合搜索同步跳过已测失效站、优先最快可用站；浏览报错框新增「一键测速换可用站」。
- **社区 Jar 代理流与 DASH `<MPD>` 播放修复**（`TvBoxProxyServer.java`、`TvBoxPlayerActivity.java`、`TvBoxBridge.java`）：
  - 升级 `looksLikePlaylist()` 与 `guessExtension()` 识别查询串中的 `do=m3u8` 与 `type=mpd`，并在 `TvBoxPlayerActivity` 显式传入 `MimeTypes.APPLICATION_M3U8` / `MimeTypes.APPLICATION_MPD`，彻底消除 ExoPlayer 误按 MP4 解析报 `UnrecognizedInputFormatException` 的问题。
  - 新增 `rewriteDashManifest()` 重写 DASH `<MPD>` 内的 `<BaseURL>` 至本地代理 `/media/<sid>/...`（自动注入 Referer/UA 与 Fake-IP DoH），并在同清单同时存在 `avc1` 与 `hvc1`/`hev1` 轨时剔除冗余 HEVC 轨，绕开 B站 HEVC 触发 Media3 1.5.1 `HevcConfig.parseImpl` 越界异常；同时净化爬虫空指针英文堆栈报错。

## 验证

- 离线单测与门禁：
  - `android/tests/run-tvbox-core-tests.sh`（`TvBoxCoreTest`）：**99 / 99 通过**（新增 9 项覆盖 20 站直连仓、直连 `.m3u8` 置顶、`cleanCategories` 过滤、测速排序与自动切离失效站、`点我切源` 占位站识别、代理查询串 `.m3u8`/`.mpd` 识别及 DASH `<BaseURL>` 重写与 `hvc1` 剔除）。
  - `npm run check:android`：**62 / 62 通过** + `ANDROID_PROJECT_OK`；`scripts/check-android-browser-receiver.mjs`：**9 组 / 48 项通过**。
  - `lintVitalPhoneRelease`、`lintVitalTvRelease` 零报错；`compileTvNativeDebugJavaWithJavac` 确认 `tvNative` 零改动；`main/AndroidManifest.xml`（`usesCleartextTraffic="false"`）与 `network_security_config.xml` 零改动。
  - 6 个 `0.13.8` 兼容签名正式包经 `check-android-release.mjs --compatible-with`（对比 `0.13.7` 同端正式包）均 **10 / 10 通过**，签名证书 `3a883cc4…53ab` 一致。
- 静音 `phone36`（Android 16）模拟器端到端实测：
  - 精选直连仓导入 20 站、默认 `红牛资源`（43 分类成人分类 0 漏出），实测 `probeSites` 13.3s 检出 **19/20 站存活**；聚合搜索 `庆余年` 5.4s 返回 125 条结果；`TvBoxPlayerActivity` 实测播放 `红牛资源`（`hnm3u8` `1920×1080` 连播至 `00:09 / 41:16`）、`魔都资源`（`modum3u8` `1920×1080`）、`360资源`（`360zy` `1920×1080` 连播至 `00:06 / 35:30`）。
  - 社区仓 `饭太硬` 实测导入 50 站自动跳过 `点我切源`、诚实测速区分 23 可用 / 8 仅搜索 / 16 失效；`TvBoxPlayerActivity` 实测播放 `比特`（连播至 `00:24 / 46:07`）与修复后的 B站 DASH 站点（H.264 + AAC 硬解无报错）。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.8/code131（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.8/Hongguo-0.13.8-phone-release-compatible-arm64-v8a.apk) | `5286b117031b112389fddb556c3bc05821f148407f4989c3fb6d7ee6b67289ae` | 6608644 |
| [phone 0.13.8/code131（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.8/Hongguo-0.13.8-phone-release-compatible-armeabi-v7a.apk) | `e42075855730c0940a49aeeae27790b23c6e127715d0fc31a4ed12ac670fbe58` | 6747661 |
| [phone 0.13.8/code131（通用多架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.8/Hongguo-0.13.8-phone-release-compatible.apk) | `0aaee02466b5025294487f96b9694e84b773db26109504f2640275a9824f11ef` | 8520712 |
| [tv 0.13.8/code131（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.8/Hongguo-0.13.8-tv-release-compatible-arm64-v8a.apk) | `4a9981566feff519f498280b766b9da28b3836e17aedd084cbb49d788a3b413d` | 6602304 |
| [tv 0.13.8/code131（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.8/Hongguo-0.13.8-tv-release-compatible-armeabi-v7a.apk) | `6c080a028bfce23a3ff8adb4976184c7b7e43ff48eeb2ef27e59db8357cf0a82` | 6741321 |
| [tv 0.13.8/code131（通用多架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.8/Hongguo-0.13.8-tv-release-compatible.apk) | `52b4e53a4c63aadb7b4271af844bfd85db9f3aa18fa673146205d66ff8c168c5` | 8514372 |

全部 6 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物完全一致。

## 限制

- 原生电视版 `tvNative` 本轮无改动，维持 `0.1.42 / code 43`。
- 为保持全局 `usesCleartextTraffic="false"` 安全边界，社区闭源第三方 `spider.jar` 内部直连明文 `http://` 接口的站点（如饭太硬内的部分老站）仍会被系统安全策略拦截；日常追剧推荐优先使用内置全 HTTPS「精选直连仓（免 Jar · 20 站优选）」。

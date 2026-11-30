# Android 0.13.3 发行记录（2026-11-30，IPTV 投屏原画分辨率修复与 21 源清晰度/线路切换）

冻结源码：`4bb50ca`（标签 `v0.13.3`，修复手机端 IPTV 电视直播 DLNA/浏览器投屏降分辨率问题并新增实时 MPEG-TS 原画分辨探测与投屏中切线，同时在手机与 TV WebView 端为全部 21 个外部影视来源接入播放器内清晰度/线路无缝切换与投屏画质继承，并提版 `0.13.3 / code 126`）。本轮同步发布手机版与 TV WebView 版共 6 个安装包（各含 `arm64-v8a`、`armeabi-v7a`、`universal`），均在冻结源码上构建并通过兼容证书校验；原生电视版 `tvNative` 无改动，维持 `0.1.42 / code 43`。

## 内容

- **IPTV 电视直播投屏原画分辨率修复与实时画质探测**（`MpegTsVideoProbe.java`、`IptvCastProxy.java`、`IptvMediaProxy.java`、`IptvCastSource.java`、`DlnaCastService.java`、`BrowserCastService.java`、`IptvPlayerActivity.java`、`IptvAutoEngine.java`、`assets/receiver/receiver.js`）：
  - **释放单连接占用与统一浏览器 UA**：`IptvPlayerActivity` 在启动 DLNA / 浏览器投屏前先停止本地播放器占用，避免单连接高清源被上游拒绝后静默降级至标清线路；`IptvCastProxy` 与 `IptvMediaProxy` 统一默认 `User-Agent` 为常规浏览器标识（`IptvStore.SUB_UA`），修复芒果 4K 等高清频道对默认 `okhttp/4.12.0` 返回 403/418 的问题。
  - **分辨率优先主清单选流**：重写 `IptvCastProxy.pickBestVariantInfo()`，改为按分辨率像素优先、大小写/空格容错、跳过纯音频轨、支持 4 级主清单嵌套解包，并在子清单刷新失败时回溯 `entryUri` 重取动态令牌。
  - **零拷贝被动 MPEG-TS 视频头探测与投屏中切线**：新增纯 Java `MpegTsVideoProbe`（解析 PAT/PMT + PES + H.264 SPS 含裁切/VUI SAR/DAR + HEVC SPS 含 96 位 `profile_tier_level` 与 conformance window + MPEG-2 序列头），在不干扰转发流的前提下实时回报 `1920×1080 H.264` / `3840×2160 HEVC` 等原画信息；投屏期间开放顶部/控栏切换清晰线路并实时刷新当前线路与实际分辨率，浏览器接收端同步在 `#quality` 追加解码宽高。
  - **智能测速画质加权**：`IptvAutoEngine` 读取主清单 `RESOLUTION` 与重定向后终址画质线索（持久化至 `probe_cache.json`），健康低延迟（≤ 2500ms）线路按 `4K > 1080P > 标准 > 明确标清` 排序并标注 `4K / 1080P / 标清`。
- **21 个外部影视来源播放器内清晰度 / 线路切换与投屏画质继承**（`HlsVariantSelector.java`、`SourcePlaybackSessions.java`、`SourceMediaProxy.java`、`SourceModuleRuntime.java`、`SourceService.java`、`PlaybackSources.java`、`PlayerActivity.java`、`SourceCastProxy.java`、`SourceCastSource.java`、`scripts/templates/maccms-module.js` 及 7 个苹果CMS 模块）：
  - **统一分辨率优先 HLS 选择器**：新增纯 Java `HlsVariantSelector`，按「像素面积 → 码率 → 帧率」降序解析 `#EXT-X-STREAM-INF` 多档主清单并过滤纯音频轨，支持目标高度匹配与保留 `#EXT-X-MEDIA` 音轨/字幕的单档主清单过滤；修复 `SourceModuleRuntime.playlist()`（此前固定取第一条子流）与 `SourceCastProxy.pickBestMasterVariant()`（此前忽略 `RESOLUTION`）选流问题。
  - **代理实时锁定 HLS 档位与 7 个苹果CMS 多线路透出**：`SourceMediaProxy` 识别多档主清单并通知会话，通过 `/v<N>/` 重载原位锁定清晰度且 URL 保持 `.m3u8` 结尾；7 个苹果CMS 采集源模板改造为保留每集全部可播 `$$$` 线路并透出 `variants[]`（已重新生成 `lzzy`/`bfzy`/`ffzy`/`jszy`/`hnzy`/`modu`/`zy360` 并更新 `vendor/source-modules/index.json` SHA-256）；`SourceService` 优化数值画质标签并支持带 `variantIndex` 的播放器/投屏取源（WebView JS 维持严格 `issuedVariants` 校验）。
  - **播放器内三态清晰度交互（手机 + TV）与投屏继承**：
    - 多档 HLS 主清单源（如 MissAV 等）：支持切换「自动（自适应）」或锁定任意清晰度，原位无缝重载并保留进度，同剧切集自动沿用偏好高度。
    - 模块多清晰度 / 多线路源（如 Hanime1、野果、爱看机器人、多线路 MacCMS 等）：播放器内直接切换清晰度或播放线路并保留进度，同剧切集自动沿用。
    - 单档清晰度源：解码后诚实展示真实分辨率（如 `1080P · 单档` / `720P · 单档`）。
    - 外源 DLNA / 浏览器投屏自动继承当前播放器选中的线路与目标清晰度，并在投屏诊断输出实际选中画质。

## 验证

- 离线单测与校验：
  - `android/tests/run-iptv-tests.sh`（`IptvTest`）：**164/164 通过**（覆盖 `MpegTsVideoProbe` H.264/HEVC/MPEG-2 解析、默认浏览器 UA、分辨率优先 4 级主清单解包与动态令牌刷新、画质加权排序、投屏切线等；并在真实录制的 `live_h264_1080p.ts`、`derived_576p_16x9.ts`、`derived_hevc_4k.ts` 上实测通过）。
  - `android/tests/run-source-cast-tests.sh`：`SourceCastProxyTest` **44/44 通过**（覆盖 `HlsVariantSelector` 分辨率优先、音频轨跳过、目标高度匹配、单档主清单过滤、`Session` 自动锁定与回调、`SourceCastProxy.prepare` 遵循偏好高度与诊断输出），`ExternalQueueConnectTest` **5/5 通过**。
  - `android/tests/run-source-playback-sessions-tests.sh`：**43/43 通过**。
  - `SourceModuleRuntime` `fetchPlaylist` 分辨率优先实测：**通过**（`360p` / `720p(3.2M)` / `1080p(2.4M)` 正确选中 `1080p.m3u8`）。
  - `node --test scripts/check-android-source-bundle.test.cjs` & `node scripts/check-android-source-rhino.cjs`：**21/21 源哈希与 Rhino 语法全通过**，MacCMS 多线路 `variants[]` 运行时单测通过。
  - 回归与更新清单：`check-android-browser-receiver.mjs`（8 组 / 42 项）、`check-android-source-proxy.mjs`（通过）、`npm run check:android`（57/57 + `ANDROID_PROJECT_OK`）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）全通过。
- 构建与发行校验：`lintVitalPhoneRelease` 与 `lintVitalTvRelease` 零报错；手机与 TV 共 6 个兼容签名正式包经 `check-android-release.mjs --compatible-with`（对比 `0.13.2` 同端正式包）均 10/10 通过，签名证书 `3a883cc4…53ab` 一致。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.3/code126（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.3/Hongguo-0.13.3-phone-release-compatible-arm64-v8a.apk) | `b8eed151fbbe8b85f025c04a0ac0072fcff57f7e63e2060d81d8bcc397df96c3` | 3014759 |
| [phone 0.13.3/code126（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.3/Hongguo-0.13.3-phone-release-compatible-armeabi-v7a.apk) | `4d1b07cb02a55aaa58984946b4e71642949dcb302ca8cff174b837702e1c40f7` | 3201830 |
| [phone 0.13.3/code126（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.3/Hongguo-0.13.3-phone-release-compatible.apk) | `cba24922417056cbd1433e0394c09b6c0691ccacc4413f1733971e836147ae73` | 3210755 |
| [tv 0.13.3/code126（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.3/Hongguo-0.13.3-tv-release-compatible-arm64-v8a.apk) | `b54b5ede2319c9f6b84bf4b5637d66b190455488534e3ac73bffffce8577cc06` | 3009531 |
| [tv 0.13.3/code126（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.3/Hongguo-0.13.3-tv-release-compatible-armeabi-v7a.apk) | `89f0a4dc47ed7390ad54283470ee76d97974eea070a7a4155dd2103813514df8` | 3196598 |
| [tv 0.13.3/code126（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.3/Hongguo-0.13.3-tv-release-compatible.apk) | `a0f823b9c3ea6117e1f5c0ace5a98f307191caa98221ab1565bae64fcc0a1900` | 3205527 |

全部 6 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物完全一致。

## 限制

- 原生电视版 `tvNative` 本轮无改动，维持 `0.1.42 / code 43`。
- 21 个外部影视来源中仅实际提供多档 HLS 主清单或多线路/多清晰度变体的剧集支持切换清晰度或线路；上游仅下发单档视频的剧集在播放器内显示解码后的实际分辨率（如 `1080P · 单档`）。
- 本轮验证覆盖全部离线单测、真实 TS 码流解析、21 源 Rhino/哈希校验与兼容正式包发布检查，未在本轮重跑静音真机/物理电视逐台实测。

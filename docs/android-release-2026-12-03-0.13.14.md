# Android 0.13.14（phone / tv）与 tvNative 0.1.45 发行记录（2026-12-03，真实设备块取源 / 远端热切换 / 第 4 集起播提速）

冻结源码：`0d0b773`（双标签 `v0.13.14` 与 `v0.1.45`：手机与 TV WebView 提版至 `0.13.14 / code 137`，原生电视 `tvNative` 提版至 `0.1.45 / code 46`，`minSdk 23`）。本轮在冻结源码上共构建 8 个兼容签名正式包（手机 3 包、TV WebView 3 包、原生电视 2 包），均通过 `lintVital*`、`aapt` 与 `apksigner` 兼容证书校验（`3a883cc4…53ab`）。

## 内容

- **真实设备 Medusa 块 + `field21 = 369` 领衔取源（`PlaybackSignerV5.java`、`RegisteredPlaybackModel.java`）**：
  - 实测发现持久化旧 `device_id` 在 classic `field21 = 312` 路线上已出现空 200；新增按 `device_id` 确定性派生真实存储/内存/安装时间戳（field 12）、单调计数（field 15）、完整环境块（field 23）与设备特征 JSON（field 24）的真实设备 Medusa 布局，配合 `field21 = 369`、Cronet UA、`x-xs-from-web: 0` 与 `flags=00`（线上二分确认上游已切空 `04 05` 且校验 `field(10) == outer_prefix_flags`）。
  - 六级默认取源梯子升级为 `player_v1_device`（`sinfonlinea`）→ `preload_device`（`reading.snssdk.com`）→ `preload_primary` → `preload_backup` → `video_tab` → `video_tab_alt`，首跳直接命中真实设备路线，并保留旧 SDK 兜底。
- **远端热切换配置（`PlaybackRuntimeConfig.java`、`android/playback-runtime.json`、`HongguoApplication.java`、`AppEpisodeList.java`）**：
  - 纯 Java 零外部依赖（兼容 `minSdk 23`），冷启经国内 7 路镜像梯子（`gh-proxy.com` / `v4.gh-proxy.org` / `gh-proxy.org` / `ghfast.top` / `jsDelivr` / `fastly` / `raw`）后台拉取并原子落盘缓存（2 小时 TTL，全空响应用 5 分钟冷却触发应急刷新），记住最快镜像路线。
  - 严格白名单与数值范围校验（仅允许切换预设 `channel`/`order`/`medusaMode`/`medusaFlags`/`versionCode`/`field21`/`deviceLevel`/`sdkFallback`/`detail*`），无法注入任意域名、URL 或凭据。
- **第 4 集及之后起播提速与官网 DoH 缓存（`EpisodeResolver.java`、`PlaybackSources.java`、`NetworkGuard.java`）**：
  - `EpisodeResolver.hasKnownNoWebRoute(seriesId, vid)` 识别官网页仅含前几集 `v1_...` 令牌的剧集；第 4 集起 `PlaybackSources.resolve()` 直接优先走 App 取源（保留 App 失败后官网兜底，不影响前 3 集令牌页与旧数字页），消除 6–10 秒无效官网数字页超时等待，并同步加速下集预取、投屏与下载。
  - `NetworkGuard.officialAddresses()` 可信 DoH 通道复用 `resolveViaDoh()` 的 180 秒缓存（维持 `1.1.1.1 → 1.0.0.1 → 1.12.12.12 → 223.5.5.5` 顺序与严格 `publicAddress()` 校验），`dohHttp()` 超时按调用方剩余截止时间收敛。
  - `NetworkGuard.publicAddresses()` 新增严格 RFC 2544 Fake-IP（仅 `198.18.0.0/15`）识别与 DoH 自动兜底，不放宽任何回环或局域网内网地址拦截。

## 验证

- **离线单测与检查全绿**：
  - `run-registered-playback-model-tests.sh`：`PlayerSignerTest`（47）、`PlaybackSignerV5Test`（338）、`PlaybackRuntimeConfigTest`（41）、`AppEpisodeListTest`（92）、`RegisteredPlaybackModelTest`（31 组 / 347 项）、`SdkPlaybackVectorsTest`（77）、`SdkAssetsTest`（39）、JS 投影与派发校验全部通过。
  - `run-episode-resolver-tests.sh`：`EpisodeResolverTest`（305）、`EpisodeResolverTransportTest`（48，含 `hasKnownNoWebRoute` 新增用例）全绿。
  - `run-guest-playback-resolver-tests.sh`、`scripts/check-android-model-cancel-ownership.test.mjs`、`npm run check:android`（62/62）全绿。
  - `lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease` 零报错通过。
- **静音模拟器端到端实测（均实播 1080P 出画面并关闭模拟器）**：
  - 手机版（`phone36`）：《万妖图录传第十五季》第 12 集 `player/v1 f21=369 dev` 正常下载解密并流畅播至 `00:27 / 00:58`。
  - 原生电视版（`tv34_dpad`）：《母凭子贵后被皇家宠上天3》第 9 集 `webSkippedNoToken` → 单次命中 `player/v1 f21=369 dev`（**251ms**，下集预取 **241ms**），`1080×1920` 全屏出画面播放。
  - TV WebView 版（`tv34_dpad`）：《少夫人来自东北3》未缓存剧集 `webSkippedNoToken` → 单次命中 `player/v1 f21=369 dev`（**204ms**，下集预取 **169ms**），点击约 1.2 秒即完成下载解密起播，1080P 全屏出画面。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.14/code137（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.14/Hongguo-0.13.14-phone-release-compatible-arm64-v8a.apk) | `c3b3f284a201b4560275898b9eeba54572aede3bd834801b613a04087e04de78` | 6634880 |
| [phone 0.13.14/code137（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.14/Hongguo-0.13.14-phone-release-compatible-armeabi-v7a.apk) | `cd81e224388c535fd4a99abfd652b7c14467d9ac0a115041e9217e4fb7f059ad` | 6773901 |
| [phone 0.13.14/code137（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.14/Hongguo-0.13.14-phone-release-compatible.apk) | `3dbe4bee8271a423ea6d061b2136b3ff51d012395d969e5f61c4a29cea86bf6c` | 8546948 |
| [tv 0.13.14/code137（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.14/Hongguo-0.13.14-tv-release-compatible-arm64-v8a.apk) | `2cbd390c979676eebf70250f2f8b02a1612153ef22c0d5b7b43a10c363929d5a` | 6629116 |
| [tv 0.13.14/code137（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.14/Hongguo-0.13.14-tv-release-compatible-armeabi-v7a.apk) | `1abe39f18908c1a333a437ef361410e9fe88b0288f4471557383b47e0976ab4d` | 6768137 |
| [tv 0.13.14/code137（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.14/Hongguo-0.13.14-tv-release-compatible.apk) | `6b6b758ed135e7f9101175a15c41621773496c4be971502f1c0a7258c50f2488` | 8541188 |
| [tvNative 0.1.45/code46（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.1.45/HongguoNative-0.1.45-tvNative-release-compatible-arm64-v8a.apk) | `1c6a3fe19c434ede29bec5803c089fdb7044638059dde6524e1920d4016f195d` | 48451615 |
| [tvNative 0.1.45/code46（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.1.45/HongguoNative-0.1.45-tvNative-release-compatible-armeabi-v7a.apk) | `9dcc539744b4525c87be44b25ba0c086cb33f3b2f5872c6aca793bdd0c648a28` | 44691073 |

全部 8 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物及 `android/update-phone.json`、`android/update-tv.json`、`android/update-tvnative.json` 完全一致。

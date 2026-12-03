# Android 0.13.17（phone / tv）与 tvNative 0.1.46 发行记录（2026-12-03，默认 f21=369 / 报错自动热刷新 / 应用内一键更新配置）

冻结源码：`3f4a3dc`（双标签 `v0.13.17` 与 `v0.1.46`：手机与 TV WebView 提版至 `0.13.17 / code 140`，原生电视 `tvNative` 提版至 `0.1.46 / code 47`，`minSdk 23`）。本轮在纯净冻结源码（不含工作区未提交的 IPTV 在研改动）上共构建 8 个兼容签名正式包（手机 3 包、TV WebView 3 包、原生电视 2 包），均通过 `lintVital*`、`aapt`、`apksigner` 与 `ANDROID_RELEASE_OK (9/9)` 兼容证书校验（`3a883cc4…53ab`）。

## 背景与内容

- **上游停用 `field21 = 312` 紧急热切与内置默认全面切换（`android/playback-runtime.json`、`PlaybackRuntimeConfig.java`、`src/native/app-source.js`）**：
  - 2026-12-03 约 18:25 起红果上游下线 V5 `field21 = 312`，`video_detail/v1/` 一律返回 `StatusCode: 110001 ("未知异常")`，classic `312` 取源线路同步变空。已先通过提交 `020b1cb` 推送 `android/playback-runtime.json` 热切至 `medusaMode = "device"` + `field21/deviceField21/detailField21 = 369`；本版将客户端内置 `Policy.DEFAULT` 同步切至真机 `f21 = 369` 与 5 条不重复线路（`player_v1_device` → `preload_device` → `preload_backup` → `video_tab_device` → `video_tab_alt`），冷启无缓存首点即可直接命中；桌面端 `src/native/app-source.js` 同步切至 `369`。
- **报错当场自动热刷新并原地重试（`PlaybackRuntimeConfig.java`、`AppEpisodeList.java`、`RegisteredPlaybackModel.java`）**：
  - 彻底解决旧版 2 小时缓存期内点剧报错不触发刷新的痛点：后台缓存 TTL 由 2 小时缩短至 **30 分钟**，报错刷新冷却缩短至 **2 分钟**，镜像扩充至 8 路（新增 `gcore.jsdelivr.net`）并升级为 **4 路并发竞速 + `Cache-Control: no-cache`**，纯 Java 保持 `minSdk 23` 兼容。
  - `AppEpisodeList.load()` 遇 `BUSINESS_REJECTED`（如 `110001`）或 `EMPTY_RESPONSE`、`RegisteredPlaybackModel.fetch()` 前台取源遇全空或 `BUSINESS_DENIED` 时，自动在当前预算内同步拉取最新远程配置并在规则变动后当次原地重新签名重试，不再让用户卡 2 小时缓存。
- **应用内一键手动更新线路配置（`NativeBridge.java`、`src/android/bridge.mjs`、`src/android/App.jsx`、`TvNativeActivity.java`、`scripts/check-android-project.cjs`）**：
  - 新增 `getPlaybackConfig` / `refreshPlaybackConfig` 桥接方法（独立线程，不占播放/搜索队列），并在 `scripts/check-android-project.cjs` 新增主桥接 JS↔Java 方法双向一致性静态校验。
  - 手机与 TV WebView「关于」页新增「播放线路配置」卡片（显示当前模式 / `f21` / 来源镜像 / 规则时间与「更新线路配置」一键按钮）；原生电视版 `tvNative`「设置」页同步新增「播放线路配置 → 远程线路热配置（立即更新）」。

## 验证

- **离线单测与校验全绿**：
  - `bash android/tests/run-registered-playback-model-tests.sh`：`PlayerSignerTest`（47）、`PlaybackSignerV5Test`（338）、`PlaybackRuntimeConfigTest`（51，含并发/手动/报错同步热刷与冷却测试）、`AppEpisodeListTest`（96，含 `110001` 与空包原地自动热刷恢复）、`RegisteredPlaybackModelTest`（31 组 / 351 项，含全空原地热刷恢复）、`SdkPlaybackVectorsTest`（77）、`SdkAssetsTest`（39）、JS 投影与派发校验全绿。
  - `bash android/tests/run-episode-resolver-tests.sh`（305 + 48）、`bash android/tests/run-guest-playback-resolver-tests.sh`（679 + 223）、`scripts/check-android-model-cancel-ownership.test.mjs`（128）、`npm run check:android`（62 + 主桥/IPTV 双向校验）全绿。
  - `lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease` 与 6 个手机/TV 包 `ANDROID_RELEASE_OK (9/9)` 零报错通过。
- **实网端到端验收**：
  - `PlaybackRuntimeConfig.refreshManual()` 经 4 路并发镜像 **1.7s** 拉取最新远程配置并落盘；
  - 模拟旧 `classic / f21=312` 过期缓存点击《初见玫瑰》，实网触发 `110001` → 自动热刷为 `device / f21=369` → 当次点击 **2.4s** 内原地恢复拿到全部 78 集 → 第 5 集 **390ms** 返回 `1080×1920` 片源；桌面端 `fetchAppEpisodeList` 实测同步恢复 78 集。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.17/code140（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.17/Hongguo-0.13.17-phone-release-compatible-arm64-v8a.apk) | `c9b919eb07846a444fdc31f98bba6f9c5871741f58b1344698399427bb014122` | 6396349 |
| [phone 0.13.17/code140（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.17/Hongguo-0.13.17-phone-release-compatible-armeabi-v7a.apk) | `19237e022464532fce7034ae60dc94455051db2494732d126ac54d9f5ec46ce7` | 6535370 |
| [phone 0.13.17/code140（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.17/Hongguo-0.13.17-phone-release-compatible.apk) | `43d49dea8a57cd7c39c2fbabe7359ce59f77bb66b6b3d92ecbf7970468fd8102` | 8308421 |
| [tv 0.13.17/code140（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.17/Hongguo-0.13.17-tv-release-compatible-arm64-v8a.apk) | `3fc170504e5feff123fa22ff2caed81e78065615c31d6dcf3c1a980f95e34072` | 6387789 |
| [tv 0.13.17/code140（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.17/Hongguo-0.13.17-tv-release-compatible-armeabi-v7a.apk) | `86b82588cd8d62d079e6e5d401d48ce644f9af6690d07fe568dce8c0ef04c013` | 6526810 |
| [tv 0.13.17/code140（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.17/Hongguo-0.13.17-tv-release-compatible.apk) | `ee234dafb2c803180513f47f1e961ea28ce96c82765074ef0cf32317aaa436ed` | 8299857 |
| [tvNative 0.1.46/code47（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.1.46/HongguoNative-0.1.46-tvNative-release-compatible-arm64-v8a.apk) | `ce3388e2a38f305e163043c4c1183a91a40dae2ef0bb9b6b43c6b90e01f9621e` | 48209128 |
| [tvNative 0.1.46/code47（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.1.46/HongguoNative-0.1.46-tvNative-release-compatible-armeabi-v7a.apk) | `44974db676a9f08c6b488088ae8e0f5f7be59849a6a653979f95398b121752d9` | 44448587 |

全部 8 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物及 `android/update-phone.json`、`android/update-tv.json`、`android/update-tvnative.json` 完全一致。

# Android 手机 / TV WebView `0.13.33` 与原生 TV `tvNative 0.1.56` 联合发行记录（2026-12-16）

## 发行标识

- **冻结源码提交**：`5c1ab34`
- **发布仓库**：`skydeadpeng/hongguo-android-cast`
- **手机版 & TV WebView 版**：`0.13.33`（`versionCode = 156`，`minSdk = 26`，标签 `v0.13.33`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.13.33
  - 更新清单：`android/update-phone.json`、`android/update-tv.json`（均含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段）
- **原生 TV 版（无 WebView）**：`0.1.56`（`versionCode = 57`，`minSdk = 21`，标签 `v0.1.56`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.1.56
  - 更新清单：`android/update-tvnative.json`（`minSdk = 21`，含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段；Android 4.2–4.4 老设备由 `UpdatePolicy` 自动保留在 `0.1.48`）
- **签名证书**：沿用兼容证书（SHA-256 `3a883cc41a4ce34b462a8c12c0d289e6c985d3e2c0d6ecf2b516b5cc75e353ab`），各端设备可直接覆盖升级并完整保留本机数据。

## 核心改动

### 一、红果官网反爬挑战拦截导致剧集详情「加载未成功」修复
1. **根因确认**：
   - 2026-12-16 起红果官网 `hongguoduanju.com` HTML 路由（`/player/<series_id>`、`/detail?series_id=<series_id>`）不再返回含 `window._ROUTER_DATA` 的 SSR 页面，而是返回 `byted_acrawler` 脚本挑战空壳（同时 `/api/search/result` 返回 `Access Denied`）。
   - WebView 端 `src/android/source.mjs` 的 `detail(seriesId)` 此前先请求官网页 `loadDetail(...)` 时未捕获失败回退至 `appDetail`（`appEpisodeList`），导致点开任意短剧在重试一次后提示 `《剧名》加载未成功：分集加载未成功，请重试` 并退回列表。
2. **修复方案**：
   - `src/android/source.mjs`：`detail(seriesId)` 在官网页缺失 `_ROUTER_DATA` 或请求失败时自动回落 `appDetail({ seriesId, webIds: [] })`，补齐 `completeDetail` 对 App 侧简介、集数角标、标签与多季信息的投影，并开启 5 分钟快速熔断直连窗口（后续点开短剧及 `auto` 清晰度手动缓存直接走签名 App 接口免等待）；`src/native/android-bridge.js` 同步为桌面壳补齐 `appEpisodeList` 与签名 `searchQuery`。
   - `AppEpisodeList.java` 与 `SiteCatalog.java`：从 `novel/player/video_detail/v1/` 提取 `category_schema`（兼容 JSON 字符串与数组）题材标签与多季元数据；`SiteCatalog.loadDetail` 遇无 `_ROUTER_DATA` 页面立即开启 5 分钟熔断直走签名 App 详情，跳过二次冗余网页探测。

### 二、首集与连播 1080P 原画直连、低版本签名 HEIC 封面兜底与口令直开优化
1. **首集原画直连**：`EpisodeResolver` 新增 `rememberAppOnlySeries(seriesId, vids)`，将纯 App 详情加载的剧集全集标记为无网页路由（`hasKnownNoWebRoute == true`），使 `PlaybackSources` 在默认 `auto` 模式下点播第 1 集及自动连播直接优先走 `RegisteredPlaybackModel` 高清线路（实测 ~317 ms 命中 `1920x1080`，保留失败后网页兜底）。
2. **签名 HEIC 封面公开 WebP 兜底**：针对 `video_detail/v1/` 返回的带签名 `*.fqnovelpic.com/novel-pic/...heic?lk3s=...` 封面在 Android 5.0–8.1（`API < 28`，无原生 `BitmapFactory` HEIC 解码）无法解码的问题，`CoverVariants.publicWebp`、`NativeBridge`、`TvPosterLoader` 与 `App.jsx`（含 `DetailCover`）新增 `https://p3-novel.byteimg.com/novel-pic/<id>~tplv-shrink:640:0.webp` 公开 WebP 兜底。
3. **扫码伴侣口令搜索**：`TvSyncHelper.searchHongguoByTitle` 切换为优先走原生签名 App 搜索 `SearchClient.search`，并对网页 JSON 搜索增加非 JSON 拦截页防护。
4. **已知边界**：仅依赖官网公开页 HTML 的只读「热门短评」弹窗在官网开启反爬挑战期间会提示暂不可用，不影响发现、搜索、详情、选集、播放与下载。

## 产物与 GitHub Releases 公开 API 回读核对（8/8 一致）

| 通道 / 标签 | 文件名 | 字节数 | 本地与 GitHub API 服务端 SHA-256 |
| --- | --- | ---: | --- |
| `phone` (`v0.13.33`) | `Hongguo-0.13.33-phone-release-compatible.apk` | `8,973,043` | `1384ff3e36f034038c837e16e2660327283a33b4983aea44be1b520348d2f979` |
| `phone` (`v0.13.33`) | `Hongguo-0.13.33-phone-release-compatible-arm64-v8a.apk` | `7,060,975` | `cdff331735b1727bfb6cfc67870d24048c8c24ce79e1776f55e7099ff51161d8` |
| `phone` (`v0.13.33`) | `Hongguo-0.13.33-phone-release-compatible-armeabi-v7a.apk` | `7,199,992` | `c1fe23872f2e3450e3fe3c216b92d7fe5999bce6b8ce50e938cbc8e3cabfc07b` |
| `tv` (`v0.13.33`) | `Hongguo-0.13.33-tv-release-compatible.apk` | `8,966,135` | `53b3326a8ae45055642acb95188a412eb558746232bea57e0537fd596ab62b24` |
| `tv` (`v0.13.33`) | `Hongguo-0.13.33-tv-release-compatible-arm64-v8a.apk` | `7,054,067` | `f7cc89b39b0bbd1f0026bb561609b700e6e46ee68f243f734a02ee9aad5189d4` |
| `tv` (`v0.13.33`) | `Hongguo-0.13.33-tv-release-compatible-armeabi-v7a.apk` | `7,193,088` | `7c6fe56ed253912cbdaaf786a4ef56a47497ba2996114ec16e8a763a81ada11c` |
| `tvNative` (`v0.1.56`) | `HongguoNative-0.1.56-tvNative-release-compatible-arm64-v8a.apk` | `28,505,846` | `f812a060b1d2d3b17078c938079c8c5cabffee67dd9f795e587d3b03c8aaa44c` |
| `tvNative` (`v0.1.56`) | `HongguoNative-0.1.56-tvNative-release-compatible-armeabi-v7a.apk` | `28,298,652` | `450e43ee1a1884fa91d07cf182cda10857a88473b7ee2800815c7ee0ea5f469e` |

## 验证汇总

- **离线单测与检查**：
  - `npm run check:android`（68/68 + `ANDROID_PROJECT_OK`）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）
  - `SiteCatalogTest`（55 项）+ `AppSearchPageTest`（17 项）、`AppEpisodeListTest`（97 项）、`CoverVariantTest`（17 项）
  - `EpisodeResolverTest`（305 项）+ `EpisodeResolverTransportTest`（52 项）
  - `NativeMediaContracts`（`NativeCryptoTransportTest` 41、`PlaybackSourcesContractTest` 213、`SOURCE_RECOVERY_OK` 50、`SOURCE_LOOKUP_OK` 34、`NATIVE_LOOKUP_OK` 22）
  - `RegisteredPlaybackModelTest`（33 组 / 372 项）、`PlaybackSignerV5Test`（338 项）、`PlaybackRuntimeConfigTest`（51 项）、`SdkPlaybackVectorsTest`（77 项）、`SdkAssetsTest`（39 项）
- **实网端到端与安装包校验**：
  - 实网官网挑战页环境下，热播剧详情熔断直连 `video_detail/v1/` 耗时 ~272 ms（完整返回分集、简介、封面、题材标签与多季信息），第 1 集自动取源 ~317 ms 命中 `1920x1080` App 原画。
  - `lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease` 零错误通过；6 个手机/TV 包通过 `check-android-release.mjs` 实包核验，全部 8 个包通过 `apksigner verify`、`aapt dump badging` 与 GitHub 公开 Releases API 服务端 SHA-256 摘要及字节数 8/8 一致性校验。

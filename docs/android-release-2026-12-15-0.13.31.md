# Android 手机 / TV WebView `0.13.31` 与原生 TV `tvNative 0.1.54` 联合发行记录（2026-12-15）

## 发行标识

- **冻结源码提交**：`d3487bd`
- **发布仓库**：`skydeadpeng/hongguo-android-cast`
- **手机版 & TV WebView 版**：`0.13.31`（`versionCode = 154`，`minSdk = 26`，标签 `v0.13.31`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.13.31
  - 更新清单：`android/update-phone.json`、`android/update-tv.json`（均含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段）
- **原生 TV 版（无 WebView）**：`0.1.54`（`versionCode = 55`，`minSdk = 21`，标签 `v0.1.54`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.1.54
  - 更新清单：`android/update-tvnative.json`（`minSdk = 21`，含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段；Android 4.2–4.4 老设备由 `UpdatePolicy` 自动保留在 `0.1.48`）
- **签名证书**：沿用兼容证书（SHA-256 `3a883cc41a4ce34b462a8c12c0d289e6c985d3e2c0d6ecf2b516b5cc75e353ab`），各端设备可直接覆盖升级并完整保留本机数据。

## 核心改动

### 一、修复剧集无真 1080p 时降档报错或跌落 360p（`AppMediaSource`、`PlaybackSources`、`PlayerActivity`）
1. **根因确认**：
   - 线上实测首页热播第 1 的《异域新序第二季》（`7717114600717569048`）及其第 1 季《鬼域新序》（`7712033187060255768`）最高实际清晰度均为 `1280×720`（服务端标 `1080p` 的档位实际尺寸同样为 `1280×720`）。
   - `AppMediaSource.rank()` 此前在有边界降档模式（`720p/1079`、`480p/719`、`360p/479`）下漏掉了 `!MediaQuality.meets(...)` 下限过滤，将更低的 `540p`/`480p`/`360p` 混入 `variants`，导致 `PlaybackSources.preparePlan()` 对所有候选执行下限校验时直接拒收整个 `720p` 与 `480p` 档位，跳过 720p/480p 直接跌至 `360p`（存在 `<360p` 或无 `360p` 时则报错无法播放）。
   - 此外，`PlayerActivity.prepareStage()` 在 `1080p` 明确返回 `QUALITY_UNAVAILABLE` 后仍执行了一次单线程 `RETRY_LOOKUP` 同档重新取源，白白增加接口耗时、消耗 `recoveryBudget` 并在快速切集时易触发重试冲突。
2. **修复方案**：
   - `AppMediaSource.rank()` 在有边界模式下同样强制 `MediaQuality.meets(size[0], size[1], quality)` 下限过滤，并对 `ceiling > 0` 加守卫，与 JS 解析实现保持一致。
   - `PlaybackSources` 新增 `isQualityUnavailable(Exception)`；`PlayerActivity.prepareStage()` 在命中无该档片源时跳过同档重取源直接切换下一档，状态提示更新为「当前清晰度无片源 · 自动切换至 …」。手动下载（缓存 / 批量下载）仍按既有契约严格遵循所选清晰度不自动降级。

### 二、修复纯 IPv4 电视轮询 IPv6 节点跌落 `video_tab` 纯 `bytevc2`（VVC）报错（`RegisteredPlaybackModel`）
1. **根因确认**：
   - 播放接口域名（`api5-normal-sinfonlinea.fqnovel.com`、`reading.snssdk.com`、`api5-normal-sinfonlineb.fqnovel.com`）的 DNS 同时返回 IPv4 与 IPv6 记录；此前 `ModelHttpTransport.nextNode()` 盲目按索引轮询并单点绑定 IP，纯 IPv4 电视/模拟器轮到 IPv6 段时连续打挂 3 条 POST 线路并回落到 `video_tab` GET。
   - 而 `video_tab` 对《鬼域新序》第 1 集与《异域新序第二季》第 1 集仅返回 Android 无法解码的 `bytevc2`（H.266/VVC），此前 `RegisteredPlaybackModel` 未校验兼容编码即直接采纳，导致 `auto` 也会报错或播放器内切清晰度异常掉档。
2. **修复方案**：
   - `ModelHttpTransport.selectNode()` 在双栈 DNS 下优先轮询 IPv4 节点（纯 IPv6 网络仍保持 IPv6 轮询），`orderPinnedAddresses()` 将选中节点置首并保留同组其余 IPv4/IPv6 地址供 OkHttp 故障转移。
   - `RegisteredPlaybackModel` 新增 `hasCompatibleCodec()` 检查；`resolve()` / `fetch()` 遇到仅含不可解码编码（如 `bytevc2`）的路线时不提前短路，继续尝试其余路线、身份轮换或 SDK 兜底；仅当所有路线均无 H.264/HEVC 时才返回该模型交由上层给出明确提示。

### 三、TV WebView 详情页主操作区上移与自动聚焦（`App.jsx`、`style.css`、`tv-input-guard.mjs`）
- 移除 TV 端底部粘性 `.play-actions` 固定栏，将 **`播放 / 继续播放 · 第 N 集`**、**`缓存`** 与 **`追剧`** 合并置于封面右侧标题与标签下方的一排主操作按钮，简介收紧至 3 行，一屏内即可看到主操作按钮与分季/选集标题（手机端底部操作栏保持不变）。
- TV 详情加载完成后，若焦点仍停留在 `< 返回` 或页面主体，自动将焦点移至播放按钮（按 1 次确认键即可起播）；`.tv-detail-actions` 纳入 `TV_GRID_SELECTORS`，优化遥控器左右切按钮、最左回侧栏、上回返回与下进分季/选集的焦点流。

## 产物与 GitHub Releases 公开 API 回读核对（8/8 一致）

| 通道 / 标签 | 文件名 | 字节数 | 本地与 GitHub API 服务端 SHA-256 |
| --- | --- | ---: | --- |
| `phone` (`v0.13.31`) | `Hongguo-0.13.31-phone-release-compatible.apk` | `8,952,279` | `b40cf2466bcd42123968bfc871966c1b785595c146b65d58f04fa42cbce1ebaf` |
| `phone` (`v0.13.31`) | `Hongguo-0.13.31-phone-release-compatible-arm64-v8a.apk` | `7,040,207` | `351f373ada9911fc7b67d94ed97936d9511346cd6d0045f396e354d84ad53c63` |
| `phone` (`v0.13.31`) | `Hongguo-0.13.31-phone-release-compatible-armeabi-v7a.apk` | `7,179,228` | `7596fc54e0351cb4dd664bb98a965be8c825d23312c1b0ac8b0c78139f635d83` |
| `tv` (`v0.13.31`) | `Hongguo-0.13.31-tv-release-compatible.apk` | `8,944,135` | `bbc407fd7f0365b00f45dd816e86fb3c0ca5de00b32a5701a5d7a985d9d391d2` |
| `tv` (`v0.13.31`) | `Hongguo-0.13.31-tv-release-compatible-arm64-v8a.apk` | `7,032,067` | `11c5b6b0c897a720bfbecba48719e81a2b4109bd002b6b5dfeb6e966f66d6252` |
| `tv` (`v0.13.31`) | `Hongguo-0.13.31-tv-release-compatible-armeabi-v7a.apk` | `7,171,084` | `ba6b697a8687e5ed5bfca600b8a816ef0dca16960d3391d7b3107831e6eb8d34` |
| `tvNative` (`v0.1.54`) | `HongguoNative-0.1.54-tvNative-release-compatible-arm64-v8a.apk` | `28,487,955` | `aed4370967ab28e5d49e875367e31e73287a85fb3007d63282c2eb1cd8b1cf9b` |
| `tvNative` (`v0.1.54`) | `HongguoNative-0.1.54-tvNative-release-compatible-armeabi-v7a.apk` | `28,280,757` | `4f36d815be43ba7b4e860b1f86543b41f2a3923d588b72c33b84f39627eb9682` |

## 验证汇总

- **离线单测与行为契约**：
  - `AppMediaSourceTest`（39/39，含无真 1080p 有边界 720p/480p/360p 过滤回归用例）+ `SpadeDecoderTest`（11/11）
  - `RegisteredPlaybackModelTest`（33 组 / 372 项，含双栈 IPv4 优先轮询与 `bytevc2`-only 路线回落回归用例）+ `SDK_ASSETS_OK`（39）+ `REGISTERED_MODEL_DISPATCH_OK`（35）
  - `run-native-media-contract-tests.sh`（`NativeCryptoTransportTest` 41、`PlaybackSourcesContractTest` 213、`SOURCE_RECOVERY_OK` 9/50、`SOURCE_LOOKUP_OK` 6/34、`NATIVE_LOOKUP_OK` 8/22）
  - `run-playback-failure-activity-tests.sh`（24 组 / 84 项）、`run-adaptive-recovery-quality-tests.sh`、`run-playback-resolution-source-tests.sh`（11 组 / 45 项）、`run-playback-native-recovery-tests.sh`（14 组 / 78 项）、`run-player-hud-tests.sh`（104 + 79）、`AdaptiveActivityTest`（51 项）
  - `npm run check:android`（67/67，含 TV 详情主操作区方向键边界回归用例 + `ANDROID_PROJECT_OK`）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）
- **静音 TV 模拟器实测（`tv34_dpad`，全程静音）**：
  - 清晰度设为 `1080p` 下实测《鬼域新序》第 1/2 集、播放器内重切 `1080p` 与《异域新序第二季》第 1 集：均仅 2 次 `player/v1` 请求即直落 **`当前 720p（首选 1080p） · 实际 1280×720`** 清晰播放，零 `sourceRefetch`、零 `video_tab`/`bytevc2` 误落。
  - 实测 TV 详情页新布局：播放/缓存/追剧并排位于封面右侧标题下方，进详情自动聚焦播放按钮，遥控器左右/上下键流转与一键起播验证通过。
- **安装包校验**：`lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease` 零错误通过；6 个手机/TV 包通过 `check-android-release.mjs` 实包核验，全部 8 个包通过 `apksigner verify`、`aapt dump badging` 与 GitHub 公开 Releases API 服务端 SHA-256 摘要及字节数 8/8 一致性校验。

# Android 0.13.12 发行记录（2026-12-02，红果 7.4.5.32 V5 取源恢复与短剧趋势雷达）

冻结源码：`d91ea98`（标签 `v0.13.12`，修复 2026-12-02 红果上游风控变更导致的「App 接口未返回有效数据」取源失效，同时合入发现页「趋势雷达」与热播榜日涨跌角标；手机 / TV WebView 提版 `0.13.12 / code 135`，原生电视 `tvNative` 无改动维持 `0.1.43 / code 44`）。本轮同步发布手机版与 TV WebView 版共 6 个兼容签名安装包，均在冻结源码上构建并通过证书兼容性校验与 `lintVital`。

## 背景

2026-12-02 中午起，红果服务端同步收紧两处校验：旧版 `7.4.3.32` 档案请求 `player/v1` 一律返回 `HTTP 200 / 0 字节`（同时旧版 SDK 素材下载地址亦已 `HTTP 404`），且 V5 签名中旧的 Medusa `field21 = 377` 在 `preload/v1`、`player/v1`、`video_tab` 均被切空，导致手机 / TV WebView 两端全部回落失败并报「App 接口未返回有效数据」。

## 内容

- **升级红果 V5 播放取源至 `7.4.5.32` + Medusa `field21 = 312`**（`PlaybackSignerV5.java`、`RegisteredPlaybackModel.java`）：
  - 改为由纯 Java V5 `7.4.5.32` + `field21 = 312` 五级梯子领衔：`POST reading.snssdk.com/novel/player/multi_video_model/preload/v1`（`device_level = 4`）→ `POST api5-normal-sinfonlineb.fqnovel.com/novel/player/multi_video_model/preload/v1` → `POST api5-normal-sinfonlinea.fqnovel.com/novel/player/multi_video_model/player/v1`（`device_level = 1`）→ `GET api5-normal-sinfonlineb.fqnovel.com/reading/bookapi/video_tab/multi_video_model/v1/` → `GET api5-normal-hl.fqnovel.com/reading/bookapi/video_tab/multi_video_model/v1/`；`preload/v1`（`device_level = 4`）与 `player/v1`（`device_level = 1`）实测在 `360P–1080P` 全档稳定返回安卓硬解兼容的 `bytevc1/HEVC` 片源（规避 `video_tab` 低档仅下发 `bytevc2`）。
  - 旧 `7.4.3.32` `SdkPlaybackClient` 退为全梯子空响应后的最终兜底，32 位与 64 位设备冷启首播均不再阻塞等待 SDK 初始化。
  - `ModelHttpTransport.validate()` 精确放行上述新增主备域名与路径组合，继续拦截非法 host/path/method；`nextNode()` 补充零长度与整数溢出保护。
- **修复嵌套编码字段识别**（`AppMediaSource.java`）：
  - `decode()` 补齐读取 `video_meta.codec_type` 回退，解决 `preload/v1` 响应结构下输出空 `codec` 字段的问题。
- **发现页新增「趋势雷达」与热播榜趋势角标**（`DramaRadarClient.java`、`DramaRadarRequests.java`、`NativeBridge.java`、`src/android/drama-radar.mjs`、`src/android/App.jsx`、`src/android/bridge.mjs`、`src/android/style.css`、`src/native/android-bridge.js`）：
  - 接入 `skydeadpeng/drama-radar` 每日趋势摘要 JSON，沿用国内镜像梯子 + jsDelivr + GitHub Pages 兜底及 6 小时本地缓存（严格 Schema 校验与旧缓存回退）。
  - 发现页新增「趋势雷达」专区，提供「潜力新剧 / 收藏飙升 / 名次飙升 / 热度增速 / 首次上榜 / 7日黑马」6 个子榜，并在四大官方热播榜海报卡片叠加日涨跌趋势角标。

## 验证

- **离线单测与门禁**：
  - `android/tests/run-registered-playback-model-tests.sh`：`PlayerSignerTest` 47 项、`PlaybackSignerV5Test` 326 项、`AppEpisodeListTest` 92 项、`RegisteredPlaybackModelTest` 30 组 / 334 项、`SdkPlaybackVectorsTest` 77/77、`SdkAssetsTest` 39 项、`registered-model-projection`、`RegisteredModelDispatchTest` 35 项全绿。
  - `android/tests/run-app-media-source-tests.sh`（11 + 32 项）、`android/tests/run-episode-resolver-tests.sh`（305 + 42 项 + SDK35 编译）、`android/tests/run-drama-radar-tests.sh`（20/20）、`scripts/check-android-drama-radar.test.mjs`（2/2）、`android/tests/run-playback-progress-tests.sh`（9 组 / 24 项）、`android/tests/run-iptv-tests.sh`（205/205）、`android/tests/run-tvbox-core-tests.sh`（101/101）、`npm run check:android`（62/62 + `ANDROID_PROJECT_OK`）全绿。
  - `lintVitalPhoneRelease` 与 `lintVitalTvRelease` 零报错；6 个兼容签名正式包经 `check-android-release.mjs --compatible-with`（对比 `0.13.11` 同端正式包）均 10/10 通过，签名证书 `3a883cc4…53ab` 一致。
- **真实线上接口与真实素材下载解密校验**：
  - 主机 JVM 直连实测 2 部红果剧集第 10 / 16 / 25 / 92 集（含 `auto`、`720p`、上限 `720`）：均在 `168–546 ms` 内返回 `1080p`/`720p` `hevc` 片源与 32 位 CENC 密钥。
  - 真实下载第 10 集密文（`7,742,831` 字节），经 `CencDecryptor.decryptInPlace` 解密并通过 `ffprobe`（`hevc`、`1080×1920`、`2481` 帧、`99.27s`）与 `ffmpeg` 5 秒零报错解码（临时素材已自动删除）。
- **静音模拟器实测**（`phone36`，`-no-audio` 且媒体音量归零，测试结束已关机清理）：
  - 手机版随机打开《奇门山河录第二季》点第 10 集，日志确认 `HongguoV5: preload/v1 host=reading.snssdk.com ... http=200 bytes=4143`（287 ms 首跳命中并解出 8 条候选片源）；TV WebView 版同机安装并验证首页、详情与进入《初见玫瑰》第 6 集唤起 `PlayerActivity`。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.12/code135（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.12/Hongguo-0.13.12-phone-release-compatible-arm64-v8a.apk) | `6461d385382c5f05b335ae2daf76b4996cc37937f294a7ef24c8aa2d6a0a94d9` | 6627940 |
| [phone 0.13.12/code135（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.12/Hongguo-0.13.12-phone-release-compatible-armeabi-v7a.apk) | `85d1a39402f71ee50949b6724f72ead00e8edb1c826a14cb0dd6505bafaf8f05` | 6766961 |
| [phone 0.13.12/code135（通用多架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.12/Hongguo-0.13.12-phone-release-compatible.apk) | `52ad4b6477744600437dfad3b7c2842e39a6f65cd514b391a6351d572d776bdc` | 8540012 |
| [tv 0.13.12/code135（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.12/Hongguo-0.13.12-tv-release-compatible-arm64-v8a.apk) | `58d39554e21d4c7baddd4bf3eca639f32631bbac05010f916d61afa2eabfa639` | 6622604 |
| [tv 0.13.12/code135（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.12/Hongguo-0.13.12-tv-release-compatible-armeabi-v7a.apk) | `54d7ac1fd8748a4ecb3bd93a04d956431a940db508bd1e31ed30040707c47a54` | 6761625 |
| [tv 0.13.12/code135（通用多架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.12/Hongguo-0.13.12-tv-release-compatible.apk) | `60a06828dbb7e66b3b3f4d26c8a0d749cce73b62cddc8db0db7f014f2060d425` | 8534672 |

全部 6 个资产均已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物及 `android/update-{phone,tv}.json` 完全一致。

## 限制

- 本机测试环境启用了代理 TUN Fake-IP（`198.18.x.x`），模拟器内媒体 CDN 域名会触发既有 `NetworkGuard` 非公网地址拦截；真实媒体下载、CENC 解密与 `ffprobe`/`ffmpeg` 解码验收是在主机端用同一套 Java 取源与解密代码完成的。
- 本轮仅发布手机与 TV WebView 版本；`tvNative` 原生电视版未发新版（维持 `0.1.43`，源码共享 `RegisteredPlaybackModel` 改动，后续发版即包含）。

# Android 0.13.20（phone / tv）发行记录（2026-12-04，Media3 兼容解码、IPTV 回看/自动续播、Keystore 网盘加密、字幕进阶、扫码推搜词、WebDAV 同步与原生后台批量下载）

冻结源码：`a7c10e3`（标签 `v0.13.20`，手机与 TV WebView 提版至 `0.13.20 / code 143`）。本轮共构建 6 个兼容签名正式包（手机 3 包、TV WebView 3 包），均通过 `lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease`、`aapt`、`apksigner` 与 `ANDROID_RELEASE_OK (11/11)` 校验（兼容证书 `3a883cc4…53ab`）；原生电视版 `tvNative` 维持 `0.1.46 / code 47` 不变。

## 核心改动

- **红果与 21 源接入 Media3 兼容解码层（`Media3VodLayer`、`SoftDecoder`、`PlayerActivity`）**：
  - 在 `tvbox` 源码集（仅 `phone` / `tv` 编译，`tvNative` 零依赖与包体不变）新增 `Media3VodLayer`，复用现有 Media3 ExoPlayer 承接系统 `MediaPlayer` 遇格式不兼容或异常（含 `MEDIA_ERROR_MALFORMED`）时的自动/手动「Media3 兼容解码」回退，完整衔接倍速、画面比例、遥控器操控与自动连播。
- **IPTV 标准回看与进直播自动续播（`IptvParser`、`IptvStore`、`IptvEpgEngine`、`IptvPlayerActivity`、`IptvBridge`、`IptvPage.jsx`）**：
  - 完整解析并持久化 M3U `catchup` / `catchup-source` / `catchup-days` 属性，支持 `${(b)...}`/`${(e)...}`/`{utc}`/`{utcend}`/`{Y}{m}{d}` 与默认 `?playseek=` 回看地址构造，并复用回环 SSRF 拦截。
  - 节目单弹窗对可回看的已播节目提供 `[回看]` 直点入口，播放顶栏显示琥珀色「回看」状态徽章与「返回直播」按钮，回看播毕自动回到实时直播。
  - 订阅管理新增「进直播自动续播上次频道」开关（持久化于 `IptvStore` 并纳入非敏感备份/还原），单次会话仅自动触发一次避免反复拉起。
- **TVBox Keystore 网盘加密库与字幕进阶调节（`TvBoxPanVault`、`TvBoxStore`、`TvBoxSubtitleHelper`、`TvBoxPlayerActivity`）**：
  - 新增 `TvBoxPanVault`（`AndroidKeyStore` 别名 `hongguo_tvbox_pan_v1`、`AES/GCM/NoPadding` + 作用域 AAD、`v1:gcm:` 前缀）：网盘 Cookie/Token 与 WebDAV 密码全部加密落盘 `pan.json`，自动迁移旧明文并清理遗留磁盘明文 `pan/*.txt`（`TvBoxProxyServer` `/file/` 改为纯内存输出）。
  - 新增 `TvBoxSubtitleHelper` 支持 SRT / WebVTT / ASS 时间轴精确平移重写；`TvBoxPlayerActivity` 使用 `DefaultDataSource.Factory` 包裹 `OkHttpDataSource.Factory` 兼容本地偏移字幕文件与全部远程网络策略，并在「音轨与字幕」弹窗提供 4 档底部高度位置、时间偏移调节及 SAF 本地 `.srt/.vtt/.ass` 外挂字幕选择。
- **局域网扫码推搜词与 HTTPS WebDAV 跨端同步（`TvBoxLanPushServer`、`WebDavSyncClient`、`TvBoxBridge`、`App.jsx`、`TvBoxPage.jsx`）**：
  - 局域网扫码伴侣页新增第 0 号卡片「手机打字推送搜索词」，可一键把关键词推向 TVBox 全站搜索或红果短剧搜索，免去电视遥控器逐字输入。
  - 新增 `WebDavSyncClient` 支持 IPTV + TVBox 非敏感数据跨端备份与恢复（生产环境严格强制 `https://`、拦截回环 SSRF、支持 `PROPFIND`/`HEAD`/`PUT` 与 409→`MKCOL` 自动建目录、限制单次下载 ≤4 MB；密码经 `TvBoxPanVault` 加密存储，严禁上传网盘/账号凭据或自动开启 `allowJar`）。
- **红果原生后台批量下载队列（`BatchDownloadQueue`、`NativeBridge`、`bridge.mjs`、`App.jsx`、`style.css`）**：
  - 批量下载下沉为进程级原生后台线程队列（复用 `PlaybackSources.resolve`、`DownloadManager` 与 `LibraryStore`），离开详情页后仍持续解析入队；详情页与「下载」页均展示实时后台进度条与一键「停止后续取源」按钮。
  - 实测中修复详情页批量下载主按钮在 `.about-links .button` 规则下灰底白字对比度过低的问题，并将默认终止集数收敛至单批 200 集上限。

## 验证

- **离线单测与三端构建校验全绿**：
  - `npm run build:android:ui && npm run check:android`：**62/62 通过**（`ANDROID_PROJECT_OK phone+tv native_bridge independent_source iptv_bridge_parity`）。
  - `bash android/tests/run-iptv-tests.sh`：**434 项全部通过**（含回看模板、SSRF 拦截与 `autoPlayLast` 持久化用例）。
  - `bash android/tests/run-tvbox-core-tests.sh`：**132 项全部通过**（含 `TvBoxPanVault`、`TvBoxSubtitleHelper`、`WebDavSyncClient` 及零凭据泄露校验）。
  - `bash android/tests/run-player-hud-tests.sh`（84 + 65）、`run-update-checkpoint-tests.sh`（38）、`run-source-cast-tests.sh`（44 + 5）、`run-cover-variant-tests.sh`（12）、`check-android-browser-receiver.mjs`（9 组 / 48 项）、`check-android-source-proxy.mjs` 全部通过。
  - `lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease` 及 6 个兼容签名正式包 `ANDROID_RELEASE_OK (11/11)` 全部零报错通过。
- **双静音模拟器真实素材端到端验收**（`phone36` API 36 + `tv34_dpad` API 34，均 `-no-audio` 启动且确认 `volume_music_speaker = 0`，非彩条真实内容，验收后已安全关机）：
  - **实测发现并当场修复的 2 项界面问题**：① `.about-links .button` 覆盖了 `.button.primary` 红底导致「开始下载」按钮发灰白字，收敛为 `.about-links .button:not(.primary)`；② 超长剧集默认 `batchEnd` 超出后台 200 集上限，收敛默认值为 `Math.min(episodes.length || 1, 200)` 并在重编 6 包后复测通过。
  - **手机版（`phone36` API 36）**：发现页热播榜与续看封面全彩清晰加载；随机真实短剧《灵葫仙缘：凡夫问道》第 1 集流畅出画面；IPTV 330 台订阅管理「进直播自动续播上次频道」开关与 `IptvPlayerActivity` 正常进入无 ANR；实连局域网伴侣 HTTP 服务验证第 0 卡推搜词页（`PASS_HTML_SEARCH_CARD`）、API 36 真机 `AndroidKeyStore` AES-256-GCM 写入网盘配置成功且 `/api/backup` 确认零凭据泄露（`PASS_BACKUP_NO_PAN_LEAK`）、推送 `search_push`（`target=hongguo`, `keyword=仙缘`）自动跳转搜索并命中 207 条结果；TVBox 真实影片《去你的岛》Media3 硬件解码 `1920×800 H.264/AAC` 流畅出画面，打开「音轨与字幕」并成功调起系统 SAF 文档选择器。
  - **电视版（`tv34_dpad` API 34）**：大屏深色主题封面与《初见玫瑰》（全 78 集）详情正常加载，修复后的红色「开始下载 78 集」主按钮清晰醒目；点击触发原生 `BatchDownloadQueue` 并切至「下载」页验证后台持续运行与进度横幅（`后台批量入队中：初见玫瑰（第 1–78 集）` + 进度条 +「停止后续取源」）；IPTV 330 台 3 列网格与关于页 `0.13.20 · TV版` 正常显示，全程零崩溃与零 ANR。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.20/code143（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.20/Hongguo-0.13.20-phone-release-compatible-arm64-v8a.apk) | `aecb9d1d5612aca5fe2d520d7bd2dc8a8630f8686378d6ab20c53d34e6a3f903` | 6732296 |
| [phone 0.13.20/code143（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.20/Hongguo-0.13.20-phone-release-compatible-armeabi-v7a.apk) | `c1554c394db73c048a605b3686b5e63deb0dedbdb0c779905d247862abd39411` | 6871317 |
| [phone 0.13.20/code143（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.20/Hongguo-0.13.20-phone-release-compatible.apk) | `7b65805447b62665eb969b30c3feae1d96e93d5234d29ded9495835161c11fa5` | 8644368 |
| [tv 0.13.20/code143（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.20/Hongguo-0.13.20-tv-release-compatible-arm64-v8a.apk) | `d999af1d8666c2371952920b0d2a3e39a86bfd474dba22f0ba0214aab9b15f21` | 6725168 |
| [tv 0.13.20/code143（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.20/Hongguo-0.13.20-tv-release-compatible-armeabi-v7a.apk) | `dc88f03a48783ce116619e2a1f914afa216607c2011d17181e3f4f3b3dc6ced3` | 6864189 |
| [tv 0.13.20/code143（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.20/Hongguo-0.13.20-tv-release-compatible.apk) | `abd8f5e785776e99bde57bcdb7bbd47ef2eba5711b05082f85993dfa316afd52` | 8637240 |

全部 6 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物及 `android/update-phone.json`、`android/update-tv.json` 完全一致；`android/update-tvnative.json` 维持 `0.1.46` 不变。

# Android 手机 / TV WebView `0.13.21` 与原生 TV `0.1.47` 发行记录（2026-12-04）

## 发行标识

- **冻结源码提交**：`eb753c1`
- **发布仓库**：`skydeadpeng/hongguo-android-cast`
- **手机 / TV WebView 版本**：`0.13.21`（`versionCode = 144`，`minSdk = 26`，标签 `v0.13.21`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.13.21
  - 更新清单：`android/update-phone.json`、`android/update-tv.json`（均含 `abis` 分架构字段）
- **原生 TV 版（无 WebView）**：`0.1.47`（`versionCode = 48`，`minSdk = 23`，标签 `v0.1.47`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.1.47
  - 更新清单：`android/update-tvnative.json`（含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段）
- **签名证书**：沿用兼容证书（SHA-256 `3a883cc41a4ce34b462a8c12c0d289e6c985d3e2c0d6ecf2b516b5cc75e353ab`），覆盖升级不迁移不清理数据。

## 核心改动

### 一、手机 / TV WebView `0.13.21`
1. **IPTV 免费 HTTPS EPG 智能多源、频道列表/抽屉节目单与回看进度条**（`IptvEpgEngine`、`IptvStore`、`IptvBridge`、`IptvPlayerActivity`、`IptvPlayerSurface`、`IptvExoSurface`、`IptvPage.jsx`、`iptv.css`）：
   - 替换失效默认源（原 `diyp.112114.xyz` 超时、`epg.erw.cc` SSL 重置），改为实测可用的免费 HTTPS 体系：`DEFAULT_XMLTV_ENDPOINTS`（`https://gitee.com/taksssss/tv/raw/main/epg/112114.xml.gz`、`https://gitee.com/taksssss/tv/raw/main/epg/51zmt.xml.gz`，仅 106–220 KB gzip）与 `DEFAULT_DIYP_ENDPOINTS`（`https://epg.51zmt.top:8001/api/diyp/`、`https://epg.112114.xyz/`），并自动清理 `--免费使用` 水印；订阅管理页提供 **6 个内置免费 HTTPS EPG 源一键切换**（含 `范明明 XMLTV`）。
   - 修复默认「免费智能多源」受 `vbskycn` M3U 头自带 `http://epg.51zmt.top:8000/e.xml` 阻塞的问题：自动模式优先高速 HTTPS `.xml.gz` 并统一回落；优化 `normalizeChannelKey` 中日韩频道名 + `4K/HD` 边界归一化（如 `东方卫视4K`）。
   - 频道网格卡片展示当前节目与 2px 进度条（`getChannelEpgBatch`），播放器左侧频道抽屉升级为 2 行实时 EPG（`正在播：... (pct%)`）；回看（Catch-up）新增独立进度条、暂停/继续、时长显示及 TV 遥控器左右键 ±15 秒快进/退回。
2. **TVBox 流式全站并发搜索**（`TvBoxEngine`、`TvBoxBridge`、`tvbox-bridge.mjs`、`TvBoxPage.jsx`）：
   - `searchAllStream` 基于 `ExecutorCompletionService` 实现边搜边回传与协作取消，实时递增更新卡片与「同名合并」，支持「停止搜索」按钮与返回键随时中止。
3. **红果手机息屏听剧、公开热门短评与 Media3 优先偏好**（`BackgroundAudioService`、`SeriesReviewsClient`、`PlayerOptions`、`SoftDecoder`、`Media3VodLayer`、`PlayerActivity`、`NativeBridge`、`App.jsx`）：
   - 手机播放器新增「听剧」按钮，启动 `foregroundServiceType="mediaPlayback"` 前台服务 + `MediaSession` 锁屏/通知栏/蓝牙媒体控制与有界 `PARTIAL_WAKE_LOCK`，支持锁屏或切后台连续播放及定时关闭联动。
   - 详情页与红果播放器内新增只读官网「评分与热门短评」（`/detail?series_id=` → `/player/<series_id>` 自动兜底，不触碰数字分集播放页）。
   - 详情页「播放设置」新增「播放解码引擎」选项（`auto` / `media3` / `hw`），`Media3VodLayer` 支持 0.5×–3.0× 全范围倍速并自动继承已保存倍速。
4. **WebDAV 全量备份升级（`schemaVersion: 2`）与启动更新检测**（`SourceHistoryStore`、`WebDavSyncClient`、`TvBoxStore`、`TvBoxBridge`、`TvBoxPage.jsx`）：
   - 备份新增 21 源观看历史合并导入/导出（绝不外泄网盘 Cookie/Token 或 WebDAV 密码），新增 `HEAD` 远端探测与「启动自动检查」更新提示横幅。
5. **Fake-IP 环境下红果官方国内 DoH 优先**（`NetworkGuard`）：
   - 仅针对红果官方国内域名（`hongguoduanju.com`、`log.snssdk.com`、`*.fqnovel.com` 等）在 Fake-IP 回落 DoH 时优先 `223.5.5.5` → `1.12.12.12` 再回落 `1.1.1.1` → `1.0.0.1`，避免解析到不可达海外节点；21 个外部影视来源维持原 `1.1.1.1 → 1.0.0.1 → 1.12.12.12 → 223.5.5.5` 顺序不变。

### 二、原生 TV 版 `tvNative 0.1.47`
1. **依赖与资源彻底瘦身（单包缩减 >1.05 MB）**：
   - 将多源运行时（`SourceModuleRuntime`、`SourceRuntimeSupport`、`SourceRuntimeState`、`SourceService`）迁入 `src/tvbox/java/` 并在 `src/tvNative/java/` 保留极简空壳；`org.mozilla:rhino` 与 `org.jsoup:jsoup` 移入 `tvboxDeps`；构建期清理 `assets/(web|source-modules|receiver|third-party)`（`unused_assets=0`，runtime classpath 零 Rhino / Jsoup / Media3 / QuickJS / ZXing / Gson）。
   - `arm64-v8a`：`48,209,128` → `47,155,521` 字节（减少 `1,053,607` 字节）；`armeabi-v7a`：`44,448,587` → `43,394,972` 字节（减少 `1,053,615` 字节）。
2. **红果能力对齐**（`TvUi`、`TvNativeActivity`、`TvDetailActivity`）：
   - 发现页升级为「热播榜（综合热播 / 真人榜 / 漫剧榜 / AI榜）· 真人剧 · 漫剧 · AI剧 · 近7天新剧」，卡片增加金/银/铜名次角标（`#1`–`#3`）与热度显示，分类页支持「最热 / 最新」与动态题材筛选。
   - 详情页新增 30 集遥控器分段选集芯片（`1–30 集` / `31–60 集` / …）及「更多 → 热门短评」弹窗。

## 产物与 GitHub Releases 公开 API 回读核对（全部 8/8 一致）

| 通道 / 标签 | 文件名 | 字节数 | 本地与 GitHub API 服务端 SHA-256 |
| --- | --- | ---: | --- |
| `phone` (`v0.13.21`) | `Hongguo-0.13.21-phone-release-compatible-arm64-v8a.apk` | `6,761,300` | `7187affedb830ea833ac18046460937416c954d501b7ce4c91a0a04953f1ccff` |
| `phone` (`v0.13.21`) | `Hongguo-0.13.21-phone-release-compatible-armeabi-v7a.apk` | `6,900,321` | `26a3d71223558ea64b1ec322be661975892ebf9b452198ed2329d0210cd743d8` |
| `phone` (`v0.13.21`) | `Hongguo-0.13.21-phone-release-compatible.apk` | `8,673,372` | `f55b1365526e709ff405edfbe18f4042667baa4e5a4ef0f015c433ae9e9ca3f2` |
| `tv` (`v0.13.21`) | `Hongguo-0.13.21-tv-release-compatible-arm64-v8a.apk` | `6,750,344` | `2b9707f943c0e46e29fc43f78aa445bfaa3d52cef58411cb823557c17cdc8888` |
| `tv` (`v0.13.21`) | `Hongguo-0.13.21-tv-release-compatible-armeabi-v7a.apk` | `6,889,365` | `c097d61042dbf5b85d09dd29226308b6ceb04fedad832d7c56616c3787ae38aa` |
| `tv` (`v0.13.21`) | `Hongguo-0.13.21-tv-release-compatible.apk` | `8,662,416` | `d78be4df79e2131e1a24b7706f2f160fb1365e44b9fbc03cc4bcaf722a4757d1` |
| `tvNative` (`v0.1.47`) | `HongguoNative-0.1.47-tvNative-release-compatible-arm64-v8a.apk` | `47,155,521` | `fe9b4018e83f1a3fcad38445dd09b951b455501ac7694f95e587e04553458ffb` |
| `tvNative` (`v0.1.47`) | `HongguoNative-0.1.47-tvNative-release-compatible-armeabi-v7a.apk` | `43,394,972` | `fbb7217535a5f9167080e0a93d8a528460dfd787dadeff756d45c23ce2ac6d32` |

## 离线测试与静音双模拟器实测验收

- **离线单测与校验**：
  - `npm run build:android:ui && npm run check:android`（62/62 PASS）
  - `run-iptv-tests.sh`（447 checks PASS，含免费 EPG 预设、水印清理、`东方卫视4K` 归一化与 HTTPS gzip 优先级）
  - `run-tvbox-core-tests.sh`（134 checks PASS，含 WebDAV `HEAD` 探测、`autoSync` 与 `schemaVersion: 2` 隔离）
  - `run-player-options-tests.sh`（139 checks + SDK 35 无 Rhino/Jsoup/Media3 纯主源编译 PASS）
  - `run-site-catalog-tests.sh`（53 + 17 checks PASS，含 `SeriesReviewsClient`）、`run-new-release-tests.sh`（35）、`run-player-hud-tests.sh`（84+65）、`run-network-guard-race-tests.sh`（56）全绿
  - `check-android-release.mjs`（6/6 `ANDROID_RELEASE_OK`）与 `lintVitalPhoneRelease` / `lintVitalTvRelease` / `lintVitalTvNativeRelease` 全部通过。
- **静音双模拟器真机级实测**（严格遵守 2026-10-29 规则：红果真实热播剧、全程 `-no-audio` + `volume_music_speaker=0` 静音，验收完毕干净关闭双模拟器，全程零 FATAL/ANR）：
  - **`phone36`（API 36，`phone 0.13.21`）**：
    - 综合热播榜真剧《万妖图录传第十五季》详情页展开「播放解码引擎」与「评分与热门短评」（实测加载 9.6 分 / 2660 条剧评）；
    - 真实静音播放第 1 集出画面，实测播放器内「热评」弹窗与「听剧」模式（`BackgroundAudioService` `isForeground=true`、`types=mediaPlayback`、`actions=4`，按 Home 退后台仍稳定保活）；
    - IPTV 默认「免费智能多源（推荐）」开箱自动点亮《精选直播 (vbskycn)》全量卡片「正在播 + 进度条」（含 `东方卫视4K`），订阅管理 6 个免费 EPG 预设与全宽输入框正常，1920×1080 实播《浙江卫视》并验证左侧 2 行 EPG 频道抽屉；
    - TVBox 导入「精选直连仓」实测「全站搜」流式出结果（1/16 → 8/16 实时合并 `4 站源`/`3 站源`）与「停止搜索」。
  - **`tv34_dpad`（API 34，`tvNative 0.1.47` + `tv 0.13.21`）**：
    - `tvNative 0.1.47` 实测综合热播榜 `#1–#5` 金/银/铜名次角标与热度、切换「真人榜」与「真人剧（最热/最新/全部题材）」、打开 78 集《初见玫瑰》验证 30 集分组芯片（`1–30 集` → `31–60 集`）、「更多 → 热门短评」（9.4 分 / 1090 条）与真实第 5 集静音出画面播放；
    - `tv 0.13.21` 实测综合热播榜与「直播」3 列大屏网格开箱自动展示默认免费 EPG（`CCTV3`/`CCTV13`/`CCTV17`/`CGTN` 等实时节目与进度条）。

## 已知边界

- 公开热门短评为官网公开只读数据，仅涵盖官网公开的剧评与前几集单集评论，不支持发表或点赞。
- IPTV 回看进度条仅在对标明 `catchup` / `catchup-source` 且支持回看的直播源进入回看态时展示，普通实时直播流保持直播态。

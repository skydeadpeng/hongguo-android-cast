# 安卓手机版影视来源逐个恢复 — 设计

日期：2026-11-27
状态：已获用户口头批准（恢复路径=选段回接；取源=Rhino；播放=现有 PlayerActivity；Media3 不回归）

## 背景

- 2026-11-21 应用户要求删除红果之外全部 14 个影视源，完整备份在 `~/Desktop/红果源备份-2026-11-21/`（模块、改前快照、未提交 patch；HEAD=0c5d4b9）。
- 2026-11-22 安卓整套多源子系统（SourceService/SourceModuleRuntime/SourcePlaybackSessions/SourcePlaybackActivity/TvSourceActivity、Rhino/jsoup/Media3 依赖、vendor/source-modules、影视来源 WebView 页面）整体拆除。
- 2026-11-27 用户要求把黄果与影视来源逐个加回安卓端，每加一个来源需向用户确认后再进行下一个。

## 目标与范围

- 目标端：**安卓手机 WebView 包**（现 0.12.92 线）。TV WebView 与 tvNative 的平移不在本轮，另行立项。
- 逐源加入、逐源模拟器验收、逐源向用户确认。
- **不恢复**：Media3、SourcePlaybackActivity（旧 Media3 播放器）、TvSourceActivity、外部源下载/收藏（沿旧边界，外部源仅在线播放）。

## 架构

| 部分 | 来源 | 说明 |
|---|---|---|
| 取源运行时 | 备份 pre-change：`SourceService.java`(751行)、`SourceModuleRuntime.java`(836行)、`SourcePlaybackSessions.java`(291行) | Rhino 执行模块 JS，宿主 API（fetchText/fetch/fetchPlaylist/prepareWebMedia/mediaAuthorization 等）原样保留 |
| 模块资产 | 备份 `vendor-source-modules/`（含黄果 fit 域状态与 beabox/hanime1 未提交修复） | 逐个放回仓库；恢复 `scripts/build-android-source-modules.cjs` 打包 |
| 播放交接 | 新写：本地播放会话代理（仿 `BrowserCastServer` 本地 HTTP 服务模式，基于现有 OkHttp） | 将 `SourcePlaybackSessions` 会话（HLS 重写、密钥授权、UA/referer 注入）以 `http://127.0.0.1:<port>/...` 暴露给现有 `play` 桥；无需授权的源直接传原始 URL |
| 播放器 | 现有 `PlayerActivity`（VideoView/MediaPlayer，含弹幕/投屏/队列） | 红果 HLS（AES-128）现即由其播放；外部源同等对待。Media3 不回归 |
| 影视来源 UI | git 0c5d4b9 的 React 页面（`src/android/SourcesDesktop.jsx`、`src/components/BuiltinSources.jsx`、`useMediaSources.js` 等）+ NativeBridge source 方法 | 接回现 `src/android/main.jsx` 入口；`getInfo.sourceService` 恢复为 true |
| 依赖 | 加回 Rhino；不加 Media3、jsoup（14 个模块均为正则爬虫，无 DOM 解析需求） | 包体预计 +1~2MB，回到 ~3MB 量级（远小于 0.12.82 时代 5.9M） |

## 数据流

1. WebView 影视来源页 → NativeBridge source 方法（browse/search/resolve）→ SourceService（Rhino 跑模块 main.js）→ 列表/详情/分集。
2. 用户选集 → 模块产出媒体对象（url+referer+userAgent，含密钥授权的走 `mediaAuthorization`，具体入口函数名以 SourceService 旧代码为准）→ `SourcePlaybackSessions.open(...)` 建会话。
3. 本地会话代理把会话暴露为 `127.0.0.1` 播放地址 → WebView 调现有 `play` 桥 → `PlayLauncher` → `PlayerActivity` 播放。直连无需授权的源不经代理。

## 逐源确认流程

1. **骨架轮**：子系统 + UI + 代理接好，不放任何被删来源 → 构建 → phone36 模拟器装包，验证红果自身播放/下载零回归。
2. **逐源轮**：每轮只加一个来源 → 构建/装机 → 模拟器用该源真实剧集在线播放验收（全程静音，不用彩条；沿用 2026-10-29 测试素材规则精神）→ 向用户报告结果 → 用户确认后才进入下一个。
3. 顺序：黄果视频 → 黄果AI → 其余 12 个（鬼片、爱看机器人、禁果短剧、青空、韩小圈、剧果、帝果、野果、黑桃、笔盒、Hanime1、MissAV）。坏源如实报告现状，由用户决定跳过或修。

## 边界与兼容

- 外部源仅在线播放：无下载、无收藏、无整剧队列下载；沿用 11-08 黄果接入时的旧边界。
- 成人源沿用 manifest `adult` 标记与旧 UI 行为。
- 自定义源（苹果 CMS）机制与红果链路（SDK 取源、分集令牌）零改动。
- 不改 `ndk.abiFilters`；不影响 32 位 tvNative 包。
- 测试素材规则：不使用彩条；播放、验收全程静音；使用独立测试目录，不动正式账号数据；不记录登录凭据或带签名媒体地址。

## 已知风险

- 11-21 时部分源已带病：韩小圈 504（源站侧）、青空需登录、笔盒播放静默失败未定位、黑桃探针通未 App 内测、野果探针通但 App 内超时。逐源验收时如实呈现，不默认修复。
- 本地会话代理是唯一新代码：对「带密钥授权的 HLS」（黄果 `X-Preview-Token`/mediaAuth）需单独验证；`SourcePlaybackSessions` 旧会话类原样复用，仅消费端从 Media3 改为本地代理 + PlayerActivity。
- 各站点距备份已过 6 天，可能有漂移；验收以当时实测为准。
- Rhino 体积以构建实测为准；若超预期（>2MB）回到用户处重新确认取舍。

## 发行

- 本轮为开发+逐源验收，不自动发版；全部来源确认完毕后另行发行（版本号、feed、文档按 `hongguo-android-release-chain` 惯例）。

# 红果短剧项目规则

## 影视来源收敛（2026-11-21）

- 应用户要求删除红果之外的全部影视源（含黄果视频/黄果AI、西饭、河马及 14 个 GuoApp 模块源），只保留红果，以缩小 app 体积。
- 删除前完整备份在仓库外 `~/Desktop/红果源备份-2026-11-21/`（含模块、改前快照与未提交 patch；HEAD=0c5d4b9）。
- 2026-11-08 的「黄果漫剧接入」与解除「来源边界」禁令的决定已被本轮删除取代；历史发行文档按惯例不改。
- 红果仍是默认且唯一内置来源；用户自定义源功能保留（仅冻结代桌面入口接线）。旧观看记录里的已删源条目按「原来源已移除」降级展示，不再发起取址。

## 多源子系统拆除（2026-11-22）

- 来源只剩红果后，Android 整套多源子系统（SourceService/SourceModuleRuntime/SourcePlaybackSessions/SourcePlaybackActivity/TvSourceActivity/SourceRuntimeSupport、Rhino/jsoup/Media3 依赖、vendor/source-modules、影视来源 WebView 页面与 tvNative「影视来源」菜单）整体拆除；红果自身播放/下载不依赖 Media3，不受影响。
- NativeBridge getInfo 的 sourceService 恒为 false；手机包预期回到 0.12.80 时代量级（Media3/Rhino 三件套是 0.12.82 涨到 5.9M 的主因）。

## SDK 播放取源路线（2026-11-24）

- 2026-11-23 晚起本机签名的全部请求形态被平台清空响应。arm64 端新增 SDK 取源路线（`SdkPlaybackClient`，经官方 SDK 镜像的摘要换取会话令牌后取源）并作为首选，不可用时回落原签名请求梯子，梯子本身不改。手机 / TV WebView 0.12.91、原生 TV 0.1.41 已发。
- SDK 镜像不随包分发：运行时从官方安装包的字节分段取得并双重 SHA-256 固定，首次约 5.4 MB、缓存、可续传。32 位与 x86 不含该路线，取源行为不变。
- 适配库只编 arm64，由 `CMakeLists.txt` 按 ABI 决定；不得改用 `ndk.abiFilters`，那会连 32 位 tvNative 包的 libVLC 一起剥掉。
- 原生测试素材按 2026-10-29 的规则执行：在红果短剧内随机选取、真实下载、全程静音，不使用彩条。
- 发行、验证与限制见 `docs/android-release-2026-11-24.md`。

## 官网分集令牌与 App 详情分集（2026-11-27）

- 2026-11-27 起官网 `/player/<series_id>` 只返回前 3 集，分集编号改为 `v1_...` 令牌，数字分集编号的播放页 404；靠官网页取分集的三端都进不了剧集。上游同日发布 8.5（issue #217），本轮按其方案移植：完整数字分集来自签名 App 详情接口 `novel/player/video_detail/v1/`（7.4.5.32 档案，Medusa 字段 21 = 312），与播放梯子共用登记身份。手机 / TV WebView 0.12.92、原生 TV 0.1.42 已发。
- 上游链路第一跳的 `openhongguo`（Go/WASM npm 包）不搬：安卓线零运行依赖，且签名详情已实测够用。
- 官网页仍先读：只列前几集的页面是「预览」，触发补全并把官网令牌按集序绑定到前几集；官网游客取源走 `/player/<series_id>/<token>`。不得再依赖数字分集编号的播放页地址。
- 桌面分集链路：App 详情 → 官网（仅完整页）→ 旧 preload 接口。
- 原生测试素材按 2026-10-29 的规则执行。本轮播放出画面与 tvNative 界面验收因验证主机的网络环境未完成，见发行记录。
- 发行、验证与限制见 `docs/android-release-2026-11-27.md`。

## 安卓影视来源恢复与 0.12.93 发行（2026-11-29）

- 用户要求把备份里的影视来源接回安卓手机包，并授权自行判断推进；播放统一走现有 `PlayerActivity`（本地回环代理 `SourceMediaProxy`），不回归 Media3。
- 已接入 21 个模块：备份 14 个（黄果视频、黄果AI、鬼片、爱看机器人、禁果短剧、青空、韩小圈、剧果、帝果、野果、黑桃、笔盒、Hanime1、MissAV）+ 新增 7 个苹果CMS 采集源（量子、暴风、非凡、极速、红牛、魔都、360，模板 `scripts/templates/maccms-module.js`，由 `scripts/gen-maccms-modules.cjs` 按 `scripts/maccms-providers.json` 生成）。
- 黄果AI 上游 11-27 停用 `/api/edge/request`，已改为 public/dynamic/playback 分通道加密协议。
- 外部源播放：不做下一集预取（单会话会被顶掉）、不走红果分辨率档位校验；苹果CMS 与鬼片 `mediaReferer: none`；播放清单分片与跳转 `http://` 升级为 `https://`；外部媒体允许合法非 443 HTTPS 端口（如红牛 `:65`）；无 Range 请求收到上游 `206` 时规范化为 `200`；`SourceMediaProxy.serve` 在 `finally` 关闭连接以兼容无 `Content-Length` 的 chunked 响应（修复帝果），并把 HLS 伪装 `image/*` MIME 规范化为 `application/octet-stream`。
- 网络：DoH 顺序 1.1.1.1 → 1.0.0.1 → 1.12.12.12 → 223.5.5.5（223.6.6.6 会返回劫持 IP）；Fake-IP 时媒体域回落 DoH；TLS 握手被重置时同地址最多尝试 3 次（模块与代理均重试）。
- 封面图：`SourceService.Lane.image` 移除过严 `imageHosts` 白名单，改以 `SourcePlaybackSessions.mediaAddress` 校验并升级 `https://`；`MainActivity` 接入 `SourceImageLoader` 处理豆瓣图床 Referer（爱看机器人/360）、`/upload_01/upload/` AES-128-CBC 解密（黄果AI/野果）与 `/resources/.../*.txt` 前 4096 字节 XOR `0x12` 解码（笔盒），模拟器实测 21/21 源出图。手机播放器顶部栏新增「横屏 / 竖屏」切换按钮；「影视来源」入口改为在「关于」（设置）页通过「显示影视来源」开关控制（默认关闭，开启后在发现页显示入口并支持设置页直达）。
- 模拟器 21 源全量实测：15 源确认出画面播放（含修复后的鬼片、野果新域 `*.ozfhbaep.cc` 与帝果 chunked EOF 修复），4 源受路由器分流海外 IP 被 CDN 403/404 屏蔽，2 源受登录/Cloudflare 验证限制；详见 `docs/android-sources-restore-2026-11-28.md`。
- 手机 / TV WebView **0.12.93 / code 116** 已于 2026-11-29 正式发布（冻结提交 `2a16ad9`，通用包 2.6 MB，匿名下载回读 SHA256 核对一致，更新清单已切至 0.12.93；`tvNative` 维持 `0.1.42`）；发行记录见 `docs/android-release-2026-11-29.md`。

## 投屏后台切集与 0.12.94 发行（2026-11-29）

- 手机投屏（DLNA 与浏览器接收）接入系统 `MediaSession` + `MediaStyle` 通知（`CastMediaControls.java`）：锁屏和通知栏可上一集、播放/暂停、下一集、停止投屏，蓝牙耳机和车机媒体键同样生效。
- 后台保活：Android 10+ Wi-Fi 锁用 `WIFI_MODE_FULL_LOW_LATENCY`；停播后迟到的通知动作不得复活前台服务。
- DLNA 断线：仍是连续 3 次失败标记断开且不误跳集；之后按 10s → 15s → 22.5s → 30s 退避只读探测，电视仍在播本次片源才恢复并重新启用自动下一集，电视换了别的媒体或已停止则不切集。
- 21 个外部影视来源暂不做投屏（用户 2026-11-29 决定不做）；可行方案留档：电视走「整集下载 → 解密 → TS 转 MP4 → 现有投屏流程」，浏览器接收端走局域网转发 m3u8。
- 手机 / TV WebView **0.12.94 / code 117** 已于 2026-11-29 正式发布（冻结提交 `34f8ef9`，匿名下载回读 SHA256 一致，更新清单已切至 0.12.94；`tvNative` 维持 `0.1.42`）；发行记录见 `docs/android-release-2026-11-29-0.12.94.md`。

## 手机切其他 App 投屏自动下一集修复与 0.12.95 发行（2026-11-29）

- 根因：一是 `HongguoApplication` 未挂载 `PlaybackSources.attachNative(RegisteredPlaybackLookup::resolve)`，导致投屏服务回落到已暂停的 `MainActivity` WebView 取源（切 App 后超时/挂起）；二是 `DlnaSession` 原片尾窗口仅 1.2–2.5s，后台定时合并延迟 3–15s 时遇电视播完即清零进度与地址（如 TCL/雷鸟 Platinum DMR）会漏判；三是前台服务仅声明 `connectedDevice` 且后台换集重复调 `startForeground`。
- 修复：`HongguoApplication` 进程级挂载纯 Java 取源；`DlnaSession` 增 15s 内壁钟推进片尾判定（两次终态确认，保持全部防误跳守卫）并改用 `SystemClock.elapsedRealtime()`；两套投屏服务升级为 `connectedDevice|mediaPlayback`，首次提升后改用 `NotificationManager.notify` 更新通知；新增 `CastBackgroundGuard` 提供一键关闭电池优化入口并在「投屏诊断」输出电池/通知状态。
- 手机 / TV WebView **0.12.95 / code 118** 已于 2026-11-29 正式发布（冻结提交 `8534a46`，匿名下载回读 SHA256 一致，更新清单已切至 0.12.95；`tvNative` 维持 `0.1.42`）；发行记录见 `docs/android-release-2026-11-29-0.12.95.md`。

## 手机播放器控制栏紧凑美化、点击即隐与 0.12.96 发行（2026-11-29）

- 手机播放器新增点击视频画面（含横屏/宽屏周围黑边区域）立即隐藏控制栏（`PlayerHud.hideNow()`），隐藏时轻点立刻唤出且防误触按钮；点击控制栏、上下滑切集与暂停/缓冲/投屏期间保持显示。
- 手机端控制栏样式与布局紧凑化（`MobileLayoutPolicy`、`PlayerActivity`）：上下改为柔和渐变蒙层、进度条与时间合并单行、按钮改为紧凑圆角深色玻璃胶囊（主控「暂停/播放」主题红高亮）、常规竖/横屏合并为主操作 1 排 + 次级芯片 1 排，底部占屏由约 35% 降至约 13%；大字体/窄屏仍折行滚动，TV 端保持不变。
- 手机 / TV WebView **0.12.96 / code 119** 已于 2026-11-29 正式发布（冻结提交 `7da6b19`，匿名下载回读 SHA256 一致，更新清单已切至 0.12.96；`tvNative` 维持 `0.1.42`）；发行记录见 `docs/android-release-2026-11-29-0.12.96.md`。

## 发现页热播榜、题材筛选、最热/最新排序与 0.12.97 发行（2026-11-29）

- 原生目录接口（`NewReleaseCatalog`、`NativeBridge.homeFeed`）新增官方四大热播榜（`GET /reading/bookapi/bookmall/cell/change/v`：综合/真人/漫剧/AI热播榜，带名次、实时热度与榜单/演员榜校验）；修复分类推荐此前误写死 `online_time + days_7` 的问题，默认改用 `sort = hot_score` 并正确映射 `req_scene`，同时从 `selector_rows` 动态提取题材筛选标签并保留独立「近7天新剧」模式。
- 发现页（`src/android/App.jsx`、`src/android/style.css`）升级为「热播榜 · 真人剧 · 漫剧 · AI剧 · 近7天新剧」，默认进入综合热播榜（金/银/铜名次角标 + 热度），分类页支持横滑题材筛选、`最热 / 最新` 切换与 2 分钟内存缓存，TV 遥控器网格导航已纳入 `.filter-chips` 与 `.sort-toggle`。
- 手机 / TV WebView **0.12.97 / code 120** 已于 2026-11-29 正式发布（冻结提交 `846329d`，匿名下载回读 SHA256 一致，更新清单已切至 0.12.97；`tvNative` 维持 `0.1.42`）；发行记录见 `docs/android-release-2026-11-29-0.12.97.md`。
- **分架构发行与更新清单硬规则（2026-11-29）**：自 `0.12.91` 起 `libhongguo_sdk.so` 仅编 `arm64-v8a`，`universal` 包仅含 `lib/arm64-v8a/`，在 32 位 `armeabi-v7a` 电视/手机上会报 `INSTALL_FAILED_NO_MATCHING_ABIS (-113)`。`scripts/build-android.sh` 与 `scripts/generate-android-update.mjs` 已改为每次手机/TV 发行都输出并校验 `-arm64-v8a.apk` 与 `-armeabi-v7a.apk`，并在 `update-tv.json` / `update-phone.json` 写入 `abis`；后续每次发版都必须上传分架构包并带 `abis` 字段。

## 32 位电视/手机 64 位内核子进程 SDK 取源与 0.12.98 发行（2026-11-29）

- 常见 32 位 Android 电视/盒子（64 位 ARMv8 内核 `armv8l` + 32 位系统）无法在 32 位进程内直接映射 AArch64 `libmetasec_ml.so`，且旧签名接口全部返回空体。新增静态 AArch64 摘要子进程 `sdk_exec.c`（`buildSdkExec` 编为 `lib/armeabi-v7a/libhongguo_sdkx.so`，`phone`/`tv` 开启 `useLegacyPackaging = true` 以解压到 `nativeLibraryDir`），由 `SdkDigestBridge.Host` 经 `stdin/stdout` 驱动；64 位设备仍用进程内 `libhongguo_sdk.so`（若误装 32 位包自动回落子进程）。
- 手机 / TV WebView **0.12.98 / code 121** 已于 2026-11-29 正式发布（冻结提交 `666b085`，6 个分架构与双架构通用包匿名下载回读 SHA256 一致，更新清单已切至 `0.12.98`；`tvNative` 维持 `0.1.42`）；发行记录见 `docs/android-release-2026-11-29-0.12.98.md`。

## TV WebView 开放 21 个影视来源与 0.12.99 发行（2026-11-29）

- 应用户要求放开 TV WebView 端的「影视来源」入口：移除 `App.jsx` 的 `!info.isTv` 限制，手机与 TV 均在「关于 → 影视来源 → 显示影视来源」按需开关（默认关闭）；TV 开启后在左侧导航新增「影视来源」，未选源前以 4 列大屏网格平铺 21 源，选源后折叠为顶部横滑栏，适配方向键、返回键逐层关闭分集详情与来源管理以及开关焦点保持；`0.12.98` 实机验证 32 位 TCL 电视 SDK 子进程已正常播放。
- 手机 / TV WebView **0.12.99 / code 122** 已于 2026-11-29 正式发布（冻结提交 `8050cd1`，6 个分架构与双架构通用包匿名下载回读 SHA256 一致，更新清单已切至 `0.12.99`；`tvNative` 维持 `0.1.42`）；发行记录见 `docs/android-release-2026-11-29-0.12.99.md`。

## 32 位 SDK 自愈、播放器手势与画面比例、21 源聚合搜索与续播与 0.13.0 发行（2026-11-30）

- 32 位子进程自愈与更新提速：`SdkDigestBridge.Host` 在非超时管道断开（如电视低内存回收空闲子进程）时，重新校验磁盘缓存的 `libmetasec_ml.so` SHA-256 并重启最多 2 次（不常驻 4.5 MB Java 堆副本），冷启动准备预算放宽至 14s；`AppUpdater` / `UpdatePolicy` 持久化最近最快线路 `preferred_route` 并缩短代理连接超时至 4.5s、清单单代理预算 6s。
- 手机手势操控与画面比例切换：新增可单测手势引擎 `PlayerGestures`（长按临时 2.0× 倍速松手复原且不落盘、双击暂停/继续、横滑拖进度、左滑亮度、右滑音量、中区上下滑切集，保留点击即隐控制栏）；手机顶部栏与 TV 选项栏新增「适应 ↔ 铺满」等比居中裁切放大（上限 2.2×），随切集、分辨率与旋转自动保持。
- 21 源聚合搜索、记忆上次来源与外部源独立续播：`SourcesDesktop` 新增顶部 4 路并发全源搜索（单源 15s 超时、流式出结果、按源筛选、返回保留结果）与记住上次来源快捷按钮；新增独立 `SourceHistoryStore`（`android-source-history-v1`，最多 40 条，与红果 `LibraryStore`/云同步完全隔离），提供「继续观看（外部来源）」横滑卡片与详情页续播主按钮，并修复外部源启动播放未传 `coverUrl`。
- 手机 / TV WebView **0.13.0 / code 123** 已于 2026-11-30 正式发布（冻结提交 `85973c0`，6 个分架构与双架构通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对一致，更新清单已切至 `0.13.0`；`tvNative` 维持 `0.1.42`）；发行记录见 `docs/android-release-2026-11-30-0.13.0.md`。

## 21 源手机投屏（代理直投 / 转 MP4 兼容）与 0.13.1 手机版发行（2026-11-30）

- 应用户要求推翻 2026-11-29 暂不做外部源投屏的限制，在手机端为全部 21 个内置影视来源接入 DLNA 与浏览器接收投屏（取代原 `暂不做` 决定，历史发行文档按惯例不改）：默认「代理直投」（`SourceCastProxy` 局域网 HLS 代理，重写分片、剥离 `#EXT-X-KEY` 并透明 AES-128 解密与注入源站鉴权头），并提供「转 MP4 兼容模式」（`SourceCastRemuxer` 用 Android `MediaExtractor + MediaMuxer` 无损转封装 ISO MP4 供老旧电视使用）；浏览器接收页内置离线 `hls.light.min.js`（CSP 收敛至 `media-src 'self' blob:`）；`SourceService` 升级为进程级共享实例并在详情命中当前集时复用缓存，外部源保持单集会话与独立续播存储，与红果 `LibraryStore`/云同步完全隔离；`AppUpdater` 仅对正式官方包名开放更新。
- 测试验收：完成离线单测与检查（`SourceCastProxyTest` 31/31、`ExternalQueueConnectTest` 5/5、`check-android-browser-receiver.mjs` 8 组/42 项、`check-android-source-proxy.mjs`、`npm run check:android` 57/57），并在静音模拟器实测魔都资源、黄果视频（Chrome 浏览器接收 + `ffprobe` + `MockDmr` + 真实 Kodi 21.3 双模式全屏硬件解码 + 真实 YAACC 6.0.0 SSDP/DIDL 接收 + `SourceHistoryStore` 隔离核对）；测试期临时 `phoneLab` (`casttest`) 风味已于合并前清理。
- 手机版 **0.13.1 / code 124** 已于 2026-11-30 正式发布（冻结提交 `ad1a228`，标签 `v0.13.1`，3 个分架构与双架构通用手机包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对一致，`android/update-phone.json` 已切至 `0.13.1` 带 `abis` 字段；TV WebView 无改动维持 `0.13.0` 且 `android/update-tv.json` 不变，`tvNative` 维持 `0.1.42`）；发行记录见 `docs/android-release-2026-11-30-0.13.1.md`。

## IPTV 电视直播、默认源与智能测速精选与 0.13.2 发行（2026-11-30）

- 手机与 TV WebView 完整接入 IPTV 电视直播（手机底部导航增为 6 项直达「直播」，TV 左侧导航新增「直播」大屏网格与遥控器方向键导航）：支持 M3U/M3U8 与 TVBox TXT（URL / 粘贴 / SAF 本地文件）、多线路自动聚合、收藏/常看/续看、彩色字母徽章台标兜底、独立全屏播放器 `IptvPlayerActivity`（自动切线、4 档画面比例、左侧频道抽屉、TV 静默换台 OSD）及手机端 DLNA / 浏览器实时直播投屏（含滑动窗口 live HLS / AES-128 解密与持续 `udpxy` MPEG-TS 直播流）。
- 默认直播源与网络规则（继承并升级自 `~/Desktop/iptv`）：空库首启自动经镜像拉取 `精选直播（vbskycn）`（删除后记 `bootstrapped` 不反复强塞，可随时一键恢复）；内置「智能测速精选」引擎 `IptvAutoEngine`（4 个公开源 `vbskycn`/`Guovin`/`Meroser`/`Fanmingming` + 6 省运营商 HTTP 单播注册表、IP 归属识别与手动锁定省份/运营商、16 并发 5s 测 TTFB 并校验 `.m3u8` `#EXTM3U`、2 并发 8s 复测上限 80 条、同名按延迟保留最快 5 条线路、24h 本地测速缓存）；所有 `raw.githubusercontent.com` 订阅自动走 `UpdatePolicy.PROXY_HOSTS` + `jsDelivr` → 直连镜像梯子；`IptvStore.safeIptvDns()` 识别路由 Fake-IP（`198.18.0.0/15`）回落可信 DoH，同时放行局域网 `udpxy` 并继续拦截回环 SSRF，维持全局 `usesCleartextTraffic="false"`；IPTV 数据存于 `filesDir/iptv/`，与红果 `LibraryStore`/云同步完全隔离。
- 手机 / TV WebView **0.13.2 / code 125** 已于 2026-11-30 正式发布（冻结提交 `3223189`，标签 `v0.13.2`，6 个分架构与双架构通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对一致，`android/update-phone.json` 与 `android/update-tv.json` 已切至 `0.13.2` 带 `abis` 字段；`tvNative` 维持 `0.1.42`）；发行记录见 `docs/android-release-2026-11-30-0.13.2.md`。

## IPTV 投屏原画分辨率修复、21 源清晰度/线路切换与 0.13.3 发行（2026-11-30）

- IPTV 电视直播投屏原画修复：`IptvPlayerActivity` 投屏前先停本地播避免单连接高清源被拒后降级标清；`IptvCastProxy`/`IptvMediaProxy` 统一默认 UA 为 `IptvStore.SUB_UA` 修复芒果 4K 等高清台 403/418；重写 `IptvCastProxy.pickBestVariantInfo()` 按分辨率优先、跳过纯音频轨、支持 4 级主清单嵌套解包与动态令牌刷新；新增纯 Java 零拷贝 `MpegTsVideoProbe`（H.264/HEVC/MPEG-2）实时回传原画分辨率，支持投屏中直接切线路，浏览器接收页同步显示解码宽高；`IptvAutoEngine` 测速改为健康低延迟内按画质（4K > 1080P > 标准 > 标清）优先排序并缓存分辨率。
- 21 个外部影视来源播放器内清晰度 / 线路切换与投屏画质继承：新增纯 Java `HlsVariantSelector` 并修复 `SourceModuleRuntime.playlist()` 与 `SourceCastProxy.pickBestMasterVariant()` 选流为分辨率优先；`SourceMediaProxy` 与 `SourcePlaybackSessions` 实时解析并支持 `/v<N>/` 原位锁定多档 HLS 清晰度；7 个苹果CMS 模块（`scripts/templates/maccms-module.js`）透出全部可播 `$$$` 线路并更新 `vendor/source-modules/index.json` SHA-256；`PlayerActivity`（手机 + TV）支持多档 HLS 清晰度与模块多档/多线路无损切档保进度并跨集沿用偏好，单档源诚实展示真实解码分辨率（如 `1080P · 单档`）；`SourceCastSource` 投屏自动继承选定的线路与目标清晰度。
- 手机 / TV WebView **0.13.3 / code 126** 已于 2026-11-30 正式发布（冻结提交 `4bb50ca`，标签 `v0.13.3`，6 个分架构与双架构通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对一致，`android/update-phone.json` 与 `android/update-tv.json` 已切至 `0.13.3` 带 `abis` 字段；`tvNative` 维持 `0.1.42`）；发行记录见 `docs/android-release-2026-11-30-0.13.3.md`。

## TVBox 订阅与 Media3 播放子系统接入与 0.13.4 发行（2026-12-01）

- 手机与 TV WebView 完整接入 TVBox 订阅与播放子系统（位于 `android/app/src/tvbox/java/`，通过 `tvNative` 空壳 `TvBoxHook` 保证 `tvNative` 零依赖与包体不变；「关于 → TVBox → 显示 TVBox」默认关闭，开启后手机 7 项底栏 / TV 左侧导航直达）：支持单仓/多仓/嵌套仓库 URL、注释 JSON、图片伪装 `**Base64`、TVBox AES-128-CBC 加密配置、中文 IDN 域名与 `lives` 一键同步至 IPTV；覆盖苹果CMS XML/JSON（`type 0/1`）、远程云 API（`type 4`）、XBPQ/XYQHiker/XPath/AppYsV2 规则源、QuickJS（`drpy2`/CatVod ESM，6 站点 LRU 上限与失败资源回收）及可选远程 `.jar` 爬虫（默认关闭需确认，支持 `127.0.0.1:9978/proxy` 206 Range）；内置局域网扫码推源（ZXing 二维码 + 一次性令牌）与独立隔离目录 `files/tvbox/`（绝不混入红果 `LibraryStore`/云同步）。
- 独立 Media3（ExoPlayer）全屏播放器 `TvBoxPlayerActivity` 与安全加固：新增专用 `TvBoxHttp.playerHttpClient()`（仅放行本机 `TvBoxProxyServer` 活动端口回环、支持重定向并禁止外部跳转回回环、外网保持 Fake-IP DoH）并统一代理播放流与外挂字幕以维持全局 `usesCleartextTraffic="false"`；`TvBoxM3u8AdFilter` 保留跨被删分片的 `#EXT-X-KEY`/`#EXT-X-MAP` 并在隐式 IV `AES-128` 序号偏移时按 RFC 8216 注入显式 128 位 `IV=`；`TvBoxCastSource.RelayStream` 使用按会话不透明 `seg/s<N>` 映射消除局域网开放 SSRF；`/tvbox-img`、JS `req()` 与媒体代理回环访问均收紧至本机代理自身端口；`TvBoxStore.getState()` 为收藏/历史海报走代理并修复 XBPQ 链式 `a&&b&&c` 与 TV 遥控焦点样式。
- 手机 / TV WebView **0.13.4 / code 127** 已于 2026-12-01 正式发布（冻结提交 `499d310`，标签 `v0.13.4`，6 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对一致，`android/update-phone.json` 与 `android/update-tv.json` 已切至 `0.13.4` 带 `abis` 字段，`TvBoxCoreTest` 48/48 全绿并在静音 `phone36` 模拟器实测 Media3 出画面连播至 `50.7s`；`tvNative` 维持 `0.1.42`）；发行记录见 `docs/android-release-2026-12-01-0.13.4.md`。

## TVBox 热门源一键导入、手机网盘快捷登录自动提取与 0.13.5 发行（2026-12-01）

- 新增 12 组实网探测可用的热门 TVBox 预设一键导入（`TvBoxPresets.java`、`TvBoxStore.addPreset()`、`TvBoxPage.jsx`）：含内置免 Jar「精选采集仓（7 个苹果CMS 稳定站）」、3 个免 Jar 社区单仓（25175 全量测速 / 香雅情 / 高天流云 JS）、3 个多仓聚合（TVboxorg 21 线 / 25175 87 线 / noimank 15 线）与 5 个热门网盘 4K 仓（饭太硬 / 摸鱼儿 / 王小二 / 潇洒 / 南风）；`pickDefaultSiteKey(sites, allowJar)` 在未开 Jar 时自动选中免 Jar 站，多仓 URL 与文本导入均自动探测前 6 条子仓回落，`TvBoxConfigLoader` 拦截失效 HTML 页并给出简明中文提示。
- 新增内置手机网盘 4K 凭证快捷登录助手 `TvBoxPanLoginActivity.java`（强制 HTTPS、适配 Android 15/16 edge-to-edge 安全区、不调 `CookieManager.removeAllCookies()` 保护红果账号）：支持夸克、UC、阿里云盘、115、百度网盘一键登录并自动提取 Cookie / `localStorage.token.refresh_token` 写入隔离目录 `files/tvbox/pan/`；按实测行为为夸克/UC/115 默认启用电脑版宽屏自适应视口（直达扫码/短信登录框，避免手机 UA 跳下载落地页或裁切），阿里/百度默认手机版表单，顶栏支持一键切换。
- 手机 / TV WebView **0.13.5 / code 128** 已于 2026-12-01 正式发布（冻结提交 `804b203`，标签 `v0.13.5`，6 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对一致，`android/update-phone.json` 与 `android/update-tv.json` 已切至 `0.13.5` 带 `abis` 字段，`TvBoxCoreTest` 58/58 全绿并完成静音 `phone36` 模拟器预设导入与网盘登录页实测；`tvNative` 维持 `0.1.42`）；发行记录见 `docs/android-release-2026-12-01-0.13.5.md`。

## 界面去噪与 TV 遥控输入守护、TVBox 抓取与投屏修复、Chrome HLS 与 IPTV 测速修复与 0.13.6 发行（2026-12-01）

- TVBox 投屏全修复与真机 Android Chrome HLS 选路修复：`TvBoxCastSource` 修复 `/ext/<token>seg/s0.ts` 缺失 `/` 导致的 100% 404，重写为上游直连（免回环双跳与 32 会话淘汰）、自动识别无后缀 HLS/渐进式 MP4、内存直答 `HEAD index.m3u8`、多级主清单高画质解包、广告剔除 + 显式 IV AES-128 解密 + 伪图头剥离，并新增 `SourceCastRemuxer`「转 MP4 兼容模式」；`TvBoxPlayerActivity` 与 `TvBoxLanPushServer` 跳过 VPN/蜂窝网卡绑定私网 IPv4、投屏前停本地播放与防双投屏冲突、修复横幅双监听器竞态并补齐控播/模式/诊断入口；`receiver.js` 仅对 Apple Safari 优先原生 HLS，Android Chrome/WebView/桌面浏览器优先加载离线 `/hls.js` 走 MSE（修复 Android Chrome `canPlayType('application/vnd.apple.mpegurl') === 'maybe'` 跳过 `hls.js` 报 `MEDIA_ERR_SRC_NOT_SUPPORTED` 的问题，TVBox/21 源/IPTV 全线受益）。
- 界面精简、TV 遥控输入守护、TVBox 多引擎抓取与 IPTV 测速定位修复：新增 `src/android/tv-input-guard.mjs` 防止 TV 方向键卡死在输入框内（浏览态 `readOnly`，按确认进入编辑、返回退出），精简冗余提示条；修复 TVBox QuickJS/XBPQ/XYQHiker 引擎、相对路径中文/括号编码、GitHub 代理双斜杠解包与选站逻辑；修复 IPTV 自动归属与运营商检测及并发测速稳定性。
- 双静音模拟器端到端验收（`tv34_dpad` API 34 + `phone36` API 36）：实测 TVBox 魔都资源 DLNA 代理直投（`720×1280` + 续播 + 暂停/继续遥控）、DLNA 转 MP4 兼容（29 MB ISO MP4 / `49,097,933 B` HTTP 206 `上游失败=0`）、真机 Android Chrome 浏览器投屏（`hls.light.min.js` + `c2.goldfish.h264.decoder` 硬解 `720×1280`、`正文写出=7,258,288 B`、`播放确认=true`、`有效推进=true` + Chrome 内「下一集」无缝切第 2 集）与 `phone36` `wlan0` 发端绑定及红果 `LibraryStore` 零污染。
- 手机 / TV WebView **0.13.6 / code 129** 已于 2026-12-01 正式发布（冻结提交 `4c677c8`，标签 `v0.13.6`，6 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对一致，`android/update-phone.json` 与 `android/update-tv.json` 已切至 `0.13.6` 带 `abis` 字段，`TvBoxCoreTest` 74/74、`IptvTest` 181/181、`check-android-browser-receiver` 9 组/48 项、`npm run check:android` 62/62 全绿；`tvNative` 维持 `0.1.42`）；发行记录见 `docs/android-release-2026-12-01-0.13.6.md`。

## 五大网盘官方扫码与单手机存码认证、本地 /file 凭证直通与 0.13.7 发行（2026-12-01）

- 解决手机端无法获取网盘认证问题：新增原生五大网盘官方 HTTPS 扫码认证引擎 `TvBoxPanQrAuth.java`（夸克 `uop.quark.cn` + `drive-pc` 补齐 `__puus`、UC `api.open.uc.cn` + `pc-api` 补齐 `__puus`、阿里云盘 `passport.aliyundrive.com` 直接解码 `bizExt` 取得 `refreshToken`、115 `qrcodeapi.115.com` + `passportapi.115.com` 换取 `UID/CID/SEID/KID`、百度网盘 `passport.baidu.com` `unicast` + `qrbdusslogin` 补齐 `BDUSS/STOKEN`）。
- 重写 `TvBoxPanLoginActivity.java` 为默认官方扫码模式（720×720 白边二维码），手机端提供一键「保存二维码并打开网盘 App」（零权限 `MediaStore` 存至 `Pictures/Hongguo/` + `phone/AndroidManifest.xml` `<queries>` 拉起本机 App，切后台期间持续轮询，确认后切回自动落盘并经 `TvBoxBridge.notifyExternalStateUpdate` 实时刷新 UI），右上角保留懒加载升级版网页登录（原生移动视口 + `onCreateWindow` OAuth 弹窗 + 多域 Cookie 自动补全）。
- `TvBoxProxyServer.java` 新增白名单只读 `/file/...` 沙箱映射（`quark_cookie.txt` / `uc_cookie.txt` / `alitoken.txt` / `token.txt` / `115_cookie.txt` / `baidu_cookie.txt` / `pikpak.txt` 与合成 `tokenm.json`，拦截 `..` 路径穿越），`TvBoxJarLoader.resolveSpiderExtText()` 重写 `clan://localhost/` 至活跃代理端口并补齐空白 JSON 网盘字段。
- 手机 / TV WebView **0.13.7 / code 130** 已于 2026-12-01 正式发布（冻结提交 `95c2da0`，标签 `v0.13.7`，6 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对一致，`android/update-phone.json` 与 `android/update-tv.json` 已切至 `0.13.7` 带 `abis` 字段，`TvBoxCoreTest` 90/90 全绿并完成静音 `phone36` 模拟器五大网盘实网二维码生成、零权限相册存码与网页切换实测；`tvNative` 维持 `0.1.42`）；发行记录见 `docs/android-release-2026-12-01-0.13.7.md`。

## TVBox 预设清洗、20 站直连仓、站源测速与 DASH/代理流播放修复与 0.13.8 发行（2026-12-01）

- 预设仓实测清洗与苹果CMS 体验升级：`TvBoxPresets` 剔除失效/臃肿旧仓并收敛为 7 个实测存活预设（内置免 Jar「精选直连仓」由 7 站扩充至 20 个实测 HTTPS 苹果CMS 站并启用 `cleanCategories` 过滤成人分类，保留饭太硬/潇洒/摸鱼儿/南风/TVboxorg/noimank 6 个活跃社区仓）；`TvBoxEngine.parsePlayLines` 对苹果CMS 站稳定将直连 `.m3u8` 线路置于 HTML 分享包装页之前（不影响 Jar 4K 网盘线路顺序）；`TvBoxStore.looksUtilityOrBannerSite` 扩展跳过社区仓横幅占位站（如 `点我切源`）。
- TVBox 站源测速引擎与 Media3 DASH/代理流修复：新增 `probeActiveSites()` 6 路并发真实探活（校验实际影片列表、区分 `ok`/`search_only`/`need_jar`/`dead`，24h 隔离缓存于 `files/tvbox/site_health.json`，自动按延迟排序并切离失效站，聚合搜索跳过已测失效站，前端支持「一键测速去失效」与「仅看可用」筛选）；`TvBoxProxyServer` 补齐查询串 `.m3u8`/`type=mpd` 识别、`rewriteDashManifest()` 代理重写 DASH `<BaseURL>` 并在并存 `avc1` 时剔除触发 Media3 1.5.1 `HevcConfig.parseImpl` 越界的冗余 `hvc1` 轨，`TvBoxPlayerActivity` 显式传入 HLS/DASH MIME，`TvBoxBridge` 净化空指针英文报错；维持全局 `usesCleartextTraffic="false"` 安全红线。
- 手机 / TV WebView **0.13.8 / code 131** 已于 2026-12-01 正式发布（冻结提交 `2ee4eff`，标签 `v0.13.8`，6 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对一致，`android/update-phone.json` 与 `android/update-tv.json` 已切至 `0.13.8` 带 `abis` 字段，`TvBoxCoreTest` 99/99、`npm run check:android` 62/62、`check-android-browser-receiver` 48/48 全绿并在静音 `phone36` 模拟器实测红牛/魔都/360 1080P、饭太硬比特与 B站 DASH 硬解播放；`tvNative` 维持 `0.1.42`）；发行记录见 `docs/android-release-2026-12-01-0.13.8.md`。

## TVBox 播放器真全屏与自动横屏、点击显示完整视频信息与 0.13.9 发行（2026-12-01）

- 真全屏与布局自适应修复：`TvBoxPlayerActivity` 与 `IptvPlayerActivity` 统一接入 `OnLayoutChangeListener`、`LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES` 与 `WindowInsets` 安全区适配；新增纯 Java 可单测 `PlayerGestures.computeSurfaceSize()` 支持非方像素比 SAR 与 2.4× 居中裁切铺满（彻底消除横竖屏切换后画面卡在旧尺寸小方块的问题）；手机端播放宽屏影视剧自动切入横屏全屏（竖屏短剧保持竖屏），进度条最右侧新增一键「全屏 / 竖屏」按钮。
- 点击显示完整视频与实时播放信息：`TvBoxPage.jsx` 透传完整影片元数据（年份/地区/分类/状态/导演/主演/简介）；`TvBoxPlayerActivity` 顶栏重构为宽敞两层排版并实时展示来源/线路/分辨率/视频与音频编码及影片摘要，点击片名/信息栏/「详情」弹出可滚动「影片与播放信息」完整浮层；顶栏与底栏拦截点击防误关控制栏，TV 端支持鼠标/触摸单击及遥控器 `INFO`/上下键无暂停唤出信息栏。
- 手机 / TV WebView **0.13.9 / code 132** 已于 2026-12-01 正式发布（冻结提交 `e4d09d8`，标签 `v0.13.9`，6 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对一致，`android/update-phone.json` 与 `android/update-tv.json` 已切至 `0.13.9` 带 `abis` 字段，`TvBoxCoreTest` 101/101 全绿并在静音 `phone36` 模拟器真机截图验收自动横屏全屏、2340×1080 铺满、详情浮层与竖屏↔全屏往返切换；`tvNative` 维持 `0.1.42`）；发行记录见 `docs/android-release-2026-12-01-0.13.9.md`。

## 全国 29 省运营商纯单播 IPTV 源库、每日自动更新与 0.13.10 发行（2026-12-01）

- 仓库内置省运营商纯单播源库与每日自动更新（`iptv/upstreams.json`、`scripts/sync-iptv-isp.mjs`、`.github/workflows/update-iptv-isp.yml`）：从 95 份公开 GitHub 省运营商直连 HTTP/HLS 单播/OTT 上游清单汇总清洗生成 **29 省 / 55 份清单 / 16,472 条直连线路**（IPv4 `14,782` + IPv6 `1,690`，产出 `iptv/isp-registry.json` 与 `iptv/sync-report.md`）；无条件剔除所有组播协议（`rtp://` / `udp://` / `igmp://`）、`rtsp://`、公网/局域网 `udpxy` 转发（`/rtp/`、`/udp/`、`224–239.x.x.x`）及 VLAN `10.x` 地址；每日 04:00 CST（`cron: '0 20 * * *'`）定时自动同步，仅做拉取清洗去重（不在海外 Runner 淘汰国内运营商内网流），按 SHA-256 判重实现无变更零提交并带 `[skip ci]`。
- Android 客户端云端动态接入（`IptvDefaults.java`、`IptvStore.java`、`IptvAutoEngine.java`、`src/android/IptvPage.jsx`）：归属省份扩展至全国 **31 省/直辖市**，运营商新增 **广电**（`broadcast`）；智能测速自动经镜像梯子拉取 `iptv/isp-registry.json`（本地 12h 缓存于 `filesDir/iptv/isp_registry_cache.json`，离线回落内置 6 省源）并按「精确省+运营商 → 同省其他运营商」优先在本地网络实时测速；自动抓源入口二次拦截组播/局域网 `udpxy`（保留手动导入自家路由器 `udpxy` 订阅）。
- 手机 / TV WebView **0.13.10 / code 133** 已于 2026-12-01 正式发布（冻结提交 `f897639`，标签 `v0.13.10`，6 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对一致，`android/update-phone.json` 与 `android/update-tv.json` 已切至 `0.13.10` 带 `abis` 字段，`IptvTest` 205/205、`TvBoxCoreTest` 101/101、`npm run check:android` 62/62、`check-android-browser-receiver` 48/48 全绿且 GitHub Actions Run `46650650539` 实测 `success`；`tvNative` 维持 `0.1.42`）；发行记录见 `docs/android-release-2026-12-01-0.13.10.md`。

## 全端播放进度保存与续播修复与 0.13.11 / tvNative 0.1.43 发行（2026-12-01）

- 修复 7 处导致播放进度丢失/清零/读不出的根因：`AccountSync.foreground()` 与 `OfficialWebAccount.probeCloud()` 停止游客态前台云探测与无效 `cloudGeneration++` 竞态（解决 `tvNative` 详情页退出播放后永久卡死「读取记录…」）；`PlayerActivity` 在自动连播与手动换集前立即同步落盘下一集、终集保留 `dur` 供「已看完」判定并防止 `VideoView` Surface 销毁回零及初始 `seekTo` 竞态覆写 `0`；`LibraryStore` / `SourceHistoryStore` 新增同步 `.commit()` 刷盘供 `exitPlayer()`/`onPause()`/`onSaveInstanceState()` 调用；`App.jsx` 首页「继续观看」阈值由 `>30s` 调整为「第 2 集及以上或本集 `≥3s` 且未看完」；`VlcSoftLayer` 延后 `pendingSeekMs` 至 `Playing`/`LengthChanged` 并在暂停/拖动/停止主动刷盘；`TvBoxPlayerActivity` 保护 `STATE_IDLE` 待续播进度；桌面新版壳 `android-bridge.js` / `desktop-android-player/player.html` 修复 `resumeMs` 传参、毫秒/秒单位错配、封面保留及退出落盘。
- 手机 / TV WebView **0.13.11 / code 134** 与原生电视 **tvNative 0.1.43 / code 44** 已于 2026-12-01 同步正式发布（冻结提交 `131ebd3`，标签 `v0.13.11` 与 `v0.1.43`，8 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对一致，`android/update-phone.json`、`android/update-tv.json` 与 `android/update-tvnative.json` 均已更新带 `abis` 字段，`PlaybackProgressHarness` 9 组/24 项、`OfficialAccountFlow` 107 项、`IptvTest` 205 项、`TvBoxCoreTest` 101 项、`npm run check:android` 62 项及三端静音模拟器实测全绿）；发行记录见 `docs/android-release-2026-12-01-0.13.11.md`。

## 红果 7.4.5.32 V5 取源恢复、短剧趋势雷达与 0.13.12 发行（2026-12-02）

- 2026-12-02 中午起红果上游停用旧版 `7.4.3.32` `player/v1` 及 Medusa `field21 = 377`（一律返回 `HTTP 200 / 0 字节`，旧版 SDK 素材亦已 404）。`PlaybackSignerV5` 与 `RegisteredPlaybackModel` 全线升级为 **`7.4.5.32` + Medusa `field21 = 312`** 五级梯子领衔（`preload/v1` 主 `reading.snssdk.com` / 备 `sinfonlineb`、`device_level = 4` → `player/v1` `sinfonlinea`、`device_level = 1` → `video_tab` 主 `sinfonlineb` / 备 `hl`），360P–1080P 全档稳定返回安卓硬解兼容的 `bytevc1/HEVC` 片源，旧 `SdkPlaybackClient` 退作兜底；`ModelHttpTransport.validate()` 精确放行新增主备节点；`AppMediaSource.decode()` 补齐读取 `video_meta.codec_type` 回退。
- 发现页接入短剧趋势雷达（`DramaRadarClient`/`DramaRadarRequests`、`NativeBridge.getDramaRadar`、`src/android/drama-radar.mjs`、`App.jsx`、`src/native/android-bridge.js`）：经国内镜像梯子 + jsDelivr + GitHub Pages 兜底及 6 小时缓存拉取 `skydeadpeng/drama-radar` 每日摘要，新增「趋势雷达」专区（潜力新剧 / 收藏飙升 / 名次飙升 / 热度增速 / 首次上榜 / 7日黑马）与热播榜趋势角标。
- 手机 / TV WebView **0.13.12 / code 135** 已于 2026-12-02 正式发布（冻结提交 `d91ea98`，标签 `v0.13.12`，6 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对一致，`android/update-phone.json` 与 `android/update-tv.json` 已切至 `0.13.12` 带 `abis` 字段，`RegisteredPlaybackModelTest` 30 组/334 项、`AppEpisodeListTest` 92 项、`SdkPlaybackVectorsTest` 77 项、`AppMediaSourceTest` 32 项、`DramaRadarClientTest` 20 项、`IptvTest` 205 项、`TvBoxCoreTest` 101 项、`npm run check:android` 62 项及真实线上下载解密解码校验与静音模拟器实测通过）；原生电视 **tvNative 0.1.44 / code 45** 同日跟进发布（冻结提交 `46e9968`，标签 `v0.1.44`，`arm64-v8a` / `armeabi-v7a` 双架构包经 GitHub 公开 Releases API 服务端 SHA256 与字节数核对一致，`android/update-tvnative.json` 已切至 `0.1.44` 带 `abis` 字段，`minSdk 23` 经 `lintVitalTvNativeRelease` 与脱糖复核）；发行记录见 `docs/android-release-2026-12-02-0.13.12.md` 与 `docs/android-release-2026-12-02-0.1.44.md`。

## 全设备 DLNA 精确片尾暂停自动下一集修复与 0.13.13 手机版发行（2026-12-02）

- 小鹏车机实机诊断（`鹏友2049258的屏幕`，`PAUSED_PLAYBACK`、`49000/49000`）确认其播完一集后与极氪同样停在精确片尾暂停；`DlnaSession` 移除原先仅限 `Zeekr-xxxx_投屏` 的 `pausedEofProfile` 设备名白名单，对所有 DLNA 设备统一启用严格的精确片尾暂停判定（`profile=PAUSED_EOF`，保留全部真实向前推进、播放意图、同集 URI、`position == duration` 连续 3 次 / ≥ 2 秒守卫与原有 `STOPPED`/`NO_MEDIA_PRESENT` 路径）。
- 手机版 **0.13.13 / code 136** 已于 2026-12-02 正式发布（冻结提交 `378b9bf`，标签 `v0.13.13`，3 个分架构与双架构通用手机包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对一致，`android/update-phone.json` 已切至 `0.13.13` 带 `abis` 字段，9 组 DLNA 套件 1,058 项检查、`npm run check:android` 62 项、`lintVitalPhoneRelease` 与兼容证书校验全绿；TV WebView 无改动维持 `0.13.12` 且 `android/update-tv.json` 不变，`tvNative` 维持 `0.1.44`）；发行记录见 `docs/android-release-2026-12-02-0.13.13.md`。

## 真实设备块取源、远端热切换配置、起播提速与 0.13.14 / tvNative 0.1.45 三端发行（2026-12-03）

- 真实设备 Medusa 块 + `field21 = 369` 领衔取源（`PlaybackSignerV5`、`RegisteredPlaybackModel`）：按 `device_id` 确定性生成完整真实设备 Medusa 结构（field 12/15/23/24，`flags=00`，避开上游已切空的 `04 05` 并严格保持 `field(10) == outer_prefix_flags`），默认 6 路梯子调整为 `player_v1_device` → `preload_device` → `preload_primary` → `preload_backup` → `video_tab` → `video_tab_alt`，解决持久化旧 `device_id` 在 `f21=312` 返回空 200 的问题并实现首跳 ~200ms 命中。
- 远端热切换（`PlaybackRuntimeConfig`、`android/playback-runtime.json`、`HongguoApplication`、`AppEpisodeList`）：纯 Java 兼容 `minSdk 23`，经 7 路国内镜像梯子拉取并原子缓存 2 小时（全空 5 分钟冷却刷新），严格白名单校验可热切换路线顺序、版本号、`medusaMode`/`medusaFlags`、`field21`、`deviceLevel`、`sdkFallback` 与详情参数，禁止注入任意域名或凭据。
- 起播与网络优化（`EpisodeResolver`、`PlaybackSources`、`NetworkGuard`）：`hasKnownNoWebRoute` 在已知 `v1_...` 预览剧集第 4 集及之后直接优先走 App 取源（保留失败后官网兜底，正片与下集预取均跳过 6–10 秒无效官网探测）；`officialAddresses` 复用 180 秒 DoH 缓存并按调用方剩余预算收敛超时；`publicAddresses` 仅对 RFC 2544 Fake-IP（`198.18.0.0/15`）启用 DoH 自动兜底，维持回环与内网严格拦截。
- 手机 / TV WebView **0.13.14 / code 137**（标签 `v0.13.14`）与原生电视 **tvNative 0.1.45 / code 46**（标签 `v0.1.45`）已于 2026-12-03 同源正式发布（冻结提交 `0d0b773`，8 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 与字节数核对一致，`android/update-phone.json`、`android/update-tv.json`、`android/update-tvnative.json` 全部切至新版本带 `abis` 字段，全量离线单测与静音模拟器实测 1080P 秒级出画面通过）；发行记录见 `docs/android-release-2026-12-03-0.13.14.md`。

## IPTV 省级源纯净模式、一键秒开与 0.13.15 发行（2026-12-03）

- 应用户要求优化 IPTV 省级源体验（`IptvStore`、`IptvAutoEngine`、`IptvDefaults`、`IptvBridge`、`src/android/IptvPage.jsx`、`src/android/iptv.css`）：锁定归属省份 + 运营商时默认开启 `provinceOnly`（仅拉取本省纯单播 IPTV，不再混入 4 个公开大合集，未收录省份自动安全回落公开源），加载或测速完成后自动清理多余的内置默认源 `builtin_vbskycn`（保留用户手动导入的自定义订阅），订阅名称直显为 `{省份}{运营商} IPTV`。
- 新增 `loadProvinceDirect` 免测速一键直连加载（剔除组播/中继、赞助广告假分组、占位死链及纯 IPv4 下的 IPv6 地址，按清晰度与 `央视 → 卫视 → 4K/高清 → 本省地方` 排序，主页刷新键支持直接重拉），同时保留「仅测速本省源」；订阅管理页将省/运营商选择器置顶，开启纯省源时自动隐藏下方 4 个公开源清单。
- 手机 / TV WebView **0.13.15 / code 138** 已于 2026-12-03 正式发布（冻结提交 `dc3b939`，标签 `v0.13.15`，6 个分架构与双架构通用包经 GitHub 公开 Releases API 服务端 SHA256 与字节数核对一致，`android/update-phone.json` 与 `android/update-tv.json` 已切至 `0.13.15` 带 `abis` 字段，`IptvTest` 215/215、`npm run check:android` 62/62、`lintVital*` 全绿；`tvNative` 无 IPTV 直播界面维持 `0.1.45` 且 `android/update-tvnative.json` 不变）；发行记录见 `docs/android-release-2026-12-03-0.13.15.md`。

## IPTV 省源直连修复、29 省仓库直链并发竞速与 0.13.16 发行（2026-12-03）

- 修复 `0.13.15` 省级 IPTV 点击「直接加载」立即报 `直播操作无效` 的根因（`src/android/iptv-bridge.mjs` 的 `METHODS` 漏加 `'loadProvinceDirect'`），并在 `scripts/check-android-project.cjs` 新增 `iptv_bridge_parity` 自动校验强制保证 JS 桥接、`IptvBridge.java` 与 `IptvPage.jsx` 双向方法一致。
- 全部 29 省 / 55 份省源直连本仓库并并发提速（`IptvDefaults`、`IptvStore`、`IptvHttp`、`IptvPage.jsx`）：内置 `PROVINCE_SOURCES` 全面切换至 `skydeadpeng/hongguo-android-cast/main/iptv/isp/<code>-<isp>.m3u`；新增 `fastly.jsdelivr.net` / `gcore.jsdelivr.net` 节点，`fetchTextWithMirrors` 升级为 4 路并发竞速 + 优先线路 1.5s 对冲 + HTML/非 JSON 代理拦截页过滤，文本订阅启用透明 gzip 压缩；`autoConfig.provinceIsps` 驱动前端选省自动选中可用运营商并标注同省兜底与未收录省份。
- 手机 / TV WebView **0.13.16 / code 139** 已于 2026-12-03 正式发布（冻结提交 `4a90129`，标签 `v0.13.16`，6 个分架构与双架构通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对一致，`android/update-phone.json` 与 `android/update-tv.json` 已切至 `0.13.16` 带 `abis` 字段，`IptvTest` 323/323、`npm run check:android` 62/62 + `iptv_bridge_parity`、`lintVital*` 全绿并完成静音 `phone36` 模拟器真实 UI 点击验收；`tvNative` 维持 `0.1.45` 且 `android/update-tvnative.json` 不变）；发行记录见 `docs/android-release-2026-12-03-0.13.16.md`。

## 默认 f21=369、报错自动热刷新、应用内一键更新配置与 0.13.17 / tvNative 0.1.46 三端发行（2026-12-03）

- 2026-12-03 约 18:25 起红果上游停用 V5 `field21 = 312`（`video_detail/v1/` 统一返回 `StatusCode: 110001`，classic `312` 播放路线全空）。已先推送 `android/playback-runtime.json`（提交 `020b1cb`）热切至 `medusaMode = "device"` + `field21/deviceField21/detailField21 = 369`；本版将 `PlaybackRuntimeConfig.Policy.DEFAULT` 内置默认值同步切为真机 `f21 = 369` + 5 条不重复线路（`player_v1_device` → `preload_device` → `preload_backup` → `video_tab_device` → `video_tab_alt`），桌面端 `src/native/app-source.js` 同步切至 `369`。
- 远程热切自愈升级（`PlaybackRuntimeConfig`、`AppEpisodeList`、`RegisteredPlaybackModel`）：缓存 TTL 缩至 30 分钟、报错刷新冷却缩至 2 分钟、镜像扩至 8 路（增 `gcore.jsdelivr.net`）并采用 4 路并发竞速与 `Cache-Control: no-cache`（纯 Java 兼容 `minSdk 23`）；分集详情遇 `BUSINESS_REJECTED`（`110001`）/ `EMPTY_RESPONSE` 及前台播放遇全空 / `BUSINESS_DENIED` 时，当场同步热刷并在规则变动后原地重新签名重试，不再卡 2 小时缓存。
- 应用内一键手动更新线路配置（`NativeBridge`、`src/android/bridge.mjs`、`src/android/App.jsx`、`TvNativeActivity`、`scripts/check-android-project.cjs`）：新增 `getPlaybackConfig` / `refreshPlaybackConfig` 独立线程桥接及主桥接 JS↔Java 一致性静态校验；手机 / TV WebView「关于」页与原生电视 `tvNative`「设置」页均新增「播放线路配置」卡片与一键「更新线路配置 / 立即更新」按钮，随时可绕过缓存即时生效。
- 手机 / TV WebView **0.13.17 / code 140**（标签 `v0.13.17`）与原生电视 **tvNative 0.1.46 / code 47**（标签 `v0.1.46`）已于 2026-12-03 同源正式发布（冻结提交 `3f4a3dc`，纯净构建不含工作区未提交的 IPTV 在研改动，8 个分架构与双架构通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对一致，`android/update-phone.json`、`android/update-tv.json`、`android/update-tvnative.json` 全部切至新版本带 `abis` 字段，全量离线单测、`lintVital*` 与实网 `110001` 自动热刷原地恢复验收通过）；发行记录见 `docs/android-release-2026-12-03-0.13.17.md`。

## 修复 0.13.17 影视来源模块漏打包与 0.13.18 发行（2026-12-03）

- 根因与修复：`scripts/build-android.sh` 此前未自动调用 `node scripts/build-android-source-modules.cjs`，导致 `0.13.17` 在干净工作树构建时遗漏全部 21 个 `assets/source-modules/*` 导致打开「影视来源」报错；已修复 `scripts/build-android.sh` 每次构建前自动生成校验 21 个模块，并在 `scripts/check-android-release.mjs` 新增第 10 项强校验（`aapt list` 核对 `index.json` 与 21 个模块 `manifest.json`/`main.js`/`runtime.js`）。
- 手机 / TV WebView **0.13.18 / code 141** 已于 2026-12-03 正式发布（冻结提交 `8472632`，标签 `v0.13.18`，6 个分架构与双架构通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对一致，`android/update-phone.json` 与 `android/update-tv.json` 已切至 `0.13.18` 带 `abis` 字段，`ANDROID_RELEASE_OK (10/10)` 与 `lintVital*` 全绿；`tvNative` 无影视来源界面维持 `0.1.46` 且 `android/update-tvnative.json` 不变）；发行记录见 `docs/android-release-2026-12-03-0.13.18.md`。

## IPTV Media3/EPG/隐藏、TVBox 弹幕/同名聚合、三端 PiP/锁屏/定时、封面代理与 0.13.19 发行（2026-12-04）

- **IPTV 电视直播升级与 EPG 电子节目单**（`IptvExoSurface`、`IptvEpgEngine`、`IptvParser`、`IptvStore`、`IptvPlayerActivity`、`IptvPage.jsx`）：直播播放内核升级至 Media3 ExoPlayer（支持硬解回退、多音轨切换与原始 `udpxy` MPEG-TS，维持全局 `usesCleartextTraffic="false"`）；新增 8 秒首帧 / 14 秒卡顿看门狗、单线重连、工作线路自动记忆、频道手动隐藏与回收站恢复、TV 遥控器 `0–9` 数字换台 OSD 与手机端 `sensorLandscape` 预声明；新增纯 Java 双协议 EPG 引擎（支持 DIYP JSON 与 XMLTV `.xml`/`.xml.gz` 自动解压、频道名归一化、128 频道 4h 缓存、M3U `url-tvg`/`x-tvg-url` 提取与自定义模板配置），播放器顶栏/换台 OSD 及「节目单」弹窗展示当前/下个节目与当日节目表。
- **TVBox 弹幕、跨源同名合并与播放加固**（`TvBoxDanmakuClient`、`DanmakuOverlay`、`TvBoxParserResolver`、`TvBoxPlayerActivity`、`TvBoxStore`、`TvBoxPage.jsx`）：复用 `DanmakuOverlay` 接入 TVBox 弹幕（支持解析返回地址及自定义 `{title}`/`{ep}`/`{url}` 模板，兼容 B 站/弹弹play XML 与 DPlayer/弹弹play JSON，500ms 去重，支持字号/透明度/±5 秒偏移与局域网推弹幕）；全站搜索新增本地历史标签与「同名合并」多站源聚合弹窗；播放器新增解码容错、自动切线容灾、投屏进度条接管、10 秒定期进度保存与单条历史删除。
- **三端统一操控、局域网伴侣备份与低内存封面代理**（`PlayerPipHelper`、`PlayerSleepTimer`、`PlayerActivity`、`TvBoxLanPushServer`、`NativeBridge`、`MainActivity`、`App.jsx`、`HongguoApplication`）：三套播放器统一支持画中画（PiP）、锁屏防误触与睡眠定时关闭；局域网伴侣页新增 IPTV 推送、EPG、实时弹幕推送与非敏感数据一键备份/恢复（严禁导出网盘 Cookie/Token 或自动开启 `allowJar`）；红果官方封面改为 WebView 透明 `OkHttp` 流式按需转码代理（`NetworkGuard.sourceAddresses` DoH + 5 分钟域名缓存 + TV 4 MB / 手机 6 MB LRU + `onTrimMemory` 回收）；TV 详情新增 30 集遥控器分组芯片，手机开启 TVBox 时底栏折叠重复「搜索」保持 6 项并常驻顶栏搜索。
- 手机 / TV WebView **0.13.19 / code 142** 已于 2026-12-04 正式发布（冻结提交 `128aa05`，标签 `v0.13.19`，6 个分架构与双架构通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对一致，`android/update-phone.json` 与 `android/update-tv.json` 已切至 `0.13.19` 带 `abis` 字段，`check:android` 62/62、`IptvTest` 417/417、`TvBoxCoreTest` 113/113、`lintVital*` 全绿并完成静音 `phone36` + `tv34_dpad` 双模拟器真剧/直播/TVBox 实测验收；`tvNative` 维持 `0.1.46` 且 `android/update-tvnative.json` 不变）；发行记录见 `docs/android-release-2026-12-04-0.13.19.md`。

## Media3 兼容解码、IPTV 回看/自动续播、Keystore 网盘加密、字幕进阶、扫码推搜词、WebDAV 同步、原生批量下载与 0.13.20 发行（2026-12-04）

- **红果与 21 源 Media3 兼容解码层与原生后台批量下载**（`Media3VodLayer`、`SoftDecoder`、`PlayerActivity`、`BatchDownloadQueue`、`NativeBridge`、`App.jsx`、`style.css`）：`phone`/`tv` 复用 Media3 ExoPlayer 提供自动/手动兼容解码回退（含 `MEDIA_ERROR_MALFORMED`，`tvNative` 保持零依赖不变）；红果批量下载下沉至进程级后台队列 `BatchDownloadQueue`（离开详情页继续解析入队、单批上限 200 集、支持「下载」页实时进度条与停止，修复批量下载主按钮配色对比度）。
- **IPTV 标准回看与进直播自动续播**（`IptvParser`、`IptvStore`、`IptvEpgEngine`、`IptvPlayerActivity`、`IptvBridge`、`IptvPage.jsx`）：支持 M3U `catchup` / `catchup-source` / `catchup-days` 解析持久化、多格式时间占位符与默认 `?playseek=` 回看拼装（复用回环 SSRF 拦截），节目单弹窗可直点 `[回看]` 并一键「返回直播」或播毕自动回直播；新增「进直播自动续播上次频道」开关并纳入非敏感备份。
- **TVBox Keystore 网盘加密、字幕进阶、局域网推搜词与 HTTPS WebDAV 同步**（`TvBoxPanVault`、`TvBoxSubtitleHelper`、`WebDavSyncClient`、`TvBoxStore`、`TvBoxPlayerActivity`、`TvBoxLanPushServer`、`TvBoxPage.jsx`）：网盘 Cookie/Token 与 WebDAV 密码升级为 `AndroidKeyStore` AES-256-GCM 绑定 AAD 加密存储（自动迁移旧明文并清除遗留 `pan/*.txt`）；播放器新增 4 档字幕高度、SRT/VTT/ASS 时间轴偏移重写与 SAF 本地外挂字幕；局域网伴侣页新增第 0 卡推搜词（直搜 TVBox 或红果）；新增强制 `https://`、拦截回环 SSRF 且不外泄凭据的 WebDAV 跨端同步。
- 手机 / TV WebView **0.13.20 / code 143** 已于 2026-12-04 正式发布（冻结提交 `a7c10e3`，标签 `v0.13.20`，6 个分架构与双架构通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对一致，`android/update-phone.json` 与 `android/update-tv.json` 已切至 `0.13.20` 带 `abis` 字段，`check:android` 62/62、`IptvTest` 434 项、`TvBoxCoreTest` 132 项、`lintVital*` 与 `ANDROID_RELEASE_OK (11/11)` 全绿，完成静音 `phone36` + `tv34_dpad` 双模拟器真剧/直播/TVBox/Keystore/推搜词/后台批下实测验收；`tvNative` 维持 `0.1.46` 且 `android/update-tvnative.json` 不变）；发行记录见 `docs/android-release-2026-12-04-0.13.20.md`。

## IPTV 免费 HTTPS EPG/回看进度条、TVBox 流式全站搜、手机息屏听剧/热门短评/WebDAV v2、tvNative 瘦身对齐与 0.13.21 / 0.1.47 发行（2026-12-04）

- **IPTV 免费 HTTPS EPG 体系、抽屉/卡片节目单与回看进度条**（`IptvEpgEngine`、`IptvStore`、`IptvBridge`、`IptvPlayerActivity`、`IptvPlayerSurface`、`IptvExoSurface`、`IptvPage.jsx`、`iptv.css`）：替换失效默认源，改为国内直连免费 HTTPS `.xml.gz`（Gitee `112114.xml.gz`/`51zmt.xml.gz`）+ HTTPS DIYP（`epg.51zmt.top:8001`、`epg.112114.xyz`）+ 订阅页 6 个内置免费预设一键切换；修复自动模式被 `vbskycn` 自带明文 HTTP `x-tvg-url` 阻塞及中文频道名 + `4K/HD` 归一化问题，开箱在手机/TV 频道卡片与播放器 2 行左侧抽屉显示「正在播 + 进度条」；回看新增独立进度条、暂停/继续与 TV 左右键 ±15 秒快进退回。
- **TVBox 流式全站搜、手机息屏听剧、官网热门短评、Media3 优先与 WebDAV v2**（`TvBoxEngine`、`TvBoxBridge`、`TvBoxPage.jsx`、`BackgroundAudioService`、`SeriesReviewsClient`、`PlayerOptions`、`Media3VodLayer`、`PlayerActivity`、`SourceHistoryStore`、`WebDavSyncClient`、`NetworkGuard`、`App.jsx`）：TVBox 全站搜改为 `searchAllStream` 边搜边出、实时同名合并与随时中止；手机红果播放器新增「听剧」前台 `mediaPlayback` 服务（锁屏/蓝牙控播与后台保活）、详情与播放器只读官网「评分与热门短评」（`/detail` → `/player` 兜底）及详情「播放解码引擎」直接首选 Media3；WebDAV 备份升至 `schemaVersion: 2`（含 21 源历史且严禁外泄凭据）并增「启动自动检查」更新提示；`NetworkGuard` 在 Fake-IP 回落 DoH 时对红果官方国内域名优先国内 DoH（21 外部源保持原 DoH 顺序）。
- **`tvNative 0.1.47` 依赖瘦身与红果对齐**（`android/app/build.gradle`、`src/tvNative/java/.../SourceService.java`、`TvUi`、`TvNativeActivity`、`TvDetailActivity`）：多源运行时与 Rhino/Jsoup 仅编入 `phone`/`tv`，清理未用 `assets/(web|source-modules|receiver|third-party)`（`unused_assets=0`、runtime 零冗余依赖、单包缩减 >1.05 MB）；发现页对齐 4 大热播榜（金/银/铜名次角标 + 热度）+ 真人/漫剧/AI/近7天 + 最热/最新/动态题材，详情页新增 30 集遥控器分段芯片与「更多 → 热门短评」。
- 手机 / TV WebView **0.13.21 / code 144** 与原生 TV **0.1.47 / code 48** 已于 2026-12-04 同步正式发布（冻结提交 `eb753c1`，标签 `v0.13.21` 与 `v0.1.47`，全部 8 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 8/8 一致，`android/update-phone.json`、`android/update-tv.json`、`android/update-tvnative.json` 均已更新带 `abis` 字段，全部离线测试与静音 `phone36` + `tv34_dpad` 双模拟器实测零崩溃通过）；发行记录见 `docs/android-release-2026-12-04-0.13.21.md`。

## `tvNative` 修复 Issue #16、兼容 Android 4.2+ (`minSdk 17`) 与 0.1.48 发行（2026-12-05）

- **Issue #16 四项兼容修复**（`LegacyFiles`、`TvDownloads`、`LibraryStore`、`TvDetailActivity`、`MediaProvider`、`PlayerOptions`、`PlayerActivity`）：全链路移除 `java.nio.file` 改用 `java.io` 原子替换；下载与离线播放补齐存储权限申请及无权限（`EACCES`）自动降级应用私有目录；修复小米 MiPlayer 等严格状态机暂停态改倍速报 `-38`（`API < 23` 跳过 `PlaybackParams`）；`tvNative` 与 `API < 26` 切清晰度改走 `singleDecoderSwitch()` 先停旧再启新，消除单解码器并发 `error 100`。
- **Android 4.2+（`minSdk 17`）运行栈与多版本模拟器实测加固**（`android/app/build.gradle`、`LegacyTlsCompat`、`res/raw/legacy_root_cas.pem`、`HongguoApplication`、`OfficialAccountVault`、`AccountTokenVault`、`AppUpdater`、`SoftDecoder`、`VlcSoftLayer`）：仅对 `tvNative` 引入 `OkHttp 3.12.13` + `Conscrypt 2.5.3` + `MultiDex 2.0.1` + 41 个内置现代公开根证书（`phone`/`tv` 维持 `minSdk 26` 与 `OkHttp 4.12.0` 不变），新增无 NEON ARMv7 防 `SIGILL` 探测、Android 4.2–4.4 裸 `SSLSocket` SNI 补齐、`Theme.Holo.NoActionBar` pre-21 主题、`API < 23` Encrypt-then-MAC 保险箱与 `API < 24` `file://` 更新交接；并修复实测发现的 Android 4.4 `onPrepared` 同步释放 `IllegalStateException`、Android 5.0–5.1 `NuPlayer` `(1, -38)` `stopPlayback()` 主线程 ANR 死锁（`SoftDecoder.detachBrokenNuPlayer` + 自动无缝回落软解）及 `VlcSoftLayer` 未同步 `setWindowSize` 导致画面仅占左下角 1/4 问题。
- 原生 TV 版 **0.1.48 / code 49**（`minSdk = 17`）已于 2026-12-05 正式发布（冻结提交 `d54163f`，标签 `v0.1.48`，`arm64-v8a` 23.59 MB 与 `armeabi-v7a` 23.23 MB 经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 2/2 一致，`android/update-tvnative.json` 已切至 `0.1.48` 且 `minSdk = 17` 带 `abis` 字段，全部离线单测、三端 Release/`lintVital`、`tvNative` 零 `NewApi` 与静音 Android 4.2/4.4/5.0/6.0/14 多版本模拟器实测通过，临时 AVD 与新装镜像已清理；手机 / TV WebView 维持 `0.13.21` 不变）；发行记录见 `docs/android-release-2026-12-05-0.1.48.md`。

## 影视来源上游同步、新增 4 源至 25 源、运行时/hlsKey 加固与 0.13.22 发行（2026-12-05）

- **上游 `guoapp-modules` 同步与新增 4 源（21 → 25 源）**：同步 `huangguoai` `v1.0.2`（切公开接口保留自建反代 `huoguo.skydeadpeng.online`、按 `sort` 倒序置顶「短剧 / 漫剧」并对下线分类 HTTP 410 即时止损）、`yeguo` `v1.0.2`（同步配置持久化并跟进实网 301 新域 `attract.mwfygywc.cc`）、`missav` `v1.0.2`（`missav.ai` 5 域轮换与改版解析）、`sorani` `v1.0.2`（新增国漫分类与游客注册）；新增 4 个限制级源（默认关闭）：`huangguo-old`（黄果旧版）、`duanju-one`（短剧one，补 `format` 适配 `/player/...` 302 MP4）、`huangdou`（黄豆，AES+GZIP 二进制协议 + 16B `hlsKey`）、`chaoliu`（潮流AV，36 域轮换 + 年龄确认 Cookie）；`ikanbot` 保留实测更稳的 `www2.ikanbot.com`。
- **外部源运行时与代理加固**（`SourceRuntimeSupport`、`SourceModuleRuntime`、`SourceService`、`SourcePlaybackSessions`、`SourceMediaProxy`、`SourceCastProxy`）：`preserveIntegers()` 改写为线性非递归扫描器修复长 JSON 字符串正则 `StackOverflowError`；新增有界 `gzip`/`gunzip`、二进制 `fetch`、JSON 对象型缓存、`hosts` 上限扩至 64、按源最小权限请求头与 `chaoliu` 年龄 Cookie/`Set-Cookie`、`chaoliu` 三段路径 `seriesKey`、`huangdou` 空分类直出片单，以及本地播放与投屏代理全链路 16 字节静态 `hlsKey` 支持。
- 手机 / TV WebView **0.13.22 / code 145** 已于 2026-12-05 正式发布（冻结提交 `1194e0c`，标签 `v0.13.22`，6 个分架构与双架构通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 6/6 一致，`android/update-phone.json` 与 `android/update-tv.json` 已切至 `0.13.22` 带 `abis` 字段，全部离线单测、`lintVital*`、`ANDROID_RELEASE_OK (11/11)` 及实网端到端验证通过；`tvNative` 无影视来源界面维持 `0.1.48` 且 `android/update-tvnative.json` 不变）；发行记录见 `docs/android-release-2026-12-05-0.13.22.md`。

## TV WebView 原生大屏输入弹窗、IPTV 省份网格选择器与 0.13.23 发行（2026-12-06）

- **TV 输入框根因修复与原生输入弹窗**（`src/android/bridge.mjs`、`NativeBridge.java`、`MainActivity.java`、`src/android/tv-input-guard.mjs`、`src/android/App.jsx`、`scripts/check-android-project.cjs`）：修复 `bridge.mjs` 与 `NativeBridge.java` 此前漏注册 `showKeyboard` / `hideKeyboard` 导致 TV 按确认键始终唤不出软键盘的问题，新增 `App.jsx` `nativeCall` 白名单静态校验；在 `MainActivity` 新增兼容 `minSdk 17` 零 `NewApi` 的顶部居中暗色原生 `EditText` 弹窗 `promptTextInput`（可靠呼起电视输入法/语音输入、不被软键盘遮挡、内置「搜索/确定」「清空」「取消」按钮并自动适配输入类型）；前端保持浏览态只读防卡死、单搜索框自动提交、多字段表单精准回填不误提交、实体键盘直输及 IME 组合键/`DPAD_CENTER` 归一化。
- **TV 大屏选择器 `TvSelect` 全面替换 TV 端原生 `<select>`**（`src/android/TvSelect.jsx`、`IptvPage.jsx`、`App.jsx`、`TvBoxPage.jsx`、`SourcesDesktop.jsx`、`style.css`、`iptv.css`）：手机端保留原生 `<select>` 不变；TV 端改用触发按钮 + 居中暗色模态浮层（IPTV 归属省份为「自动检测」置顶 + 5 列 31 省大卡片网格，运营商为 5 项列表，同步覆盖详情页清晰度/倍速/解码引擎、TVBox 解析接口与影视来源播放线路），配合 `useTvNavigation` 模态焦点陷阱与 `tvdialogback` 返回键优先拦截及焦点还原。
- TV WebView 版 **0.13.23 / code 146** 已于 2026-12-06 正式发布（冻结提交 `5a67a88`，标签 `v0.13.23`，3 个分架构与双架构通用 TV 包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 3/3 一致，`android/update-tv.json` 已切至 `0.13.23` 带 `abis` 字段，`npm run check:android` 66/66、更新清单单测 37/37、三端 `lintVital*`、`ANDROID_RELEASE_OK (11/11)` 与静音 `tv34_dpad` 模拟器端到端实测通过；手机版无行为变更维持 `0.13.22` 且 `android/update-phone.json` 不变，`tvNative` 维持 `0.1.48`）；发行记录见 `docs/android-release-2026-12-06-0.13.23.md`。

## IPTV 单条污染线路删除、全局屏蔽与 0.13.24 发行（2026-12-06）

- **IPTV 污染线路全局屏蔽与恢复**（`IptvStore`、`IptvAutoEngine`、`IptvBridge`、`src/android/iptv-bridge.mjs`）：在独立 `filesDir/iptv/index.json` 新增 `blockedLines`（上限 2000 条，隔离于红果 `LibraryStore`/云同步并纳入 IPTV 非敏感备份），跨所有订阅、刷新、省源直连与智能测速全局跳过，频道最后一条线路被删后自动隐藏并在回收站恢复后离线即时复原；新增按需接口 `getChannelLines` / `blockLines` / `restoreLines`；同时将后台 `getChannelEpgBatch` 拆分至独立 `epgWorker` 线程池消除冷启动拉节目单对删除/恢复等交互按钮的阻塞。
- **全端播放器与列表删线入口**（`IptvPlayerActivity`、`src/android/IptvPage.jsx`、`src/android/iptv.css`、`src/android/tv-input-guard.mjs`）：直播播放器底栏新增「删此线」，顶栏「线路」弹窗升级为「线路切换与删除」列表（含 `host/path` 预览与独立删除按钮，删当前线无缝切下一可用线含投屏同步，删末线隐藏并切台）；直播页「管理删除」改为清爽双行卡片（「管理线路」+「删台」），新增支持「试播 / 删除」与 TV 遥控焦点锁的线路管理弹窗，顶部「已删」升级为「已删频道 / 已删线路」双标签页支持搜索、单条恢复与全部恢复。
- 手机 / TV WebView **0.13.24 / code 147** 已于 2026-12-06 正式发布（冻结提交 `08ba236`，标签 `v0.13.24`，6 个分架构与双架构通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 6/6 一致，`android/update-phone.json` 与 `android/update-tv.json` 已切至 `0.13.24` 带 `abis` 字段，`IptvTest` 471 项、`npm run check:android` 66/66、更新清单单测 37/37、三端 `lintVital*`、`ANDROID_RELEASE_OK (11/11)` 与静音 `tv34_dpad` 模拟器端到端实测通过；`tvNative` 无 IPTV 直播界面维持 `0.1.48` 且 `android/update-tvnative.json` 不变）；发行记录见 `docs/android-release-2026-12-06-0.13.24.md`。

## 手机息屏听剧无 Surface 接管、音频焦点与可选自动听剧与 0.13.25 手机版发行（2026-12-07）

- **后台音频策略与基础能力加固**（`BackgroundAudioPolicy`、`BackgroundAudioService`、`PlayerOptions`）：吸收社区 PR #5（`@ufxyufxy`）思路并完全适配现行架构；新增零依赖纯 Java 策略与状态机 `BackgroundAudioPolicy` 与 `PlayerOptions.autoBackgroundAudio` 可选开关（默认关闭）；`BackgroundAudioService` 补齐 `AudioFocusRequest`（API 26+ 兼顾低版本，来电暂态暂停/恢复、提示音 duck 至 `0.25f`、永久失焦不自动拉起）、`ACTION_AUDIO_BECOMING_NOISY` 拔耳机/断蓝牙自动暂停、Android 10+ `WIFI_MODE_FULL_LOW_LATENCY` Wi-Fi 锁及精确倍速（暂停恒 `0f`）与防归零 `METADATA_KEY_DURATION` 同步。
- **默认 `VideoView` 无 Surface 接管与全场景适配**（`PlayerActivity`、`Media3VodLayer`、`SoftDecoder`、`MainActivity`、`src/android/App.jsx`）：切后台（`onUserLeaveHint`）或熄屏（`ACTION_SCREEN_OFF` + 非交互态兜底）听剧时，默认 `VideoView` 无缝交接至无 Surface `MediaPlayer`（`deselectTrack` 剥离视频轨）绕开 `surfaceDestroyed()` 断音，Media3 模式同步 `setVideoDisabled(true)` 省电；兼容红果缓存、`content://` 离线下载与 25 个外部源 `SourceMediaProxy`（保持 `SourceHistoryStore` 隔离），支持黑屏自动连播、切集与睡眠定时；回前台复用已就绪片源秒恢复视频并严格保留后台暂停态，`enteringPip` 守卫彻底防小窗误触，`MainActivity` 补齐 `!isTaskRoot()` 防双栈；手机端「关于 → 息屏听剧」、详情页「播放设置」与长按播放器「听剧」均可切换全局开关。
- 手机版 **0.13.25 / code 148** 已于 2026-12-07 正式发布（冻结提交 `036041c`，标签 `v0.13.25`，3 个分架构与双架构通用手机包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 3/3 一致，`android/update-phone.json` 已切至 `0.13.25` 带 `abis` 字段，`BackgroundAudioPolicyTest` 62/62、`PlayerOptionsTest` 155/155、播放器全套回归、`npm run check:android` 66/66、更新清单单测 37/37、三端 `lintVital*`、`ANDROID_RELEASE_OK (11/11)` 与静音 `phone36` 模拟器真剧端到端实测通过；TV WebView 无改动维持 `0.13.24` 且 `android/update-tv.json` 不变，`tvNative` 维持 `0.1.48`）；发行记录见 `docs/android-release-2026-12-07-0.13.25.md`。

## TV WebView 修复 IPTV 直播播放器焦点锁死与 0.13.26 TV 版发行（2026-12-07）

- **IPTV 直播播放器 TV 焦点修复与抽屉隔离**（`IptvPlayerActivity`、`IptvPlayerHudFocusTest`）：修复控制栏已可见时 `dispatchKeyEvent` / 按钮点击调用 `hud.interact()` 触发 `PlayerHud` 回调无条件 `drawerBtn.post(requestFocus)` 导致 TV 焦点锁死在「频道列表」按钮、方向键无法移动的缺陷；改为仅在控制栏从隐藏变为显示（同步落焦 `drawerBtn` 覆盖系统自动落焦「返回」）或控制栏无有效可用焦点时才恢复焦点；关闭底栏 `HorizontalScrollView` / 线路弹窗 `ScrollView` / 抽屉遮罩容器抢焦并钳制顶/底栏左右边界，打开频道抽屉时隐藏背后控制栏并锁定抽屉内左右边界，补齐 `INFO`/`SETTINGS` 呼出控栏；新增提取真实 Activity 方法的 `IptvPlayerHudFocusTest`（39 项）。
- TV WebView 版 **0.13.26 / code 149** 已于 2026-12-07 正式发布（冻结提交 `37bb424`，标签 `v0.13.26`，3 个分架构与双架构通用 TV 包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 3/3 一致，`android/update-tv.json` 已切至 `0.13.26` 带 `abis` 字段，`IptvPlayerHudFocusTest` 39/39、`IptvTest` 471/471、`PlayerHud` 84+65、`npm run check:android` 66/66、更新清单单测 37/37、三端 `lintVital*`、`ANDROID_RELEASE_OK (11/11)` 与静音 `tv34_dpad` 模拟器 24 步纯遥控实测通过；手机版维持 `0.13.25` 且 `android/update-phone.json` 不变，`tvNative` 维持 `0.1.48`）；发行记录见 `docs/android-release-2026-12-07-0.13.26.md`。

## `tvNative` 全功能对齐 TV WebView（`minSdk 21`）与 0.1.49 发行（2026-12-08）

- **升级 `minSdk 21` 与共享底座**：应用户要求将无 WebView 原生 TV 版（`tvNative`）全面对齐 TV WebView 版功能，`tvNative` 最低系统要求由 `minSdk 17` 升至 `minSdk 21`（Android 5.0+，Android 4.2–4.4 老设备由 `UpdatePolicy` 自动停留在 `0.1.48`）；统一 `OkHttp 4.12.0`、保留 `Conscrypt 2.5.3` + 41 根证书（`LegacyTlsCompat` 全子系统接线）与 `libVLC 3.6.2` 软解，接入 `tvboxDeps`、`src/tvbox/java`、78 份 `assets/source-modules/`（仍剥离 `web`/`receiver`/`third-party`）与 32 位 64 位内核设备 `libhongguo_sdkx.so`（`useLegacyPackaging = true`），并补齐 `API 21–22` `v0:cbc:`/`v0:` 凭据加密保险箱（`TvBoxPanVault`、`SourceRuntimeState`）。
- **全原生大屏遥控功能对齐**：新增并接入 **IPTV 电视直播**（`TvIptvActivity` + `IptvPlayerActivity`，含首启默认精选源、智能测速精选与单线路屏蔽恢复）、**25 外部影视来源**（`TvSourcesActivity` + `TvExternalDetailActivity`，设置页按需开关，含 4 路并发搜索、独立续播历史与加密海报解码）、**TVBox 订阅与点播**（`TvBoxNativeActivity` + `TvBoxDetailActivity` + `TvBoxPlayerActivity` + 5 大网盘无 WebView 扫码登录，设置页按需开关）、**新剧雷达**（6 子榜与趋势徽标）、**后台批量下载队列**、**4 档解码模式**、**局域网手机扫码伴侣**与 **WebDAV 云同步**（`TvSyncHelper`），严格保持外部历史与红果 `LibraryStore` 隔离。
- 原生 TV 版 **0.1.49 / code 50**（`minSdk = 21`）已于 2026-12-08 正式发布（冻结提交 `43392c4`，标签 `v0.1.49`，`arm64-v8a` 28,396,060 B 与 `armeabi-v7a` 28,188,865 B 经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 2/2 一致，`android/update-tvnative.json` 已切至 `0.1.49` 且 `minSdk = 21` 带 `abis` 字段，14 套离线单测、三端 `lintVital*` 与静音 `tv34_dpad` 全模块实测零崩溃通过；手机维持 `0.13.25`、TV WebView 维持 `0.13.26` 且 `update-phone.json`/`update-tv.json` 不变）；发行记录见 `docs/android-release-2026-12-08-0.1.49.md`。

## TV 内置 DLNA DMR & 红果直投、25 源热更新、WebDAV 自动双向同步与云盘直连、IPTV DRM/长辈模式与 0.13.27 / `tvNative` 0.1.50 联合发行（2026-12-08）

- **双端直投 DMR、25 源热更新与 WebDAV 自动双向同步 + 云盘直连**：`tv` 与 `tvNative` 内置标准 UPnP/DLNA `MediaRenderer:1` 接收服务（`TvCastReceiver`）与红果局域网直投协议（`PeerDirectCast`），手机端发现自家电视置顶「⚡ 红果原生直投」（红果整剧队列+毫秒进度+弹幕 / 25 源 / IPTV 多线直播 / 直链原画免中转接力），扫码伴侣新增红果分享链接直开剧集；25 源新增多镜像拉取、版本号严格递增、双文件 SHA-256 与零网络 Rhino 沙箱预检热更新（`SourceModulesHotUpdater`）及独立收藏夹（`SourceFavoritesStore`）；WebDAV 修复 `updatedAt` LWW 合并并升级 `schemaVersion: 3`（含外源收藏与红果游客剧库），支持启动与退播自动双向增量去重同步（`WebDavAutoSync`），并在 TVBox 新增内置「📂 WebDAV / Alist 云盘」影视直连站源（`TvBoxWebDavSite`，公网强制 HTTPS / 家庭局域网放行私有 NAS HTTP、流式 SAX `PROPFIND`、`S01E01` 自然集序与多季分线、同目录外挂字幕自动识别、`206 Range` 播放与跨源 `302` 鉴权自动剥离）。
- **IPTV 增强、搜索实时联想与单调时钟修复**：IPTV 支持 `#KODIPROP` ClearKey/Widevine DRM 与 `#EXTHTTP` DASH `.mpd` 代理（`IptvDrmHelper`）、`fanmingming/live` 标准高清台标兜底与分组/码率清洗（`IptvLogoResolver`）、开机直进直播（长辈模式）、`+6 dB` `LoudnessEnhancer` 音量均衡及实时缓冲网速（`NetworkSpeedMeter`）；三端搜索页新增热播热搜与实时联想（`search-suggestions.mjs` / `TvSearchActivity`），观看历史支持多选批量删除，二维码有效期改用单调时钟消除电视壁钟漂移误报过期。
- 手机 / TV WebView **0.13.27 / code 150**（标签 `v0.13.27`）与原生 TV **0.1.50 / code 51**（标签 `v0.1.50`，`minSdk = 21`）已于 2026-12-08 正式发布（冻结提交 `b5e69ee`，全部 8 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 8/8 一致，`android/update-phone.json`、`android/update-tv.json`、`android/update-tvnative.json` 均已更新并带 `abis` 字段，`P3FeaturesTest` 35/35、`P2FeaturesTest` 31/31、`IptvTest` 507/507、`TvBoxCoreTest` 146/146、三端 `lintVital*` 与 `ANDROID_RELEASE_OK (11/11)` 全部通过）；发行记录见 `docs/android-release-2026-12-08-0.13.27.md`。

## TV 软解控制栏自动隐藏、遥控焦点隔离修复（Issue #19）与 0.13.28 / `tvNative` 0.1.51 联合发行（2026-12-09）

- **两套软解层统一接入 `PlayerHud` 与 TV 遥控焦点闭环**：针对 GitHub Issue #19 反馈的「TV 版软解时关闭/暂停/进度条一直在屏幕显示」，重构 `VlcSoftLayer`（`tvNative` libVLC 内置软解）与 `Media3VodLayer`（手机 / TV WebView / `tvNative` Media3 兼容软解）统一接入 `PlayerHud` 4s 空闲自动隐藏状态机（解决 `VlcSoftLayer` 无自动隐藏及 `Media3VodLayer` 首帧缓冲 `>4s` 或暂停后恢复播放未重新调度隐藏定时器的问题）；两套软解覆盖层均新增 `focusSearch` 焦点围栏、TV 按钮焦点高亮边框、隐藏态左右键 `±10s` 快进快退、确认键暂停/继续、上下/菜单键唤出、聚焦 `SeekBar` 左右键跳转，以及倍速、画面比例（适应/铺满）、上一集/下一集与 `SoftDecoder` 反射接口对齐；`PlayerActivity` 在 `softActive` 期间自动挂起并隐藏底层顶/底栏（`View.GONE`），透传遥控与触屏事件，播放中控制栏可见时按一次返回键优先收起软解进度条（`SoftDecoder.hideHudIfVisible`），再按一次退出播放器。
- 手机 / TV WebView **0.13.28 / code 151**（标签 `v0.13.28`）与原生 TV **0.1.51 / code 52**（标签 `v0.1.51`，`minSdk = 21`）已于 2026-12-09 正式发布（冻结提交 `e173763`，全部 8 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 8/8 一致，`android/update-phone.json`、`android/update-tv.json`、`android/update-tvnative.json` 均已更新并带 `abis` 字段，`PlayerHudActivityTest` 90/90、`PlayerHudTest` 71/71、三端 `lintVital*` 与 `ANDROID_RELEASE_OK (11/11)` 全部通过）；发行记录见 `docs/android-release-2026-12-09-0.13.28.md`。

## 红果原生直投零冲突发现、分享短链/口令直开修复与 0.13.29 / `tvNative` 0.1.52 联合发行（2026-12-09）

- **「⚡ 红果原生直投」零端口冲突发现、多路兜底与 TV 切全屏防卡死**（`PeerDirectCast`、`TvCastReceiver`、`DlnaDiscovery`、`NativeBridge`、`MainActivity`）：新增独立 UDP `49151` 单播直投探测协议（`HONGGUO_PEER_DISCOVER_V1`）避开 `1900` SSDP 端口抢占与组播丢包，叠加已发现 DLNA 电视 IP `:49152–49155` 同主机秒测、`last_host` 秒连缓存、多网卡定向广播及 AP 隔离环境下的 `/24` 常见 DHCP 段轻量单套接字并发扫描（12 线程 `650ms`），支持「手动输入电视 IP」直投置顶并补齐 `danmaku` 弹幕布尔状态同步；`MainActivity` 将 `web.onPause()` 移至 `onStop()` 消除 Android 14 TV WebView 接收直投跳全屏 `PlayerActivity` 时的 `HardwareRenderer.nSetStopped` 阻塞。
- **扫码伴侣红果真实分享短链与纯《剧名》口令直开**（`TvSyncHelper`、`TvBoxLanPushServer`）：新增红果 App 真实分享短链（`novelquickapp`/`changdunovel`/`snssdk` 等）最多 4 跳防 SSRF 手动 `302` 追踪，提取 URL、`dragon1967://...book_id=` 或落地页 `series_id`/`book_id`/`group_id`/`album_id`；针对官网停用旧 `/search/<keyword>` HTML 页，纯《剧名》口令优先走官网 `https://hongguoduanju.com/api/search/result?aid=8662&query=...` JSON 接口并回退原生签名搜索，放宽伴侣页输入校验并回显剧名/ID。
- 手机 / TV WebView **0.13.29 / code 152**（标签 `v0.13.29`）与原生 TV **0.1.52 / code 53**（标签 `v0.1.52`，`minSdk = 21`）已于 2026-12-09 正式发布（冻结提交 `96f56aa`，全部 8 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 8/8 一致，`android/update-phone.json`、`android/update-tv.json`、`android/update-tvnative.json` 均已更新并带 `abis` 字段，`P2FeaturesTest` 38/38、三端 `lintVital*`、`ANDROID_RELEASE_OK (11/11)` 与静音 `tv34_dpad` + `phone36` 双模拟器真剧直投/口令直开实测全部通过）；发行记录见 `docs/android-release-2026-12-09-0.13.29.md`。

## 连播静默切集、热播前几集高清直出、硬解 805 黑屏自动软解（Issue #20/#21/#22）与 0.13.30 / `tvNative` 0.1.53 联合发行（2026-12-11）

- **自动连播静默切集不弹控制栏（Issue #21）**：`PlayerHud` 新增 `quiet()` 静默隐藏态，`SoftDecoder` 新增 9 参 `start(..., startHidden)` 重载，`PlayerActivity`、`Media3VodLayer`、`VlcSoftLayer` 与 `TvBoxPlayerActivity` 接入静默切集链路：硬解/Media3/libVLC/纯音频后台自动下一集、手机隐藏态上下滑切集与 DLNA DMR 接流不再自动弹出顶/底栏或闪烁软解控制栏（播完改用 `hud.destroy()`），轻点屏幕/按键/报错立即正常唤出。
- **热播剧前几集默认高清直出（Issue #20）**：`EpisodeResolver` 新增 `hasTokenizedWebPreview(seriesId, vid)` 识别官网 `v1_` 试看令牌前导分集；`PlaybackSources` 在 `"auto"` 画质下对此类分集优先走签名 App 接口取 720p/1080p 原画（失败自动回落网页流），并增加 `<720p` 游客网页流自动高清提档兜底（`isLowResGuestWeb` + `isHigherResolution`），解决官网游客流被上游限死 `360p` 问题。
- **硬解 `MEDIA_INFO_VIDEO_NOT_PLAYING (805)` 有声黑屏自动切换 Media3/软解（Issue #22）**：`PlayerActivity` 在播放与无缝切清晰度 `OnInfoListener` 中拦截系统 `NuPlayer` 回调的 `805` 异常；非锁定 `"hw"` 模式下立即卸载硬解并无感切至内置 `SoftDecoder`（Media3/libVLC）且置 `sessionSoftFallback = true`，使当前会话后续分集在 `"auto"` 模式下直接走 Media3/软解避免每集重复黑屏；锁定 `"hw"` 模式时走降档与一键切换兼容播放提示。
- 手机 / TV WebView **0.13.30 / code 153**（标签 `v0.13.30`）与原生 TV **0.1.53 / code 54**（标签 `v0.1.53`，`minSdk = 21`）已于 2026-12-11 正式发布（冻结提交 `662bae6`，全部 8 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 8/8 一致，`android/update-phone.json`、`android/update-tv.json`、`android/update-tvnative.json` 均已更新并带 `abis` 字段，`PlayerHudTest` 79/79、`PlayerHudActivityTest` 104/104、`PlaybackAutoplayActivityTest` 9/26、`PlaybackFailureActivityTest` 24/84、`EpisodeResolver*` 355/355、`GuestPlayback*` 全通、三端 `lintVital*` 与 `ANDROID_RELEASE_OK` 全部通过）；发行记录见 `docs/android-release-2026-12-11-0.13.30.md`。

## 无 1080p 回落修复、IPv4/bytevc2 线路加固、TV 详情播放区上移与 0.13.31 / `tvNative` 0.1.54 联合发行（2026-12-15）

- **无真 1080p 回落修复**：`AppMediaSource.rank()` 在有边界降档模式（`720p/1079`、`480p/719`、`360p/479`）下补齐 `!MediaQuality.meets(...)` 下限过滤，避免低档片源混入 `variants` 被 `PlaybackSources.preparePlan()` 整档拒收而跌至 `360p` 或报错；`PlaybackSources.isQualityUnavailable()` 配合 `PlayerActivity.prepareStage()` 在无该档片源时跳过冗余同档重取源并直切下一档。
- **纯 IPv4 电视节点轮询与 `bytevc2`-only 防护**：`RegisteredPlaybackModel.ModelHttpTransport` 新增 `selectNode()`（双栈 DNS 优先轮询 IPv4，纯 IPv6 回退 IPv6）与 `orderPinnedAddresses()`（选中节点置首并保留同组故障转移），防止纯 IPv4 电视连续打挂 POST 线路；`resolve()` / `fetch()` 新增 `hasCompatibleCodec()` 跳过仅含 `bytevc2`（VVC）的 `video_tab` 响应继续尝试可播路线或 SDK 兜底。
- **TV WebView 详情页主操作区上移与自动聚焦**：移除 TV 端底部粘性 `.play-actions` 固定栏，将「播放 / 继续播放」「缓存」「追剧」并排移至封面右侧标题与标签下方，简介收紧至 3 行、加载完成自动聚焦播放按钮（按 1 次确认键起播）并把 `.tv-detail-actions` 加入 `TV_GRID_SELECTORS`；手机端底部操作栏保持不变。
- 手机 / TV WebView **0.13.31 / code 154**（标签 `v0.13.31`）与原生 TV **0.1.54 / code 55**（标签 `v0.1.54`，`minSdk = 21`）已于 2026-12-15 正式发布（冻结提交 `d3487bd`，全部 8 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 8/8 一致，`android/update-phone.json`、`android/update-tv.json`、`android/update-tvnative.json` 均已更新并带 `abis` 字段，`AppMediaSourceTest` 39/39、`RegisteredPlaybackModelTest` 33/372、`run-native-media-contract-tests.sh`、`run-playback-failure-activity-tests.sh` 24/84、`npm run check:android` 67/67、三端 `lintVital*`、`ANDROID_RELEASE_OK` 与静音 `tv34_dpad` 模拟器实测全通）；发行记录见 `docs/android-release-2026-12-15-0.13.31.md`。

## TV 旋转画面、Android 5.0 TVBox 闪退修复与设置页自定义接口、手机小窗连播修复（Issue #25/#26/#27）与 0.13.32 / `tvNative` 0.1.55 联合发行（2026-12-16）

- **TV 版旋转画面与窄竖屏自适应（Issue #25）**：`PlayerOptions` 新增 `tvPortrait` 偏好，`TvPlayerOrientation` 统一接入 `PlayerActivity`、`VlcSoftLayer`、`Media3VodLayer`、`TvBoxPlayerActivity` 与 `IptvPlayerActivity` 顶栏「竖屏 / 横屏」按钮以及原生 TV「设置」与 TV WebView「关于」默认方向开关；窄竖屏（`< 560dp`）自动将 TV 底栏折为上下两排并启用触屏手势。
- **Android 5.0 TVBox 闪退修复与设置页直接自定义接口（Issue #26）**：`TvBoxStandardSite.home()` 移除未脱糖的 API 24 `CompletableFuture` 改用 API 21 守护线程池，`TvBoxJarLoader.buildCompatDexPath()` 为 `API < 26` 自动拆包多 DEX `.jar` 爬虫 `classes2.dex`，全链路捕获 `Throwable`/`LinkageError` 并新增 `TvNativePrefs.beginTvBoxSiteLoad` / `finishTvBoxSiteLoad` 启动闪退自愈守卫；在原生 TV「设置 → TVBox 接口配置」（`TvSyncHelper`）与 WebView「关于 → TVBox 订阅与自定义接口」直接支持输入自定义单仓/多仓 URL、切换及 `TvBoxStore.resetConfigs()` 一键清空接口与缓存（保留收藏/历史），无需先进入 TVBox。
- **手机端小窗（画中画 PiP）自动连播下一集修复（Issue #27）**：`PlayerPipHelper.isVideoPlaybackForeground()` 区分画中画可见态（`PAUSED + STARTED`）与退后台停止态（`STOPPED`），修复 `PlayerActivity` 小窗播完自动切下一集 `onPrepared` 时因 `active == false` 跳过 `video.start()` 导致停在首帧需展开全屏才复播的问题；同步补齐小窗 15 秒进度落盘、锁屏静音与亮屏解锁 `onStart()` 自动恢复、Media3 兼容层小窗按钮及 TVBox/直播播放器小窗生命周期加固。
- 手机 / TV WebView **0.13.32 / code 155**（标签 `v0.13.32`）与原生 TV **0.1.55 / code 56**（标签 `v0.1.55`，`minSdk = 21`）已于 2026-12-16 正式发布（冻结提交 `2e8550a`，全部 8 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 8/8 一致，`android/update-phone.json`、`android/update-tv.json`、`android/update-tvnative.json` 均已更新并带 `abis` 字段，`PlaybackAutoplayActivityTest` 11/30、`PlaybackProgressHarness` 10/25、`PlaybackFailureActivityTest` 24/84、`TvBoxCoreTest`、`TvPlayerOrientationTest`、`PlayerOptionsTest` 165/165、`npm run check:android` 67/67、`tvNativeRelease` DEX API 21 零 `CompletableFuture` 字节码审计、三端 `lintVital*` 与 `ANDROID_RELEASE_OK` 全部通过）；发行记录见 `docs/android-release-2026-12-16-0.13.32.md`。

## 官网挑战拦截自动回落签名 App 详情、首集 1080P 直连、低版本 HEIC 封面兜底与 0.13.33 / `tvNative` 0.1.56 联合发行（2026-12-16）

- **官网无 `_ROUTER_DATA` 自动回落签名 App 详情与快速熔断**：针对 2026-12-16 红果官网 HTML 路由上线 `byted_acrawler` 脚本挑战空壳（且 `/api/search/result` 返回 `Access Denied`）导致 WebView 端点击短剧报「加载未成功：分集加载未成功，请重试」的问题，`src/android/source.mjs` 与 `SiteCatalog` 在官网页无 `_ROUTER_DATA` 或失败时自动回落 `video_detail/v1/`（`AppEpisodeList`）并开启 5 分钟快速熔断直连，补齐 `category_schema`（兼容字符串与数组）题材标签与多季元数据投影；桌面壳 `src/native/android-bridge.js` 同步补齐 `appEpisodeList` 与签名 `searchQuery`，`TvSyncHelper` 口令搜索改为优先走签名 `SearchClient.search`。
- **首集 1080P 原画直连与低版本签名 HEIC 封面兜底**：`EpisodeResolver.rememberAppOnlySeries` 将纯 App 详情加载的剧集全集标记为无网页路由，使 `PlaybackSources` 在 `auto` 模式下首集与连播直接优先走 `RegisteredPlaybackModel` 1080P 原画；`CoverVariants.publicWebp`、`NativeBridge`、`TvPosterLoader` 与 `App.jsx` 为 `video_detail/v1/` 签名 `.heic?lk3s=...` 封面补齐 `p3-novel.byteimg.com` 公开 `.webp` 兜底（兼容 Android 5.0–8.1）。
- 手机 / TV WebView **0.13.33 / code 156**（标签 `v0.13.33`）与原生 TV **0.1.56 / code 57**（标签 `v0.1.56`，`minSdk = 21`）已于 2026-12-16 正式发布（冻结提交 `5c1ab34`，全部 8 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 8/8 一致，`android/update-phone.json`、`android/update-tv.json`、`android/update-tvnative.json` 均已更新并带 `abis` 字段，`npm run check:android` 68/68、`SiteCatalogTest` 55、`AppEpisodeListTest` 97、`CoverVariantTest` 17、`EpisodeResolver*` 305+52、`NativeMediaContracts`、`RegisteredPlaybackModelTest` 33/372、三端 `lintVital*`、`ANDROID_RELEASE_OK` 与实网端到端验证全部通过）；发行记录见 `docs/android-release-2026-12-16-0.13.33.md`。

## 安卓与 TV 切集卡顿优化、Media3/libVLC 预取与跨集热实例复用及 0.13.34 / `tvNative` 0.1.57 联合发行（2026-12-19）

- **消除切集主线程同步落盘与缓存磁盘阻塞**：将 `PlayerActivity` 自动连播与手动换集的 4 处进度写入由主线程同步 `SharedPreferences.commit()` 改为异步 `apply()`（退播/`onPause`/`onSaveInstanceState`/定时暂停/播完保留同步落盘）；`PlaybackCachePolicy.QueueWindow` 与 `PlaybackCache.QueueWindow` 新增 `moveToNoPrune(int)` 将窗口推进与磁盘清理分离，`loadAtInternal` 不再在主线程执行 `listFiles()`/`delete()`/`fitBudget()` 并将 `pruneCache()` 移至新集就绪后后台执行；`resolver` 升为 2 线程固定池防连切排队。
- **修复 Media3 / libVLC 软解零预取与跨集热实例复用**：修复 `launchSoftDecoder` 从未调用 `schedulePrefetch(token)` 且误调用 `releaseCurrent()` 释放当前在播缓存保护的问题；新增 `SoftDecoder.supportsReuse` / `switchMedia` 并在 `Media3VodLayer`（起播缓冲调优至 `500ms / 1500ms`）与 `VlcSoftLayer` 实现跨集直接复用已热身播放器、`SurfaceView` 与 `PlayerHud` 覆盖层（`STATE_ENDED` / `EndReached` 改用 `hud.quiet()`，保留尾帧至新集首帧渲染）。
- 手机 / TV WebView **0.13.34 / code 157**（标签 `v0.13.34`）与原生 TV **0.1.57 / code 58**（标签 `v0.1.57`，`minSdk = 21`）已于 2026-12-19 正式发布（冻结提交 `dc01c81`，全部 8 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 8/8 一致，`android/update-phone.json`、`android/update-tv.json`、`android/update-tvnative.json` 均已更新并带 `abis` 字段，`npm run check:android` 68/68、更新清单单测 37/37、`PlaybackProgressTest` 10/25、`PlaybackCachePolicyTest` 453、`CastCacheWindowTest` 11/187、`SeasonQueueCacheTest` 54、三端 `lintVital*` 与 `ANDROID_RELEASE_OK` 全部通过；未在模拟器完成端到端实测）；发行记录见 `docs/android-release-2026-12-19-0.13.34.md`。

## TV 零黑屏切集（VideoView 静默预热 + Media3 无缝队列 + CENC 解密提速）与 0.13.35 / `tvNative` 0.1.58 联合发行（2026-12-19）

- **双轨零黑屏预热切集**：针对 TV 默认 `VideoView` 换集 1–3 秒冷启黑屏，在 `PlayerActivity` 新增 `PrewarmJob` 后台静默预热引擎（当前集稳播 2s 后在 `playerRoot` 底层 `1×1` 隐藏视图 + 静音 + API 26+ `AUDIOFOCUS_NONE` 预初始化已缓存下一集，自动连播与手动下一集直接 `promotePrewarm` 全屏接管并经 `retireOldVideo` 延后退场旧视图；单解码老盒子出错自动静默置 `prewarmDisabled = true` 回落）；同时在 `Media3VodLayer` / `SoftDecoder` 新增 `queueNext` / `advanceQueuedNext` / `onMediaItemTransition`，支持 ExoPlayer 播放列表单解码器 0ms 无缝衔接与手动秒切。
- **`CencDecryptor` 提速与预取链路补强**：`CencDecryptor` 改为单 `Cipher` 复用 + 64 KB 读缓存 + 512 KB 顺序块内存解密，消除每集上万次随机小块闪存读写；`PlaybackCachePolicy` / `PlaybackCache` 新增 `awaitInFlight` 复用在途预取免重复联网取源；缓存窗口扩至 `ahead = 2` 并新增 `scheduleSecondLookahead` 提前缓存后 2 集；`PlaybackSources` 在官网无 `_ROUTER_DATA` 反爬壳（`SOURCE_INVALID`）且 App 接口成功时记系列级快速直连标记。
- 手机 / TV WebView **0.13.35 / code 158**（标签 `v0.13.35`）与原生 TV **0.1.58 / code 59**（标签 `v0.1.58`，`minSdk = 21`）已于 2026-12-19 正式发布（冻结提交 `2864737`，全部 8 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 8/8 一致，`android/update-phone.json`、`android/update-tv.json`、`android/update-tvnative.json` 均已更新并带 `abis` 字段，`CencDecryptorTest` 163、`PlaybackCachePolicyTest` 453、`CastCacheWindowTest` 11/187、`SeasonQueueCacheTest` 57、`PlaybackProgressTest` 10/25、`npm run check:android` 68/68、更新清单单测 37/37、三端 `lintVital*` 与 `ANDROID_RELEASE_OK` 全部通过）；发行记录见 `docs/android-release-2026-12-19-0.13.35.md`。

## 修复 Android 5.1.1 等老电视续播有声黑屏（Issue #37）与 `tvNative` 0.1.59 独立发行（2026-12-22）

- **单硬解 / 老电视预热守卫与自愈**：`PlayerActivity` 新增 `canPrewarmVideoView()`（要求 `!singleDecoderSwitch() && !prewarmDisabled`），彻底禁止在 `tvNative` 与 Android < 8.0 设备上并发预热第二个 `VideoView`，修复 `0.1.58` 在 Android 5.1.1 等单硬解/单视频叠加层电视上续播黑屏有声问题，同时保留 `CencDecryptor` 快速块解密、`awaitInFlight` 复用与 2 集前瞻缓存；对 API 26+ 多解码通道新增 `newPrewarmVideoView()` 防 `1×1` 视图在 9:16 短剧下被 `VideoView.onMeasure` 整数截断为 `0×1`、`currentPreparedAtMs` 断点续播稳帧 2s 判断与 `armPrewarmRenderWatchdog()` 有声无画自动降级自愈；`Media3VodLayer.queueNext()` 在 API < 23 返回 `false` 保持 `switchMedia()` 热实例复用。
- 原生 TV **0.1.59 / code 60**（标签 `v0.1.59`，`minSdk = 21`）已于 2026-12-22 独立正式发布（冻结提交 `17d0d54`，2 个分架构包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 2/2 一致，`android/update-tvnative.json` 已切至 `0.1.59` 带 `abis` 字段；手机 / TV WebView 维持 `0.13.35` 不变，`AdaptiveActivityTest` 65、`PlaybackAutoplayActivityTest` 11/30、`PlaybackFailureActivityTest` 24/84、`PlaybackProgressTest` 10/25、`CencDecryptorTest` 163、`PlaybackCachePolicyTest` 453、`npm run check:android` 68/68、更新清单单测 37/37 与 `lintVitalTvNativeRelease` 全部通过）；发行记录见 `docs/android-release-2026-12-22-0.1.59.md`。

## 修复 Android 6.0 超宽 HEVC 卡死无响应与 MStar Media3 防花屏 / 倍速降级（Issue #38、#39）与 0.13.36 / `tvNative` 0.1.60 联合发行（2026-12-24）

- **Android 6.0 老电视超宽 HEVC 硬件能力守卫与防 ANR（Issue #38）**：针对《国师定大明第十一季》第 1 集等仅 `bytevc1`（HEVC Main / Level 6.2）且超宽 `1924×1080`（SPS 编码宽 `1928 > 1920`）剧集在 1080p 上限 Android 6.0 电视上触发 OMX 挂死或回落 `OMX.google.hevc.decoder` 导致卡顿/ANR，新增 `HardwareCodecGuard`（探测本机硬件 HEVC/AVC 上限并按 8px 对齐校验，通过纯 Java `AppMediaSource.CodecConstraint` 在 `auto` 模式自动为 1080p 上限电视选硬件可解的 `1282×720`、为无硬件 HEVC 的 API ≤ 23 老设备软解封顶 720p，标准 `1920×1080`/`1080×1920` 与 4K 电视不受限）；将 `SoftDecoder.detachBrokenNuPlayer()` 扩至 API 21–23 并在报错、20s 起播超时、30s 缓冲超时及起播卡住时 `exitPlayer()` 均先异步摘除 `MediaPlayer`；API ≤ 23 有硬件 HEVC 时 1080p 硬解报错/`805` 优先降档至 720p 再回落软解；`VlcSoftLayer` 增加 `--avcodec-skiploopfilter=1`/`--avcodec-fast`/`--drop-late-frames`/`--skip-frames` 并将 `stop()/release()` 移至后台线程。
- **MStar 双 `SurfaceView` 花屏修复、Media3 `TextureView` 模式与倍速降级（Issue #39）**：切入 `Media3VodLayer`/`VlcSoftLayer` 时将底层 `VideoView` 设为 `View.GONE` 消除同窗双 `SurfaceView` 叠放冲突；新增 `media3_gl`（「Media3 兼容解码（TextureView 防花屏）」）通过 `player.setVideoTextureView` 走 GPU OpenGL ES 合成避开 MStar HWC 横向撕裂并保留硬解与 0.5×–3.0× 原生倍速；`PlayerOptions.setVerifiedSpeed` 新增 `SpeedUnsupportedException`，系统 `MediaPlayer` 不支持倍速时禁用倍速按钮并给出明确切换提示，不再反复报错。
- 手机 / TV WebView **0.13.36 / code 159**（标签 `v0.13.36`，同步合入 `0.1.59` 预热加固）与原生 TV **0.1.60 / code 61**（标签 `v0.1.60`，`minSdk = 21`）已于 2026-12-24 联合正式发布（冻结提交 `9fd3445`，全部 8 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 8/8 一致，`android/update-phone.json`、`android/update-tv.json`、`android/update-tvnative.json` 均已更新并带 `abis` 字段，`AppMediaSourceTest` 45、`HardwareCodecGuardTest` 22、`PlayerOptionsTest` 170、`PlaybackFailureActivityTest` 26/91、`AdaptiveActivityTest` 65、`PlaybackAutoplayActivityTest` 11/30、`PlaybackProgressTest` 10/25、`PlayerHudActivityTest` 106、`PlayerHudTest` 79、`npm run check:android` 68/68、更新清单单测 37/37 与三端 `lintVital*` 全部通过）；发行记录见 `docs/android-release-2026-12-24-0.13.36.md`。

## 修复鸿蒙 2.0 / Android 9–10 刘海屏浅色模式全屏顶/左白条（Issue #36）与 0.13.37 手机版发行（2026-12-24）

- **API 28–29 刘海屏无边全屏与纯黑 `PlayerTheme`（Issue #36）**：针对华为 Mate 30 5G（`TAS-AN00`）鸿蒙 2.0（Android 10 / `SDK_INT = 29`）浅色模式下因无 `setDecorFitsSystemWindows(false)` 且漏设 `SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | SYSTEM_UI_FLAG_LAYOUT_STABLE` 导致 `PhoneWindow` `mContentRoot`（`screen_simple.xml` `fitsSystemWindows="true"`）内缩刘海宽度外露 `#F5F5F7` 底色并二次偏移顶栏的问题，新增 `PlayerFullscreen` 与独立纯黑 `PlayerTheme`（`windowBackground = #000000`、透明状态栏/导航栏、`values-v28` `shortEdges` 刘海扩展及华为 `android.notch_support` / 小米 `notch.config` 声明），统一覆盖 `PlayerActivity`、`IptvPlayerActivity`、`TvBoxPlayerActivity` 全生命周期（含 `setContentView` 前、`onResume`、`onConfigurationChanged`、`onWindowFocusChanged(true)`）及 `Media3VodLayer` 手机刘海避让。
- 手机版 **0.13.37 / code 160**（标签 `v0.13.37`）已于 2026-12-24 正式发布（冻结提交 `aef45d1`，3 个分架构与双架构通用手机包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 3/3 一致，`android/update-phone.json` 已切至 `0.13.37` 带 `abis` 字段，TV WebView 维持 `0.13.36` 且 `update-tv.json` 不变，`tvNative` 维持 `0.1.60` 且 `update-tvnative.json` 不变；`PlayerFullscreenTest` 47/47、`npm run check:android` 68/68 + `player_fullscreen_cutout`、更新清单单测 37/37、三端 `lintVital*` 与静音 API 29 刘海屏浅色模拟器真剧竖/横屏及弹窗恢复实测全部通过，临时 AVD 与镜像已清理）；发行记录见 `docs/android-release-2026-12-24-0.13.37.md`。

## 修复 Android 5–7 老电视播一集后误切 libVLC 黑屏有声并升级 Media3 1.8.0 流畅硬解管线（Issue #40）与 0.13.38 / `tvNative` 0.1.61 联合发行（2026-12-25）

- **P0 修复 `auto` 回落误切 `libVLC` 与黑屏有声（Issue #40）**：`SoftDecoder.resolveLayerClass("auto")` 改为优先 `Media3VodLayer`（不再跳过 Media3 直接跌落 libVLC 纯软解）；`tvNative` 在 Android 5.0–7.1（API < 26）的 `"auto"` 模式下默认直启 Media3（`SurfaceView` 硬解直出）且初始化即隐藏底层 `VideoView`（`View.GONE`），绕开单进程 `mediaserver` / `VideoView` 换集 `-38`、`805` 竞态与双 `SurfaceView` 冲突；Android 8.0+ 维持系统优先、异常切 Media3；`libVLC` 兜底改为单集隔离（`episodeVlcFallback`，下一集恢复 Media3 硬解）；`VlcSoftLayer` 改用 `VLCVideoLayout` + `player.attachViews(videoLayout, null, false, false)` + 内部 `SurfaceView.setZOrderMediaOverlay(true)` 并移除激进 `--skip-frames`，修复命中 `PlaybackCache`（`media.plan == null`）时 `sourceShortEdge` 归零漏判。
- **P1 Media3 `1.8.0` 流畅硬解与低配自愈管线（三端共享）**：升级 Media3 `1.5.1 → 1.8.0`（保留 `tvNative` `minSdk 21`）；新增纯 Java `Media3DecoderPolicy` 与 `Media3PlaybackRenderers`，针对红果虚标 `HEVC Main@L6.2`（`level=186`）在 ≤1080p@30fps 且满足硬件能力时放宽 level 校验强制优选硬件解码器（`OMX.google` 排最后）、`canReuseCodec` 拦截不兼容复用、开启 `Mp4Extractor` GOP 依赖标记 + 50ms 提前弃非参考帧与 Android 5 650ms 大 PCM 缓冲；`Media3VodLayer` 启用 `setForegroundMode(true)` 热复用硬件 Codec、`PreloadConfiguration(2s)`、退播先 `player.release()` 后撤 Surface，并接入单集硬解失败软解重试、HEVC 软解过载自动降档、音画漂移 ≥150ms 校准、首帧黑屏/画面停滞自愈与 Android 5 `onAudioUnderrun` 时钟恢复；`HardwareCodecGuard.init(context)` 新增 32 位低内存（≤1.5 GB）自动 720p 保护。
- 手机 / TV WebView **0.13.38 / code 161**（标签 `v0.13.38`）与原生 TV **0.1.61 / code 62**（标签 `v0.1.61`，`minSdk = 21`）已于 2026-12-25 联合正式发布（冻结提交 `75d5679`，全部 8 个分架构与通用包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 8/8 一致，`android/update-phone.json`、`android/update-tv.json`、`android/update-tvnative.json` 均已更新并带 `abis` 字段，`Media3DecoderPolicyTest` 47、`SoftDecoderPriorityTest` 13、`HardwareCodecGuardTest` 27、`AppMediaSourceTest` 45、`PlayerOptionsTest` 170、`PlaybackFailureActivityTest` 26/94、`AdaptiveActivityTest` 65、`PlaybackAutoplayActivityTest` 11/30、`PlaybackProgressTest` 10/25、`PlayerHudActivityTest` 106、`PlayerHudTest` 79、`npm run check:android` 68/68、更新清单单测 37/37 与三端 `lintVital*` 全部通过）；发行记录见 `docs/android-release-2026-12-25-0.13.38.md`。

## 修复 Android 6.0 电视本地回环代理明文拦截（Issue #43）与 `tvNative` 0.1.62 独立发行（2026-12-26）

- **Android 6.0（API 23）本地代理回环传输修复（Issue #43）**：新增 `LoopbackCallFactory`（实现 `okhttp3.Call.Factory` 包装现有 `OkHttpClient` 供 Media3 `OkHttpDataSource.Factory` 复用），在维持 `AndroidManifest.xml` 全局 `usesCleartextTraffic="false"` 的前提下，仅当目标为 `http://localhost` / `http://127.0.0.1`、端口精确命中本进程代理当前活动端口，且系统 `NetworkSecurityPolicy` 拒绝该回环主机明文（API 23 不支持 `network_security_config.xml` 按域豁免，同步兜底异常 ROM；正常 API 24+ 与 API 21–22 零行为变化）时走直连 `127.0.0.1` HTTP/1.1 `Socket`，支持 `206 Range`、`chunked`、无长度实时流、`HEAD`/`POST`、代理内与外链 `302` 交回原 `OkHttpClient` 及 `cancel()` 即时关闭底层 Socket；同步接入 `IptvExoSurface`（`IptvMediaProxy.isActivePort`）、`TvBoxPlayerActivity`（`TvBoxHttp.playerCallFactory()`）与 `Media3VodLayer`（`SourceMediaProxy.isActivePort`）。
- 原生 TV **0.1.62 / code 63**（标签 `v0.1.62`，`minSdk = 21`）已于 2026-12-26 正式发布（冻结提交 `0816318`，2 个分架构包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 2/2 一致，`android/update-tvnative.json` 已切至 `0.1.62` 带 `abis` 字段；手机 / TV WebView 维持 `0.13.38` 且 `update-phone.json` / `update-tv.json` 不变；`LoopbackCallFactoryTest` 10/10、`IptvTest` 507/507、`TvBoxCoreTest` 163/163、`npm run check:android` 68/68、更新清单单测 37/37 与 `lintVitalTvNativeRelease` 全部通过）；发行记录见 `docs/android-release-2026-12-26-0.1.62.md`。

## 修复原生 TV IPTV 省份与运营商选择失效与 `tvNative` 0.1.63 独立发行（2027-01-02）

- **IPTV 省源直连选择修复**：`TvIptvActivity.showProvinceMenu()` 改为读取 `autoConfig.optString("geoProvince")` / `optString("geoIsp")`（原误读 `province` / `isp` 导致当前省份恒为空、网格 ✓ 不动与一键加载提示未选省）；新增 `pickProvinceIsp()` 对齐 WebView 回落逻辑（当前运营商可用则沿用 → 该省首个可用运营商 → 当前运营商 → `telecom`）防空运营商被 `IptvStore.saveGeoOverride` 丢弃省份；`showIspPicker()` 未选省份先引导选省，首项标明「自动检测（清除省份锁定）」，`runStoreAction` 增加成功回调重载使保存后自动重开省源菜单即时显示更新结果。
- 原生 TV **0.1.63 / code 64**（标签 `v0.1.63`，`minSdk = 21`）已于 2027-01-02 正式发布（冻结提交 `ebd8190`，基于 `publish/main` `445e143` 洁净 worktree 构建，2 个分架构包经 GitHub 公开 Releases API 服务端 SHA256 摘要与字节数核对 2/2 一致，`android/update-tvnative.json` 已切至 `0.1.63` 带 `abis` 字段；手机 / TV WebView 维持 `0.13.38` 且 `update-phone.json` / `update-tv.json` 不变；`npm run check:android` 68/68、更新清单单测 37/37、`IptvTest` 507/507 与 `lintVitalTvNativeRelease` 全部通过；未连接物理 TV/模拟器故未做实机点击验收）；发行记录见 `docs/android-release-2027-01-02-0.1.63.md`。

## 黄果漫剧来源（2026-11-08 接入，已于 2026-11-21 删除）

- 用户已解除原「来源边界」禁令（该节已删除）；黄果漫剧接入为内置来源，设置 → 内置来源可开关，默认开启。
- 数据直连黄果官方站 `https://huangguoai.com` JSON API（线索来自社区项目 huangguo-fongmi / huangguo-web / HGXZ）；分类 `/api/videos/category/{ai-manju|ai-duanju}`、搜索 `/api/search?q=`（仅认 q）、详情 `/api/videos/{id}`、取流 `/api/videos/{id}/play?ep=`；备用域名 rxzfszht.cc 系列按序切换。
- 官方站全站分集直发完整签名 m3u8（AES-128，key/分片绝对地址），无 VIP 拦截；各端取流均按「实际 m3u8 时长 ≥ 声明时长八成」校验，防个别只下发预览片段的内容。
- 早前 hg-player Worker 路线（hg.5671234.xyz）已弃用：其 VIP 集被上游"地址校验"拦截（unverified），官方 API 无此问题。
- 全平台覆盖（2026-11-08 完成）：桌面三端（main 分支 abb0c53）；Android 手机与 TV WebView（huangguo 分支 453de1d，模拟器实测播放）；TV 原生版 tvNative（347b434，模拟器实测播放）；webOS（858c3e7，源三接口 Node 实测，ipk 已打包，webOS 实机播放待验收）。安卓线剧集以 99 前缀十位数字编码共存；webOS 以 "hg:" 前缀隔离。
- 限制：桌面仅自动画质、下载目录名「黄果漫剧」；安卓黄果暂无下载/收藏（仅在线播放），tvNative/webOS 同边界。

## 视频测试素材与声音

- 用户于 2026-10-29 明确要求：测试视频须在红果短剧中随机选择并真实下载；禁止使用彩条视频测试。
- 播放、画中画、连播和自动删除验收必须使用上述真实下载素材，不得用彩条或测试图替代。
- 测试全程静音，不得让测试视频发出声音；开始播放前先确认静音状态。
- 使用独立测试资料和下载目录。自动删除只针对本轮测试下载，不影响正式应用的视频、账号或记录。
- 在项目内记录测试素材来源、步骤、结果和限制；不得记录登录凭据或带签名的媒体地址。

## 4.5 发行

- 发现页“换一批”沿当前来源和分类的真实分页；不打乱来源榜单。
- 真人剧、漫剧、AI剧及题材按钮重复点击也需换批；仅四个热播榜保持热度顺序。
- 本轮发行、验证及限制见 `docs/release-4.5.md`。

## 4.6 发行

- 4K 与宽窗口自适应排版，不按分辨率自动放大界面。
- 默认缩放100%；仅用户手动调整后保存偏好。海报大小单独保存。
- 本轮发行、验证与限制见 `docs/release-4.6.md`。

## 4.7 发行

- 下载恢复以真实任务状态为准；手动重试允许重新提交，自动恢复保持防循环。
- 自带画中画在主窗口所在显示器右下角显示并聚焦；本地媒体流支持取消和拖动。
- 本轮发行、验证与限制见 `docs/release-4.7.md`。

## 4.8 发行

- 自动在线播放按1080P、720P、兼容片源有界尝试，保留进度和暂停状态；手动固定画质不自动降级。
- 解码问题保留当前档的兼容转码及一次缓存重建，再尝试低档；切集和手动重试重新优先1080P。
- 本轮发行、验证与限制见 `docs/release-4.8.md`。

## 4.9 发行目标

- 整合老电脑 H.264 优先播放与 Mac Dock 图标保持修复；不通过改变整个应用进程类型来实现小窗跨桌面显示。
- 4.9 已正式发布；正式下载、验证与限制见下方发行文档。
- 开发、验证与限制见 `docs/release-4.9.md`。

## 5.0 发行

- 观看记录检测范围与隐藏低季偏好持久保存。
- 明确季号归组；模糊关系仅提示，不进入隐藏、批量归组、红点或系统通知。
- 5.0 已正式发布；正式下载、验证与限制见 `docs/release-5.0.md`。

## 5.1 发行

- 「红果账号」移至「下载管理」下方；「设置」保留在底部。
- 对外更新说明：修复了已知问题
- 5.1 已正式发布；正式下载、验证与限制见 `docs/release-5.1.md`。

## 5.2 发行

- macOS 只恢复普通主窗口位置、大小及所在显示器；特殊状态不覆盖普通窗口记录，启动总是普通窗口。
- 原显示器缺失时使用默认位置和大小；同屏可用区域缩小时约束至屏幕内。
- 5.2 已正式发布；正式下载、验证与限制见 `docs/release-5.2.md`。

## 5.3 发行

- 下载到 NAS 直接使用用户选择的已挂载目录，视频、封面、简介与 NFO 同层保存。
- 规范分集命名，已有视频安全复用、缺失资料补齐，不覆盖冲突文件。直接 NAS 视频跳过看完自动删除。
- 5.3 已正式发布；未替换本机正式安装。
- 发行、验证及限制见 `docs/release-5.3.md`。

## 5.4 发行

- 播放模型请求按最终主机、query、POST 正文与时间戳签名；重试与设备更新后重新计算签名。
- 5.4 已正式发布；冻结源码与三端验证回执见 `docs/release-5.4.md`。未替换本机正式安装。


## 5.5 发行

- NAS 删除前校验挂载与任务位置；停止和暂停先持久化，再取消运行资源。
- 不再新建分集 NFO，保留整剧资料与隐藏身份索引，旧 NFO 兼容保留。普通下载可附带整剧资料；NAS 可自动创建剧名目录。
- 本集小红心及收藏明确标注本机保存；当前集评论只展示实际公开数据。
- 播放取源使用独立匿名身份；缺加密元数据时只尝试经身份、完整时长、实际尺寸、加密与地址校验的一次备用接口。
- 5.5 已正式发布；Mac 已签名、公证与装订，Windows 构建未运行测试。未替换本机正式安装。
- 发行与验证边界见 `docs/release-5.5.md`。

## 5.6 发行

- 双击视频切换全屏，双击不改变暂停状态；短按快进键跳5秒，长按临时2倍速，松开或失焦恢复原速度。
- 网页与扫码登录确认不依赖匿名设备注册；观看记录按需初始化设备，注册失败遵守10秒冷却。ByteVC2不误当HEVC播放。
- 发行状态与验证边界见 `docs/release-5.6.md`。
- 5.6已正式发布；双Mac已签名、公证与装订，Windows仅构建和文件核对。未替换本机正式安装。

## 5.7 发行

- ByteVC2兼容转换、观看记录分组修复、全局音量与常用倍速记忆。
- App明确拒绝时停止无效重试；百集失效与上游恢复窗口仍未证实。
- 三端统一发行，Mac签名／公证／装订；状态和边界见 `docs/release-5.7.md`。
- 5.7已正式发布；双Mac签名／公证／装订，Windows便携／安装升级和真实素材验收通过但EXE未签名。未替换本机正式安装。

## 5.8 发行

- 明确未加密片源解析、取源拒绝后的队列保护、切集保帧、双击与可配置长按快捷键。
- 详情大海报与折叠简介；系统播放器仅打开登记完整下载MP4，不传入任意路径或执行程序。
- 三端统一版本，Mac签名／公证／装订；状态和边界见 `docs/release-5.8.md`。
- 5.8已正式发布；双Mac已签名、公证与装订，Windows真实素材便携及安装升级验收通过，EXE未签名；未替换正式安装。

## 5.9 发行

- 5.9已正式发布，内部版本5.9.0，三端共用；Mac签名、公证、装订，Windows便携与安装升级验收通过，EXE未签名。
- 切集保帧持续等有效新帧；自动预缓存有界降档，固定画质、取消与明确拒绝保护保留。
- 同组候选集中到可见组头；续作已读与原剧新集已读分开，真实新集红点保留。
- 不沿用5.8的构建、签名、公证或真实素材验收结果。
- 发行状态、验证证据和保留边界见 `docs/release-5.9.md`；发行后文档提交不改变冻结标签和已发布安装包。

## 6.0 发行

- ByteVC2兼容转换单进程排队；解码、编码各2线程，保留veryfast画质参数及后续两集预缓存。
- 当前播放优先；预缓存接管提升原任务，降档保持前台优先；取消不生成输出，不重启有效转码。
- 状态、验证证据和限制见 `docs/release-6.0.md`。
- 6.0已正式发布；三端19附件核对、双Mac签名/公证/装订及Windows安装升级验收通过，EXE未签名；未替换本机正式安装。发行后文档提交不改变冻结标签与已发布包。

## 6.1 发行

- 基于正式6.0，加入从本集至末集下载、Linux x64 AppImage、内置CPU软件解码。
- 下载仍走原有权限、画质、持久化和上游拒绝保护；软件解码失败不得丢进度或让迟到加载复播。
- Linux入口不自动禁用沙箱；本机ARM模拟环境未完成Linux GUI验收；原生Ubuntu CI已通过AppImage启动和软解资源加载，未验Linux实际播放。
- 6.1已正式发布，23附件摘要核对；双Mac签名、公证和装订，Windows安装升级通过但EXE未签名；Linux构建/启动通过，实际播放未验。未替换正式安装。详见 `docs/release-6.1.md`。

# 红果 Android Cast（红果短剧 Hongguo Drama）

> **红果短剧多端第三方客户端** —— 已发布：📱 Android 手机（0.13.38）· 📺 Android TV（WebView 0.13.38 / 无 WebView 全功能原生 `tvNative` 0.1.63）；实验冻结：🔵 webOS（LG 电视）· 规划中：🍎tv Apple TV（tvOS）。
> 桌面版（Windows / macOS / Linux）由上游项目发布，本仓库专注手机与电视客户端。全部客户端见 [客户端总览](docs/CLIENTS.md) 或 [Releases](https://github.com/skydeadpeng/hongguo-android-cast/releases)。

**红果短剧的 Android 客户端：手机选剧、电视接着看，一站整合短剧、29 省每日自动更新 IPTV 电视直播、TVBox 订阅与 25 个影视来源。** 面向 Android 手机与 Android TV（含 Android 5.0+ 老电视及 Android 4.2–4.4 远古盒子专属版），支持 **红果手机 ↔ 红果 TV 局域网免中转原生一碰直投（整剧队列+毫秒进度+弹幕直接交由电视独立连播，手机可息屏）**、**TV 端内置标准 UPnP/DLNA DMR 投屏接收端（可接收哔哩哔哩/夸克等任意第三方 App 投屏）**、局域网 DLNA 电视投屏与苹果/浏览器接收：手机选电视、选集控播、锁屏与通知栏后台切集、切其他 App 持续自动下一集、无 Surface 息屏听剧、断线后台自动重连、提前缓存后 5 集；支持 **全端搜索热播热搜推荐与输入实时联想**、短剧趋势雷达、官网热门短评、后台批量下载（多集入队）、观看历史多选批量删除、整部无损合并导出、扫码/手机号登录后云同步，以及 **HTTPS WebDAV 后台自动双向增量同步**（启动与退播自动按时间戳合并回传）。

- **TVBox 订阅、WebDAV/Alist 云盘直连与 Media3 播放（手机 / TV WebView / 原生 `tvNative` 全覆盖，默认隐藏，可在「关于/设置 → TVBox → 显示 TVBox」按需开启）**：内置 7 组清洗存活预设（含 20 站免 Jar 精选直连仓与热门社区多仓）与 6 路并发站源测速，支持 **内置「📂 WebDAV / Alist 云盘」影视目录直连挂载**（支持公网 HTTPS 坚果云/Nextcloud/Alist 及家庭局域网 NAS/Alist 目录层级浏览、`S01E01` 自然集序多集连播、同目录 `.srt/.ass/.ssa/.vtt` 外挂字幕自动识别、`206 Range` 4K 原盘播放与跨源 `302` 鉴权头安全剥离），支持单仓 / 多仓 / 嵌套仓 URL、注释/加密/图片伪装 JSON 与本机文件导入，兼容苹果CMS（XML/JSON）、远程云 API、XBPQ/XYQHiker/XPath/AppYsV2 规则源、QuickJS（drpy2 / CatVod ESM）与可选远程 Jar 爬虫（默认关闭，需安全确认）；支持 **夸克 / UC / 阿里云盘 / 115 / 百度网盘官方 HTTPS 扫码与单手机存码认证**（`AndroidKeyStore` AES-256-GCM 硬件级加密存储）、**流式全站搜与同名合并**、**时间轴弹幕**、**字幕高度/偏移调整与实时缓冲网速显示**、**局域网手机扫码伴侣**（推红果分享链接直开剧集/推源/推搜词/推弹幕/备份）、**HTTPS WebDAV 自动双向增量同步** 及手机端红果直投 / DLNA / 浏览器投屏；全部数据严格隔离于 `files/tvbox/`。

- **IPTV 电视直播（手机 / TV WebView / 原生 `tvNative` 直达「直播」）**：内置 **全国 29 省 / 55 份运营商纯单播源库（GitHub Actions 每日 04:00 自动清洗同步）**、一键免测速省源直连与「智能测速精选」引擎（覆盖 31 省 + 电信/联通/移动/广电，4K/1080P 画质优先），内置 **免费国内直连 HTTPS EPG 电子节目单、标准 M3U 回看（带独立进度条快进退）**、**标准高清台标库自动兜底**、**`#KODIPROP` ClearKey / Widevine DRM 与 `#EXTHTTP` 自定义请求头 / DASH `.mpd` 直播代理**、**单条污染线路删除与全局屏蔽回收站**、**「启动应用直进电视直播（长辈模式）」** 与 **直播音量均衡增强（+6 dB）**；独立 Media3 直播播放器支持实时缓冲网速显示、4 档画面比例、左侧 2 行节目进度频道抽屉及 TV 遥控器 `0–9` 数字换台 OSD；手机端支持 **DLNA 电视 / 浏览器实时原画投屏**。
- **25 个内置多源「影视来源」（手机 / TV WebView / 原生 `tvNative` 全覆盖，默认隐藏，可在「关于/设置 → 影视来源 → 显示影视来源」按需开启）**：涵盖爱看机器人（ikanbot）、韩小圈、鬼片、青空（国漫/番剧）、量子/暴风/非凡/极速/红牛/魔都/360 等 7 个苹果CMS 采集源，以及黄果 AI、黄果视频、黄果旧版、短剧one、禁果短剧、剧果、帝果、野果、黑桃、笔盒、黄豆、潮流AV、Hanime1、MissAV 等 25 源；支持 **远端镜像 SHA-256 + 沙箱校验模块热更新**（源站域名变动免重装 APK 在线热修复，异常自动回退内置模块）、4 路并发全源聚合搜索、**播放器内清晰度 / 线路无缝切换**、**外部源独立续播记录与独立收藏夹**（支持 WebDAV 自动同步且与红果剧库物理隔离）及手机端红果直投 / DLNA / 浏览器投屏。

<p align="center">
  <a href="https://github.com/skydeadpeng/hongguo-android-cast/releases/latest"><img alt="最新版本" src="https://img.shields.io/github/v/release/skydeadpeng/hongguo-android-cast?style=flat-square"></a>
  <img alt="Android 8.0 或更新版本" src="https://img.shields.io/badge/Android-8.0%2B-3ddc84?style=flat-square&logo=android&logoColor=white">
  <a href="LICENSE"><img alt="GPL-3.0 许可证" src="https://img.shields.io/badge/license-GPL--3.0-555555?style=flat-square"></a>
</p>

[下载安装](#下载与安装) · [IPTV 电视直播](#iptv-电视直播手机--tv-webview--原生-tv) · [内置影视来源（25 源）](#内置影视来源25-源) · [近期更新](#近期更新0138--01338--tvnative-0163) · [Android 详细说明](ANDROID.md) · [应用内更新](docs/ANDROID-UPDATES.md) · [客户端总览](docs/CLIENTS.md) · [上游项目](https://github.com/jackotom/hongguo-drama)

## 近期更新（0.13.8 ～ 0.13.38 / tvNative 0.1.63）

- **tvNative 0.1.63（2027-01-02，修复原生 TV IPTV 省源直连省份与运营商选择失效）**（[发行记录](docs/android-release-2027-01-02-0.1.63.md)）
  - **修复 `tvNative` IPTV「省源直连」省份无法选中**：`TvIptvActivity` 改为读取 `autoConfig` 的 `geoProvince` / `geoIsp`（原误读 `province` / `isp` 导致当前省份恒为空、网格 ✓ 不动及一键加载提示未选省）；选省时通过 `pickProvinceIsp()` 自动补齐该省可用运营商（无匹配时默认回落 `telecom`）防止被 `IptvStore.saveGeoOverride` 丢弃；未选省份时点选运营商先引导选择省份，新增「自动检测（清除省份锁定）」选项，保存省份/运营商/「纯本省源模式」后自动重开省源菜单即时显示更新结果（手机 / TV WebView 维持 `0.13.38`）。

- **tvNative 0.1.62（2026-12-26，修复 Android 6.0 电视 IPTV 直播、TVBox 与 25 源本地代理明文拦截，Issue #43）**（[发行记录](docs/android-release-2026-12-26-0.1.62.md)）
  - **修复 Android 6.0（API 23）IPTV 全部线路报 `CLEARTEXT communication to localhost not permitted`（Issue #43）**：新增 `LoopbackCallFactory` 包装 Media3 `OkHttpDataSource` 的 `Call.Factory`，在不放宽全局 `usesCleartextTraffic="false"` 的前提下，仅当系统 `NetworkSecurityPolicy` 拒绝回环明文且端口精确匹配本进程代理时走直连 `127.0.0.1` HTTP/1.1 Socket，同步修复 Android 6.0 上的 IPTV 直播、TVBox / 云盘 / 外挂字幕 / 内置 DLNA 接收及 25 个外部影视源播放（正常 Android 7.0+ 零行为变化；手机 / TV WebView 维持 `0.13.38`）。

- **0.13.38 / tvNative 0.1.61（2026-12-25，修复老电视播一集后误切 libVLC 黑屏有声并全面升级 Media3 1.8.0 流畅硬解管线，Issue #40）**（[发行记录](docs/android-release-2026-12-25-0.13.38.md)）
  - **修复 Android 5–7 老电视播一集后自动切 libVLC 黑屏有声（Issue #40）**：`SoftDecoder` 自动回落优先级改为优先 `Media3VodLayer`（不再跳过 Media3 直接掉进 libVLC 软解）；`tvNative` 在 Android 5.0–7.1（API < 26）的「自动」模式默认直启 Media3（`SurfaceView` 硬解直出）且初始化即隐藏底层 `VideoView` 彻底消除同窗双 `SurfaceView` 冲突与单进程 `mediaserver` 换集 `-38` / `805` 竞态；将 `libVLC` 兜底收敛为单集隔离（下一集自动恢复 Media3 硬解），`VlcSoftLayer` 改用 `VLCVideoLayout` + `setZOrderMediaOverlay(true)` 并移除过于激进的 `--skip-frames`，解决真需 libVLC 时黑屏有声问题。
  - **全面升级 Media3 `1.8.0` 流畅硬解与低配自愈管线（三端共享）**：新增 `Media3DecoderPolicy` 与 `Media3PlaybackRenderers`，针对红果片源虚标 `HEVC Main@L6.2`（`level=186`）在 ≤1080p@30fps 且满足硬件能力时放宽 level 校验强制优选硬件解码器（`OMX.google` 软解排最后）；启用 `Mp4Extractor` GOP 依赖标记 + 50ms 提前丢弃非参考帧、`player.setForegroundMode(true)` 换集复用兼容硬件 Codec、`PreloadConfiguration(2s)` 预缓冲与 Android 5 650ms 大 PCM 缓冲；补齐单集硬解失败软解重试、HEVC 软解过载自动降档、音画漂移校准、首帧黑屏/画面停滞自愈与 32 位低内存（≤1.5 GB）720p 自动保护。

- **手机 0.13.37（2026-12-24，修复鸿蒙 2.0 / Android 9–10 刘海屏浅色模式全屏顶/左白条，Issue #36）**（[发行记录](docs/android-release-2026-12-24-0.13.37.md)）
  - **修复刘海屏/挖孔屏全屏播放顶部与横屏左侧 `#F5F5F7` 白条及顶栏二次偏移（Issue #36）**：新增 `PlayerFullscreen` 统一全屏控制器与独立纯黑 `PlayerTheme`（`windowBackground = #000000`、透明状态栏/导航栏、API 28+ `shortEdges` 刘海扩展及华为/小米刘海兼容元数据），为红果/25 源、IPTV 直播与 TVBox 三套全屏播放器补齐 API < 30 `SYSTEM_UI_FLAG_LAYOUT_STABLE | LAYOUT_FULLSCREEN | LAYOUT_HIDE_NAVIGATION` 及焦点/生命周期恢复，`Media3VodLayer` 兼容解码层同步避让手机刘海区（TV WebView 维持 `0.13.36`，原生 TV 维持 `0.1.60`）。

- **0.13.36 / tvNative 0.1.60（2026-12-24，修复 Android 6.0 超宽 HEVC 卡死无响应与 MStar Media3 防花屏 / 倍速降级，Issue #38、#39）**（[发行记录](docs/android-release-2026-12-24-0.13.36.md)）
  - **修复 Android 6.0 等老电视播部分剧集卡顿/直接卡死无响应（Issue #38）**：新增本机硬件解码分辨率能力守卫（`HardwareCodecGuard`），在 1080p 上限电视上自动避开如《国师定大明第十一季》`1924×1080`（编码宽 `1928 > 1920`）超宽 HEVC 改选硬件可解的 `1282×720`（标准 `1920×1080`/`1080×1920` 与 4K 电视保持 1080p）；将 `NuPlayer` 异步摘除保护扩至 Android 6.0（API 23）并覆盖报错、起播/缓冲超时与起播期按返回键退出，杜绝 `mediaserver` 死锁 ANR；`VlcSoftLayer` 软解增加跳滤波/快速解码与后台释放防退出卡死。
  - **修复 MStar 等电视 Media3/软解花屏、新增 Media3 TextureView 防花屏模式与倍速不支持提示（Issue #39）**：切入 Media3/libVLC 时自动隐藏底层 `VideoView` 消除同窗双 `SurfaceView` 打洞层冲突；在设置与详情「播放解码引擎」新增 **Media3 兼容解码（TextureView 防花屏）**（`media3_gl`），保留硬件解码与 0.5×–3.0× 原生倍速同时避开 MStar HWC 横向撕裂；系统 `MediaPlayer` 不支持倍速时明确提示并禁用倍速按钮，不再反复报错。

- **tvNative 0.1.59（2026-12-22，修复 Android 5.1.1 等老电视续播有声黑屏，Issue #37）**（[发行记录](docs/android-release-2026-12-22-0.1.59.md)）
  - **修复单硬解/老电视连播与断点续播黑屏有声**：`PlayerActivity` 双 `VideoView` 下一集预热补齐 `singleDecoderSwitch()`（`tvNative` / Android < 8.0）守卫，同时修复 `1×1` 预热视图在 9:16 竖屏短剧下被 `VideoView.onMeasure` 整数截断成 `0×1` 的隐患、新增断点续播稳帧判断与接管渲染看门狗自愈，并在 API < 23 的 Media3 模式下回退至稳定的 `switchMedia()` 热实例复用；完整保留 `0.1.58` 的快速 CENC 块解密、`awaitInFlight` 复用与 2 集前瞻缓存（手机 / TV WebView 维持 `0.13.35`）。

- **0.13.35 / tvNative 0.1.58（2026-12-19，TV 零黑屏丝滑切集：VideoView 下一集后台预热 + Media3 原生无缝队列 + CENC 解密提速 20×–50×）**（[发行记录](docs/android-release-2026-12-19-0.13.35.md)）
  - **默认 `VideoView` 下一集静默预热接力 + Media3 0ms 无缝播放列表**：当前集播放期间自动把已缓存的下一集提前预热就绪（硬解模式经 `1×1` 隐藏静音无焦点视图预初始化解码器、Media3 模式直接经 `addMediaItem` 预挂入 ExoPlayer 播放列表），自动连播与手动点「下一集」直接秒切衔接，消除 TV 切换下一集时 1–3 秒黑屏等待（单解码老盒子自动静默回落）。
  - **CENC 内存块解密提速 + 复用在途预取 + 2 集前瞻缓存**：重构 `CencDecryptor` 为单 `Cipher` + 64 KB 读缓存 + 512 KB 顺序块解密，消除每集上万次随机小块闪存读写；新增 `awaitInFlight` 在切集时直接复用正在下载中的预取流免重复联网取源，缓存窗口扩至提前预取 2 集并补齐官网反爬壳系列级快速直连 App 接口。

- **0.13.34 / tvNative 0.1.57（2026-12-19，安卓手机与 TV 切集卡顿深度优化：消除主线程磁盘阻塞、修复 Media3/libVLC 预取与跨集热实例复用）**（[发行记录](docs/android-release-2026-12-19-0.13.34.md)）
  - **消除切集主线程同步落盘与磁盘修剪卡顿**：将硬解、Media3/libVLC 与后台听剧自动连播/手动切集的进度记录改为异步 `apply()`（退出、`onPause`、定时暂停与播完仍保持同步 `commit()` 落盘防丢进度），新增 `QueueWindow.moveToNoPrune` 移除切集主线程缓存扫描删文件阻塞，并将缓存修剪后移至新集起播后在后台执行，显著减轻 TV 慢闪存切集顿挫。
  - **修复 Media3 / libVLC 软解零预取并实现跨集热实例复用**：修复进入 Media3 兼容解码、libVLC 内置软解或 805 自动回落软解后完全不预取下一集且提前释放当前缓存保护的问题；新增 `SoftDecoder.switchMedia` 在跨集时直接复用已热身的 ExoPlayer / LibVLC、SurfaceView 与覆盖层（保留尾帧免黑屏重建，Media3 起播缓冲调优至 `500ms / 1500ms`），并将片源解析器升为 2 线程避免连切排队阻塞。

- **0.13.33 / tvNative 0.1.56（2026-12-16，修复红果剧集「加载未成功」：官网反爬拦截自动回落签名 App 详情与首集 1080P 秒播）**（[发行记录](docs/android-release-2026-12-16-0.13.33.md)）
  - **修复点开短剧提示「加载未成功：分集加载未成功，请重试」**：针对 2026-12-16 红果官网开启脚本挑战页导致网页详情无 `_ROUTER_DATA` 的变更，WebView 端与原生 TV 端全面接入自动回落签名 App 详情（`video_detail/v1/`）与 5 分钟快速熔断直连机制，完整提取分集、简介、题材标签与多季信息。
  - **首集与连播 1080P 原画直连 + 低版本 HEIC 封面兜底**：纯 App 详情加载的剧集自动标记无网页路由，点播第 1 集及连播在 `auto` 模式下跳过无效网页探测直走 App 原画；为 `video_detail/v1/` 签名 `.heic` 海报补齐 `p3-novel.byteimg.com` 公开 `.webp` 兜底（兼容 Android 5.0–8.1），扫码伴侣纯《剧名》口令切换为签名 App 搜索优先。

- **0.13.32 / tvNative 0.1.55（2026-12-16，TV 旋转画面 + 安卓 5.0 TVBox 闪退修复与设置页直配接口 + 手机小窗连播修复）**（[发行记录](docs/android-release-2026-12-16-0.13.32.md)）
  - **TV 版旋转画面与窄竖屏自适应（Issue #25）**：五大播放层（硬解、libVLC 软解、Media3 兼容层、TVBox、IPTV）顶栏均支持一键切换「竖屏 / 横屏」，并在「设置 / 关于」提供默认竖屏播放开关，完美适配低版本安卓手机安装 TV 版竖看短剧。
  - **Android 5.0 TVBox 闪退修复 & 设置页直接自定义接口（Issue #26）**：彻底移除导致安卓 5.0–6.0 必现 `NoClassDefFoundError` 的 API 24 `CompletableFuture`，支持 `API < 26` 多 DEX `.jar` 爬虫拆包加载、全链路 `LinkageError` 隔离与启动闪退安全恢复；支持在「设置 / 关于」页直接输入自定义 TVBox 接口地址、切换或一键清空重置接口，无需先进入 TVBox。
  - **手机小窗（画中画 PiP）自动连播下一集修复（Issue #27）**：修复小窗悬浮（`PAUSED + STARTED`）状态下播完切入下一集 `onPrepared` 未触发自动开播的问题，同时补齐小窗 15 秒进度落盘、锁屏静音与亮屏解锁自动复播。

- **0.13.31 / tvNative 0.1.54（2026-12-15，无 1080p 分辨率回落与纯 IPv4/bytevc2 取源修复 + TV 详情页主操作区上移）**（[发行记录](docs/android-release-2026-12-15-0.13.31.md)）
  - **修复剧集无真 1080p 时降档报错 / 跌到 360p**：补齐 `AppMediaSource` 有边界降档模式的清晰度下限过滤，阻止低档片源混入 `720p`/`480p` 候选引发严格校验失败，同时在无该档片源（`QUALITY_UNAVAILABLE`）时跳过冗余同档重取源，直接平滑切至 `720p（1280×720）`。
  - **修复纯 IPv4 电视轮询 IPv6 节点跌落纯 `bytevc2` 报错**：`RegisteredPlaybackModel` 双栈 DNS 节点轮询改为 IPv4 优先并保留同组故障转移，同时跳过仅含 Android 不可解码 `bytevc2`（VVC）的路线响应，避免热播剧第 1 集偶发报错或切清晰度异常掉档。
  - **TV WebView 详情页播放按钮上移并默认聚焦**：移除 TV 端底部粘性固定栏，将「播放 / 继续播放」「缓存」「追剧」并排置于封面右侧标题下方，进详情页自动聚焦播放按钮，按一次确认键即可直达播放。

- **0.13.30 / tvNative 0.1.53（2026-12-11，手机 + TV WebView + 原生 `tvNative` 播放体验三项核心修复）**（[发行记录](docs/android-release-2026-12-11-0.13.30.md)）
  - **自动连播静默切集不弹控制栏（Issue #21）**：硬解、Media3 兼容解码、libVLC 软解及纯音频后台连播自动下一集，以及手机隐藏态上下滑切集与 TV DMR 连续接流时，均保持沉浸全屏不弹出顶/底控制栏与设置菜单，也不在切集收尾瞬间闪烁软解条；轻点屏幕、按遥控器或发生错误时照常唤出。
  - **热播剧前几集高清直出不再锁死 360P（Issue #20）**：识别官网 `v1_` 试看令牌前导分集，在「自动」画质下优先通过签名 App 接口取 720p/1080p 原画（失败自动回落网页流），同时对 `<720p` 游客网页流自动高清提档，彻底解决热播剧前 3–8 集默认模糊为 `640×360` 的问题。
  - **手机/TV 硬解「有声黑屏（Info 805）」自动切换 Media3 恢复画面（Issue #22）**：拦截系统 `NuPlayer` 的 `MEDIA_INFO_VIDEO_NOT_PLAYING (805)` 异常；「自动/兼容」模式下自动无缝切至内置 Media3/软解并在当前会话保持，避免从第 2 集起每集反复黑屏；锁定「硬解」模式时走清晰度降档与一键切换兼容播放。

- **0.13.29 / tvNative 0.1.52（2026-12-09，手机 + TV WebView + 原生 `tvNative` 红果原生直投与分享短链/口令直开修复）**（[发行记录](docs/android-release-2026-12-09-0.13.29.md)）
  - **红果原生直投零冲突发现与弹幕同步**：新增固定 HTTP `49152` + 专用 UDP `49151` 多播/子网广播 + 已发现 DLNA 同 IP 协同探测 + 历史电视 IP 秒连 + `/24` 单连接兜底扫描，彻底绕开国产电视系统 DLNA 占用 UDP `1900` 导致的直投不可见问题；直投完整同步手机弹幕开关，并修复 TV WebView 切入播放器偶发 `HardwareRenderer` 阻塞。
  - **扫码伴侣免开 TVBox 直达 & 红果分享短链 / 口令直开剧集**：TV「关于」页与搜索栏新增「手机扫码伴侣」直达入口；支持解析红果 App 分享短链（`novelquickapp`/`changdunovel` 多跳重定向与 `dragon1967://` 协议解包）及纯《剧名》分享口令（接入官网免注册 JSON 搜索接口秒级定位直开详情页）。

- **0.13.28 / tvNative 0.1.51（2026-12-09，手机 + TV WebView + 原生 `tvNative` 软解控制栏热修复）**（[发行记录](docs/android-release-2026-12-09-0.13.28.md)）
  - **修复软解模式进度条与按钮常驻（Issue #19）**：`VlcSoftLayer`（`tvNative` libVLC 内置软解）与 `Media3VodLayer`（Media3 兼容解码）统一接入 `PlayerHud` 4 秒空闲自动隐藏状态机，解决内置软解「关闭/暂停/进度条」常驻屏幕及兼容软解慢起播（>4s）或取消暂停恢复播放后进度条不消失的问题。
  - **TV 遥控交互与软解态焦点隔离**：新增软解层 `focusSearch` 焦点围栏、焦点高亮、隐藏态左右键 `±10 秒` 快进退、确认键暂停/继续、倍速/画面比例/上下集按钮；软解激活时自动隐藏底层 `PlayerActivity` 控制栏，播放中首次按返回键优先收起软解进度条。

- **0.13.27 / tvNative 0.1.50（2026-12-08，手机 + TV WebView + 原生 `tvNative` 三端联合升级）**（[发行记录](docs/android-release-2026-12-08-0.13.27.md)）
  - **TV 内置 DLNA DMR 接收端 & 红果局域网一碰直投**：`tv` 与 `tvNative` 开箱广播标准 UPnP `MediaRenderer:1`（支持 B站/夸克等第三方投屏），红果手机发现自家电视时置顶「⚡ 红果原生直投」（红果整剧队列+毫秒进度+弹幕 / 25 源 / IPTV 多线直播 / 直链原画免手机中转接力播放）；局域网扫码伴侣支持粘贴红果分享链接一键在电视直开剧集。
  - **25 源远端 SHA-256 热更新 & 独立收藏夹 + WebDAV 自动双向增量同步**：内置 25 源支持多镜像拉取、版本号严格递增、双文件 SHA-256 锁定与零网络 Rhino 沙箱预检热更新（APK 升级自动淘汰旧补丁）及独立收藏夹；WebDAV 升级为启动与退播防抖自动双向 LWW 增量同步（修复旧进度覆盖问题，纳入红果游客剧库与外源收藏）。
  - **TVBox WebDAV/Alist 云盘 4K 直连挂载 & IPTV DRM/DASH 增强 & 全端搜索实时联想**：TVBox 新增内置「📂 WebDAV / Alist 云盘」站源（`PROPFIND` 流式目录浏览、`S01E01` 自然集序与多季分线、同目录 `.srt/.ass/.ssa/.vtt` 外挂字幕自动识别、`206 Range` 播放与 Alist 跨源 `302` 鉴权自动剥离）；IPTV 新增 `#KODIPROP` ClearKey / Widevine DRM、`#EXTHTTP` DASH `.mpd` 代理、标准高清台标兜底、开机直进直播（长辈模式）、`+6 dB` 音量均衡与实时缓冲网速显示；三端搜索页新增热播热搜与输入实时联想，观看历史支持多选批量删除，修复电视时钟漂移误报扫码二维码过期。

- **tvNative 0.1.49（2026-12-08，无 WebView 原生 TV 版）—— 全面对齐 TV WebView 全部功能（`minSdk 21`）**（[发行记录](docs/android-release-2026-12-08-0.1.49.md)）
  - 零系统 WebView 依赖下完整接入 **IPTV 电视直播**、**25 个外部影视来源**、**TVBox 订阅与五大网盘原生扫码 + Media3 点播**、**短剧趋势雷达**、**后台批量下载队列**、**4 档解码模式（含 libVLC 软解）**、**局域网手机扫码伴侣**与 **HTTPS WebDAV 云同步**；保留 Conscrypt 2.5.3 + 41 现代根证书完美兼容 Android 5.0–7.1 老电视（Android 4.2–4.4 老设备自动保留在 `0.1.48`）。
- **0.13.25 / 0.13.26（2026-12-07，手机 + TV WebView）—— 手机无 Surface 息屏听剧与音频焦点、TV 直播控栏焦点隔离**（[0.13.25](docs/android-release-2026-12-07-0.13.25.md) · [0.13.26](docs/android-release-2026-12-07-0.13.26.md)）
  - 手机版切后台或熄屏时无缝剥离视频轨交接至无 Surface 后台音频服务，支持音频焦点（来电暂停恢复/通知闪避/拔耳机自动暂停）、锁屏蓝牙切集与黑屏连播；TV WebView 修复 IPTV 直播播放器控制栏方向键焦点锁死与抽屉焦点越界。
- **0.13.22 ～ 0.13.24（2026-12-05 ～ 06）—— 扩展至 25 影视源、TV 原生输入弹窗与 `TvSelect` 网格选择器、IPTV 污染线路单条删除屏蔽**（[0.13.24](docs/android-release-2026-12-06-0.13.24.md) · [0.13.23](docs/android-release-2026-12-06-0.13.23.md) · [0.13.22](docs/android-release-2026-12-05-0.13.22.md) · [tvNative 0.1.48](docs/android-release-2026-12-05-0.1.48.md)）
  - 新增 4 源至 25 源并支持 16B 静态 `hlsKey` 代理；TV WebView 新增兼容输入法的原生暗色输入弹窗与 5 列 31 省大屏模态选择器；IPTV 支持单条失效/污染线路删除、全局跨订阅跳过与回收站恢复；`tvNative 0.1.48` 为 Android 4.2–4.4 老盒子提供 `minSdk 17` 专属兼容版。
- **0.13.19 ～ 0.13.21（2026-12-04）—— 免费 HTTPS EPG 与回看进度条、TVBox 弹幕/流式全站搜/Keystore 网盘加密/WebDAV 同步、原生后台批量下载与热门短评**（[0.13.21](docs/android-release-2026-12-04-0.13.21.md) · [0.13.20](docs/android-release-2026-12-04-0.13.20.md) · [0.13.19](docs/android-release-2026-12-04-0.13.19.md)）
- **0.13.10 ～ 0.13.18（2026-12-01 ～ 03）—— V5 真机设备块 `f21=369` 取源与远端热配置自愈、短剧趋势雷达、全国 29 省纯单播 IPTV 每日自动同步与省级纯净秒开**（[0.13.18](docs/android-release-2026-12-03-0.13.18.md) · [0.13.17](docs/android-release-2026-12-03-0.13.17.md) · [0.13.16](docs/android-release-2026-12-03-0.13.16.md) · [0.13.14](docs/android-release-2026-12-03-0.13.14.md) · [0.13.12](docs/android-release-2026-12-02-0.13.12.md) · [0.13.10](docs/android-release-2026-12-01-0.13.10.md)）

- **0.13.7（2026-12-01，手机 + TV WebView）—— 五大网盘官方扫码与单手机存码认证、本地 `/file` 凭证直通**（[发行记录](docs/android-release-2026-12-01-0.13.7.md)）
  - **五大网盘原生官方扫码认证**：直连夸克 / UC / 阿里云盘 / 115 / 百度网盘官方 HTTPS 二维码接口，免验证码自动换取完整凭证（解决阿里云盘网页隐藏 `refresh_token` 与夸克/UC 缺 `__puus` 问题）；手机端一键「保存二维码并打开网盘 App」（零权限存相册 + 后台保活轮询，App 扫相册确认切回即保存），右上角保留升级版网页登录。
  - **本地 `/file/...` 沙箱凭证映射**：本地代理白名单响应 `quark_cookie.txt` / `uc_cookie.txt` / `alitoken.txt` / `115_cookie.txt` / `baidu_cookie.txt` 与合成 `tokenm.json`，`TvBoxJarLoader` 自动重写 `clan://localhost/` 与补齐 JSON 字段，主流网盘 4K 仓保存即生效。

- **0.13.6（2026-12-01，手机 + TV WebView）—— 界面去噪与 TV 遥控输入守护、TVBox 抓取/投屏与 Chrome HLS 修复、IPTV 测速定位修复**（[发行记录](docs/android-release-2026-12-01-0.13.6.md)）
  - **TVBox 投屏与真机 Android Chrome HLS 全修复**：修复 TVBox HLS 投屏分片路径缺少 `/` 导致的 404，重写中继支持上游直连、无后缀 HLS / 渐进式 MP4 嗅探、多级主清单解包、广告剔除与显式 IV 透明 AES-128 解密、内存直答 `HEAD` 及新增「转 MP4 兼容模式」；修复 Android Chrome 浏览器投屏跳过 `hls.js` 导致的播放失败（TVBox / 21 源 / IPTV 全线受益），双模拟器端到端实测 DLNA 双模式与真机 Chrome 硬解/切集全通。
  - **界面去噪与 TV 遥控输入守护**：大幅精简冗余提示条，新增 `tv-input-guard` 使 TV 遥控器浏览时输入框保持只读不卡死方向键，按确认键才进入编辑模式、按返回键退出继续导航。
  - **TVBox 抓取与 IPTV 智能测速修复**：修复 TVBox QuickJS / XBPQ / XYQHiker 引擎、中文/括号相对路径编码与多仓选站；修复 IPTV 归属定位与并发测速稳定性。

- **0.13.5（2026-12-01，手机 + TV WebView）—— TVBox 12 组热门源一键导入与手机网盘 4K 凭证快捷登录自动提取**（[发行记录](docs/android-release-2026-12-01-0.13.5.md)）
  - **热门 TVBox 源一键导入**：内置 12 组实测可用热门预设（免 Jar 开箱采集仓 7 站、25175 全量测速 / 香雅情 / 高天流云 JS 单仓、TVboxorg / 25175 / noimank 多仓聚合以及饭太硬 / 摸鱼儿 / 王小二 / 潇洒 / 南风热门仓）；未开启远程 Jar 时自动优选免 Jar 站点，多仓导入自动探测前 6 条子仓回落，Jar 站错误卡片提供一键开启确认按钮。
  - **手机网盘 4K 凭证快捷登录**：在「配置与网盘 → 网盘 4K 凭证」为夸克 / UC / 阿里云盘 / 115 / 百度网盘内置官方 HTTPS 快捷登录页，自动匹配宽屏扫码或手机验证码表单，登录成功后自动提取并保存 Cookie / `refresh_token` 至隔离目录 `files/tvbox/pan/`，无需电脑抓包且不触碰红果账号 Cookie。

- **0.13.4（2026-12-01，手机 + TV WebView）—— 接入完整 TVBox 订阅、局域网扫码推源与 Media3 播放子系统**（[发行记录](docs/android-release-2026-12-01-0.13.4.md)）
  - **按需开关与严格隔离**：在「关于 → TVBox → 显示 TVBox」开启（默认关闭），全部配置、收藏、续播进度、网盘 4K 凭证与缓存严格隔离在 `files/tvbox/`，不混入红果追剧与云同步；原生 TV 版 `tvNative` 零依赖隔离，维持 `0.1.42`。
  - **多仓解包与多引擎站源**：支持单仓/多仓/嵌套仓库 URL、注释 JSON、图片伪装 `**Base64`、AES-128-CBC 加密配置与中文 IDN 域名，支持配置内直播源一键同步到「直播」页；覆盖苹果CMS（type 0/1）、远程云 API（type 4）、XBPQ/XPath/AppYsV2 规则源、QuickJS 沙箱源（drpy2 / CatVod ESM）及可选远程 Jar 爬虫（默认关闭需安全确认）。
  - **扫码推源与独立 Media3 播放器**：内置局域网手机扫码推源（二维码推送接口、网盘凭证或直链播放）；配备独立 Media3（ExoPlayer）全屏播放器（支持本地代理、HLS 广告过滤并保留 AES-128 密钥与隐式 IV 校正、外挂字幕、倍速/比例/音轨字幕/片头尾跳过、外部播放器拉起及手机端 DLNA/浏览器投屏）。

- **0.13.3（2026-11-30，手机 + TV WebView）—— IPTV 投屏原画分辨率修复与 21 源清晰度/线路切换**（[发行记录](docs/android-release-2026-11-30-0.13.3.md)）
  - **IPTV 直播投屏原画修复**：投屏前先释放本地播放连接，避免单连接高清源被拒后降级标清；统一常规浏览器 UA 修复芒果 4K 等高清台 403/418；主清单解包改为分辨率优先、跳过纯音频轨、支持 4 级嵌套与动态令牌刷新；新增纯 Java 零拷贝 MPEG-TS 视频头探测（H.264 / HEVC / MPEG-2），投屏控栏与诊断实时显示原画分辨率（如 `1920×1080 H.264` / `3840×2160 HEVC`）并支持投屏中直接切线路；智能测速在低延迟健康线路中优先保留 4K / 1080P 高清源。
  - **21 个外部影视来源播放器内清晰度 / 线路切换**：多档 HLS 主清单源（如 1080P / 720P / 480P）支持一键切「自动」或锁定任意清晰度，原位无缝重载并保留进度；模块多清晰度 / 多线路源（含升级透出全部可播 `$$$` 线路的 7 个苹果CMS 采集源）支持播中切档并跨集沿用偏好；单档源解码后诚实展示实际分辨率（如 `1080P · 单档`）；外源 DLNA / 浏览器投屏自动继承当前选中的线路与目标清晰度。
- **0.13.2（2026-11-30，手机 + TV WebView）—— IPTV 电视直播、默认源与智能测速精选**（[发行记录](docs/android-release-2026-11-30-0.13.2.md)）
  - 手机底部导航与 TV 左侧导航直达「直播」，支持 M3U / M3U8 与 TVBox TXT（URL / 粘贴 / 本机文件）、多线路自动聚合、收藏/常看/续看与彩色字母台标兜底。
  - 空库首启自动经镜像拉取默认精选直播源，内置「智能测速精选」引擎（4 个公开源 + 6 省运营商 HTTP 单播注册表，支持归属识别/手动锁定、16 并发测速 + 低并发复测、同名保留最快 5 条线路、24h 缓存），GitHub 源自动走镜像加速，Fake-IP 自动回落 DoH，局域网 `udpxy` 放行。
  - 独立全屏直播播放器支持自动故障切线、4 档画面比例、左侧频道抽屉与 TV 静默换台 OSD；手机端支持 DLNA 与浏览器实时直播投屏（含 live HLS AES-128 解密与持续 MPEG-TS 流），数据与红果账号/追剧完全隔离。

- **0.13.1（2026-11-30，手机版）—— 21 个外部影视来源全面支持 DLNA 与浏览器投屏**（[发行记录](docs/android-release-2026-11-30-0.13.1.md)）
  - 手机端全部 21 个内置影视来源开放 DLNA 电视投屏与浏览器接收，接入系统锁屏/通知栏控播、切集与连播，且外部源续播记录保持与红果账号云同步隔离。
  - 提供「代理直投」（默认：局域网本地 HLS 代理，透明剥离 AES-128 加密与源站鉴权头、秒开低占用）与「转 MP4 兼容」（整集无损转封装 ISO MP4，兼容不支持 HLS 的老旧电视）双模式，随时可切换。
  - 浏览器接收页内置轻量 `hls.light.min.js`，零外链依赖、局域网离线可用，支持 Chrome / Edge / Safari 及苹果设备隔空播放；TV WebView 维持 `0.13.0`。
- **0.13.0（2026-11-30）—— 32 位 SDK 子进程自愈、播放器手势与画面比例、21 源聚合搜索与续播**（[发行记录](docs/android-release-2026-11-30-0.13.0.md)）
  - 32 位电视 / 盒子低内存回收空闲 SDK 子进程后自动校验本地镜像并重启恢复（最多 2 次）；应用内更新器持久化最近最快可用线路并缩短代理超时。
  - 手机播放器新增手势操控（长按临时 2× 倍速松手复原、双击暂停/继续、横滑拖进度、左滑亮度、右滑音量、中区上下滑切集），手机与 TV 均新增「适应 ↔ 铺满」等比居中铺满切换。
  - 21 个影视来源新增 4 路并发「全源聚合搜索」、按来源筛选、独立本机「继续观看（外部来源）」续播记录（与红果云同步隔离）与记住上次来源快捷入口。
- **0.12.99（2026-11-29）—— TV WebView 开放 21 个影视来源与大屏遥控器适配**（[发行记录](docs/android-release-2026-11-29-0.12.99.md)）
  - TV WebView 版开放「关于 → 影视来源 → 显示影视来源」开关（默认关闭），开启后左侧导航新增「影视来源」，未选源前以 4 列大屏网格平铺 21 源，选源后折叠为顶部横滑栏并全面适配遥控器方向键与返回键逐层回退。
- **0.12.98（2026-11-29）—— 32 位电视 / 手机接入 SDK 取源路线**（[发行记录](docs/android-release-2026-11-29-0.12.98.md)）
  - 针对主流 32 位 Android 电视 / 盒子（64 位 ARMv8 内核 `armv8l` + 32 位系统）旧签名接口返回空体无法播放的问题，32 位包内置轻量静态 arm64 摘要子进程（`libhongguo_sdkx.so`），自动在后台完成 SDK 取源。
  - 同时发布 `arm64-v8a`、`armeabi-v7a` 与双架构通用包，应用内更新按设备架构自动匹配。
- **0.12.97（2026-11-29）—— 发现页热播榜、题材筛选、最热/最新排序与近 7 天新剧**（[发行记录](docs/android-release-2026-11-29-0.12.97.md)）
  - 新增四大官方热播榜（`综合热播榜 / 真人热播榜 / 漫剧热播榜 / AI剧热播榜`），默认打开即看热门排行，卡片显示名次角标与实时热度。
  - 修复此前首页推荐仅拉近 7 天新剧的问题，`真人剧 / 漫剧 / AI剧` 默认按官方热度排序，新增 `最热 / 最新` 切换与官方动态题材筛选标签。
  - 新增独立「近7天新剧」栏目并展示「今日上新」角标，手机与 TV WebView 同步生效。
- **0.12.96（2026-11-29）—— 手机播放器控制栏紧凑美化与点击即隐**（[发行记录](docs/android-release-2026-11-29-0.12.96.md)）
  - 播放中轻点视频画面（含横屏/宽屏周围黑边）**立即隐藏**控制栏，不必等待 4 秒自动消失；隐藏时轻点立刻唤出且防误触按钮。
  - 顶部与底部改为柔和渐变蒙层，底部占屏高度由约 35% 缩减至约 13%；进度条与时间合并单行；按钮改为紧凑圆角深色玻璃胶囊，主控「暂停/播放」以主题红高亮。
  - 常规竖屏与横屏下，主操作（`上一集 / 暂停 / 下一集 / 选集 / 连播 / 投屏`）合并为 1 排，次级项（`清晰度 / 倍速 / 弹幕`）合并为 1 排细标签；窄屏与大字体仍自动折行滚动。
- **0.12.95（2026-11-29）—— 手机切其他 App 投屏自动下一集修复**（[发行记录](docs/android-release-2026-11-29-0.12.95.md)）
  - 投屏后台取源改为纯 Java 链路，不再依赖已暂停的 WebView，切到微信/抖音等其他 App 后第 4 集及之后也能持续预取与切换。
  - 优化 DLNA 后台片尾判定：兼容切后台后的定时合并延迟以及电视播完立即清零进度与地址的情况；同步改用 `SystemClock.elapsedRealtime()` 避免休眠漂移。
  - 投屏前台服务升级为 `connectedDevice|mediaPlayback`，后台换集仅更新通知卡片，不再重复触发后台启动校验。
  - 「投屏中」菜单与「投屏诊断」新增「**后台保活：关闭省电限制**」一键入口，并展示当前电池省电与通知权限状态。
- **0.12.94（2026-11-29）—— 投屏锁屏/通知栏切集与断线重连**（[发行记录](docs/android-release-2026-11-29-0.12.94.md)）
  - DLNA 与浏览器投屏均接入系统 `MediaSession` 与 `MediaStyle` 媒体卡片，锁屏、下拉通知栏、蓝牙耳机及车机媒体键均可上一集、播放/暂停、下一集、停止投屏。
  - Android 10+ 改用低延迟 Wi-Fi 锁；DLNA 遇到短暂断网后在后台自动退避重连，恢复后继续自动下一集（电视切换其他内容不误切）。
- **0.12.93（2026-11-29）—— 手机版恢复并扩展至 21 个影视来源**（[发行记录](docs/android-release-2026-11-29.md) · [验收记录](docs/android-sources-restore-2026-11-28.md)）
  - 手机版恢复 14 个扩展模块并新增 7 个苹果CMS 采集源，统一走现有原生播放器 + 本地回环代理，通用包体积仅约 2.6 MB。
  - 全量修复 21 个源封面加载（兼容豆瓣防盗链、非 443 图床端口、AES/XOR 加密封面）；播放器顶部栏新增「横屏 / 竖屏」切换按钮；「影视来源」入口改为在「关于」设置页按需开关。
- **0.12.92 / 0.12.91（2026-11-24 ～ 27）—— 官网分集令牌适配与 arm64 SDK 取源**（[0.12.92](docs/android-release-2026-11-27.md) · [0.12.91](docs/android-release-2026-11-24.md)）
  - 适配红果官网仅展示前 3 集与 `v1_` 令牌改版，完整数字分集改由官方接口补全；arm64 设备新增 SDK 取源路线并在不可用时回落原签名梯子。

## IPTV 电视直播（手机 / TV WebView / 原生 TV）

- **29 省运营商纯单播每日更新 + 自定义订阅**：手机底部导航与 TV 导航栏直接进入「**直播**」。仓库每日定时清洗汇总 **29 省 / 55 份运营商直连纯单播源**（支持锁定省份+运营商一键免测速秒开或并发智能测速），空库首启自动经镜像拉取默认精选直播源，亦支持导入标准 **M3U / M3U8** 与 **TVBox TXT**（URL / 粘贴 / 本机文件 / 局域网扫码推送），内置标准高清台标库自动兜底。
- **免费 HTTPS EPG 节目单、回看与污染线路屏蔽**：开箱内置国内直连免费 HTTPS EPG 源，在频道卡片与播放器左侧抽屉实时显示正在播出与节目进度条，支持带 `catchup` 频道的节目单点击**回看**（含独立回看进度条与快进快退）；遇到失效或广告污染单线可一键「删此线」全局跨订阅屏蔽并随时在回收站恢复。
- **长辈开机直进直播、DRM/DASH 兼容、音量均衡与原画投屏**：支持「**启动应用直进电视直播（长辈模式）**」、`+6 dB` 直播音量均衡增强、`#KODIPROP` ClearKey / Widevine DRM 与 `#EXTHTTP` DASH `.mpd` 高清源代理、4 档画面比例、实时缓冲网速显示及 TV 遥控器 `0–9` 数字换台；手机端支持 **DLNA 电视与浏览器实时原画投屏**。

## 内置影视来源（25 源）

> **开启方法**：手机版与 TV WebView 版均进入「**关于 → 影视来源 → 显示影视来源**」开启开关（默认关闭）；开启后手机端在「发现」页、TV 端在左侧导航栏显示「影视来源」入口，也可在设置卡片直接点击「打开影视来源」。

### 综合影视 / 动漫 / 韩剧 / 苹果CMS 采集源（11 个）

| 影视来源 | 模块 ID | 内容与特点 |
|---|---|---|
| **爱看机器人**（ikanbot） | `ikanbot` | 全网聚合搜索式影视源，电影/剧集/动漫，多线路可切换 |
| **韩小圈** | `hanxiaoquan` | 韩剧、韩国电影、韩综、动漫 |
| **鬼片** | `guipian` | 鬼片、电视剧、动漫，多云线路自动优选 |
| **青空** | `sorani` | 番剧、剧场动画、特摄（部分资源需源站账号） |
| **量子资源** | `lzzy` | 综合影视、短剧（苹果CMS 采集源） |
| **暴风资源** | `bfzy` | 综合影视、短剧（苹果CMS 采集源） |
| **非凡资源** | `ffzy` | 综合影视、短剧（苹果CMS 采集源） |
| **极速资源** | `jszy` | 综合影视、短剧（苹果CMS 采集源） |
| **红牛资源** | `hnzy` | 综合影视、短剧（苹果CMS 采集源） |
| **魔都资源** | `modu` | 综合影视、动漫（苹果CMS 采集源） |
| **360资源** | `zy360` | 综合影视、短剧（苹果CMS 采集源） |

### 扩展短剧与限制级源（14 个，默认关闭，需在源中心按需开启）

| 影视来源 | 模块 ID | 内容与特点 |
|---|---|---|
| **黄果 AI**（HuangguoAI） | `huangguoai` | AI 漫剧 / AI 短剧，加密协议直连与封面解密 |
| **黄果视频** | `huangguo-video` | 视频剧集在线播放 |
| **黄果旧版** | `huangguo-old` | 经典短剧与分类视频 |
| **短剧one** | `duanju-one` | 热门短剧分类与直连播放 |
| **禁果短剧** | `jinguoduanju` | 推荐、分类短剧、在线搜索 |
| **剧果** | `huangju` | 热门、最新、分类短剧 |
| **帝果** | `dsd` | 分类视频、在线搜索 |
| **野果** | `yeguo` | 分类短剧、在线搜索 |
| **黑桃** | `heitao` | 分类短剧、在线搜索 |
| **笔盒** | `beabox` | 分类视频、在线搜索 |
| **黄豆** | `huangdou` | 加密二进制协议与静态 `hlsKey` 代理播放 |
| **潮流AV** | `chaoliu` | 多域名自动轮换与分类搜索 |
| **Hanime1** | `hanime1` | 分类视频、在线搜索、多清晰度（日本 IP 无法访问） |
| **MissAV** | `missav` | 多域轮换、分类视频、在线搜索（受上游 Cloudflare 校验影响） |

> 说明：上述 25 个外部影视来源面向手机版、TV WebView 版与 `tvNative 0.1.49+` 原生电视版提供**在线播放、独立断点续播与独立收藏夹**（支持 WebDAV 跨端同步，与红果账号剧库物理隔离）；**播放器内均支持多档 HLS 清晰度与多线路切换**；**手机版支持 DLNA 电视投屏与浏览器接收**（「代理直投」/「转 MP4 兼容」双模式）。

## 为大屏连续观看而做

- **手机就是遥控器**：发现局域网内的 DLNA 电视或盒子，手机上直接切集、播放 / 暂停、拖动进度；锁屏、下拉通知栏、蓝牙耳机和车机媒体键也能控播切集，也可随时停止投屏回到手机继续看。
- **切其他 App 也能自动下一集**：投屏服务在独立前台服务（`connectedDevice|mediaPlayback`）与纯 Java 取源链路下运行，支持后台延迟片尾识别、断线自动重连，并提供一键「后台保活：关闭省电限制」入口。
- **本季连着看**：手机、TV 本机播放及手机投屏均支持同一季内自动下一集；保留横向分季 Tab 与各季观看记录，当前季播完停止，不自动跳到下一季。
- **后 5 集提前准备**：投屏时预取后续 5 集，减少换集等待；按前一集、当前集、后 5 集维护窗口，自动清理窗口外的已看临时缓存，不删除手动下载。
- **可选合并投屏**：把本季连续 2 / 3 / 5 集准备成一段 MP4 再投出，减少接收端换片次数；编码配置不兼容时回退逐集投屏，不进行转码。
- **离开再回来，知道看到哪**：本机保存集数与播放位置。自建同步入口及后台任务已移除，旧数据文件保留；已接入红果官方手机号登录，支持官方收藏、历史与进度同步。
- **照顾取源失败**：支持画质选择、备用源、重新取源及自动降画质重试。不把预览片段误当整集。

> 5 集是预取目标，不代表每次都已缓存完成；受片源可用性、网络、单集 96 MiB 和投屏缓存 768 MiB 预算影响。手机本机播放沿用自己的预取策略。

## 下载与安装

当前正式发行（2027-01-02）：手机 / TV WebView **0.13.38**，无 WebView 全功能原生 TV **0.1.63**（另为 Android 4.2–4.4 远古电视盒子长期保留 **0.1.48** 专版）。按下方设备系统版本对应下载一个 APK 安装即可：

| 客户端 / 适用设备 | 最新版本 | 系统要求 | 下载直链 | 说明 |
|---|---|---|---|---|
| **Android 手机 / 平板** | `0.13.38` | Android 8.0+ | [64 位 arm64（推荐）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.38/Hongguo-0.13.38-phone-release-compatible-arm64-v8a.apk) · [32 位 armv7](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.38/Hongguo-0.13.38-phone-release-compatible-armeabi-v7a.apk) | 红果短剧（Media3 1.8.0 流畅解码管线/红果原生直投/热搜实时联想/趋势雷达/批量下载/小窗连播/无 Surface 息屏听剧）、29 省纯单播 IPTV 直播（EPG/回看/DRM/原画投屏）、TVBox（设置直配接口/WebDAV 云盘 4K 直连/五大网盘扫码/弹幕/双模式投屏）、25 源热更新与 WebDAV 自动双向同步 |
| **Android TV / 现代盒子（WebView 版）** | `0.13.38` | Android 8.0+ | [64 位 arm64（推荐）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.38/Hongguo-0.13.38-tv-release-compatible-arm64-v8a.apk) · [32 位电视](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.38/Hongguo-0.13.38-tv-release-compatible-armeabi-v7a.apk) | Media3 1.8.0 流畅解码管线、内置 DLNA DMR 与红果原生直投接收端、横竖屏画面旋转、大屏热搜实时联想、开机直进直播（长辈模式）、IPTV EPG/回看/DRM/台标兜底、TVBox（设置直配接口/WebDAV 云盘直连）、25 源热更新与 WebDAV 自动双向同步 |
| **Android 原生 TV（无 WebView 全功能版）** | `0.1.63` | **Android 5.0+**（兼容 5.0–7.1 老电视/手机） | [64 位 arm64](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.1.63/HongguoNative-0.1.63-tvNative-release-compatible-arm64-v8a.apk) · [32 位老电视 armv7](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.1.63/HongguoNative-0.1.63-tvNative-release-compatible-armeabi-v7a.apk) | **不依赖系统 WebView**，Android 5–7 默认直启 Media3 1.8.0 硬解管线（HEVC Main@L6.2 放宽、换集复用硬解 Codec、提前弃非参考帧、单集隔离兜底与 Android 6.0 本地代理回环兼容），支持横竖屏画面旋转与防花屏模式，完整同步内置 DLNA DMR / 红果直投接收端、IPTV、25 源热更新、TVBox 与 WebDAV 自动双向同步，内置 Conscrypt 根证书与 libVLC 软解 |
| **远古盒子专版（Android 4.2–4.4 / 老天猫魔盒等）** | `0.1.48` | **Android 4.2–4.4**（`minSdk 17`） | [32 位 armv7（老盒子选此包）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.1.48/HongguoNative-0.1.48-tvNative-release-compatible-armeabi-v7a.apk) · [64 位](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.1.48/HongguoNative-0.1.48-tvNative-release-compatible-arm64-v8a.apk) | 专为 Android 4.2–4.4 / 早期天猫魔盒 M19 等低版本 32 位盒子打造，专注红果短剧播放与远端热切换线路配置，内置 TLS 1.3 根证书与 libVLC 软解 |

[查看全部版本](https://github.com/skydeadpeng/hongguo-android-cast/releases) · [版本记录与验证情况](ANDROID.md)

- **手机**：下载后直接安装（需允许安装未知来源应用）；覆盖安装保留本地记录。
- **TV**：U 盘拷入 APK 用电视自带文件管理器安装，或通过 adb 安装：`adb install Hongguo-*-tv-*.apk`。TV 版与手机版应用 ID 不同，互不影响。
- **升级**：0.12.11 起可在「关于 → 版本更新」检查并安装新版，安装包经大小、SHA256、实际包名 / 版本 / 签名核验后才交系统安装；正在播放、投屏或下载时不强行更新。详见[应用内更新说明](docs/ANDROID-UPDATES.md)。

本项目是社区维护的开源修改版，**不是红果、西饭或河马的官方客户端，也未获平台官方背书**。不提供付费分集解锁；剧集、清晰度和可用范围取决于来源平台。

## 开始使用

1. 打开「设置」，选择下载目录并保存。
2. 在「发现短剧」浏览，或在「搜索与下载」输入剧名、红果分享链接或剧集 ID。
3. 打开详情点「立即播放」，也可选择集数与清晰度加入下载队列。
4. 下次从「我的剧库」或「观看记录」接着看；下载进度、失败重试和整剧合并在「下载管理」。

## 三步开始 DLNA 投屏

1. **连同一局域网**：手机与电视连接同一 Wi-Fi / 局域网，避免访客网络或设备隔离；在电视上打开支持 DLNA 的无线投屏接收入口。
2. **手机选电视**：在手机版打开剧集播放器，点击「投屏」，搜索并选择电视。片源先在手机准备，随后经局域网交给电视播放；这不是手机屏幕镜像。
3. **手机控播放**：直接选集或上一集 / 下一集，按需打开「连播」。投屏菜单可管理连接、重试、查看诊断或停止；通知栏也能停止投屏。

### 想减少频繁换片？试试合并投屏

在投屏菜单选择每段 **2 / 3 / 5 集**，停止后重新连接 DLNA 生效。手机会先准备本季连续分集，再做样本级无损拼接；首次准备需要更久，不跨季拼接，也不新增编码转换。各集解码配置不一致时，自动回到逐集模式。

### 电视兼容性

接收端需要支持 **DLNA MediaRenderer / AVTransport**。仅有 Miracast 镜像或仅有 Google Cast 不等于支持 DLNA；搜索、控播、定位和片尾状态表现因电视及接收应用而异。没有匹配所有型号的通用保证，遇到问题可复制应用内的投屏诊断。合并投屏的实体设备兼容性仍需实际验证。

## Mac、iPhone、iPad：浏览器也能接收

手机版还保留「**投屏 → Mac / iPhone / iPad · 浏览器接收**」：

1. 两端连接同一局域网，安卓手机开启浏览器接收。
2. 用 Safari 打开手机显示的接收地址，输入本次配对码。
3. 在接收页点「开始播放」，随后用手机或接收页控制播放与同季连播。

视频仍走「**片源 → 安卓手机缓存 → 局域网 → 浏览器**」，无需另装 Mac 后端。接收页应保持可用，避免系统休眠或后台挂起。

这不是安卓原生 AirPlay，也不是系统屏幕镜像。Safari 提供 AirPlay 按钮时，可由 Safari 再转投；项目未实现安卓端 Apple TV 发现与配对。Safari / Apple TV 的实体设备兼容性仍需验收。完整说明见 [Android 文档](ANDROID.md)。

## 弹幕、账号与更新

- 播放器内可主动开启只读时间轴弹幕，默认关闭；跟随暂停、拖动与换集。离线和投屏期间不叠加弹幕，读取失败不阻断播放。
- 自建同步登录、导入和网络后台任务已撤下；原本机游客记录继续可用，历史账号文件留在原处但不再加载或自动合并。官方手机号登录、追加短信验证与云端收藏/历史/进度同步已接入；仅中国大陆+86，真实验证码在设备上输入。账号操作详见[账号说明](docs/ANDROID-ACCOUNT-SYNC.md)。
- 「关于 → 版本更新」检查本仓库手机 / TV 发行渠道，下载经大小、SHA256、实际包名/版本/签名核验后交系统确认安装；正在播放、投屏或下载时不强行更新。
- 0.12.10 及更早版本先手动覆盖安装一次；0.12.11 及后续版本从「关于 → 版本更新」读取本仓库手机/TV稳定清单。见[更新发布说明](docs/ANDROID-UPDATES.md)。

## 实验与规划中：webOS 与 Apple TV

- **webOS 电视版（LG 电视，当前实验冻结）**：位于 `webos/` 目录，当前基线仍停留在 2026-11 中旬旧版官网分集协议，尚未同步 11-27 `v1_` 分集令牌与 12-03 V5 `f21=369` 真机签名取源梯子，暂不提供正式支持；主力维护集中在 Android 手机与双 TV 版本。
- **Apple TV 版（tvOS，规划中）**：SwiftUI + AVPlayer 原生方案，取源签名链按黄金向量测试移植到 Swift。将以 Xcode 源码工程形式发布：tvOS 应用必须经 Xcode 签名才能安装到设备（免费 Apple ID 亦可），无法像 APK 一样直接分发安装包。

规划与状态详见[客户端总览](docs/CLIENTS.md)。

## 桌面版与上游项目

本仓库基于上游桌面项目 [jackotom/hongguo-drama](https://github.com/jackotom/hongguo-drama)（GPL-3.0）分叉开发，在其取源、播放与下载内核上追加 Android 手机 / TV 与 webOS 客户端。

桌面版（Windows / macOS / Linux）的安装包、应用内更新与版本说明**由上游项目发布**，请前往 [上游 Releases](https://github.com/jackotom/hongguo-drama/releases/latest) 下载；本仓库 Releases 只提供手机与电视客户端。上游的完整功能说明、版本历史与常见问题也见上游仓库 README。

## 从源码构建

应用基于 Electron + React + Node.js。准备 Node.js **22.12+**、npm、JDK 17、Android SDK Platform 35，以及 Gradle 8.13 或项目 Gradle Wrapper。在仓库根目录执行：

```sh
npm ci

# 手机 / TV WebView / 原生 TV debug 包
npm run build:android

# 非调试 release 构建，使用本机兼容证书
npm run build:android:phone:release-compatible
npm run build:android:tv:release-compatible
bash scripts/build-android.sh --tvnative-release-compatible

# 仅编译原生 TV debug，适合已准备好 Android SDK 的开发环境
gradle -p android :app:assembleTvNativeDebug
```

结果写入 `dist/android/`。兼容证书默认读取 `~/.android/debug.keystore`，也可通过 `HONGGUO_COMPAT_KEYSTORE` 指定；新证书与发布包证书不一致时，需要卸载后安装，卸载前请保存所需数据。

正式分发可使用自己的外部签名，设置 `HONGGUO_RELEASE_KEYSTORE`、`HONGGUO_RELEASE_STORE_PASSWORD`、`HONGGUO_RELEASE_KEY_ALIAS`，以及可选的 `HONGGUO_RELEASE_KEY_PASSWORD`，然后执行：

```sh
npm run build:android:phone:release
npm run build:android:tv:release
```

签名私钥与密码不提交到仓库。依赖已缓存时可加 `GRADLE_OFFLINE=1` 离线构建。

界面与下载播放已在 Android 模拟器验证；具体电视遥控、厂商系统和解码兼容性仍以设备表现为准。更多构建、测试与版本记录见 [ANDROID.md](ANDROID.md)；更新发布步骤见[应用内更新](docs/ANDROID-UPDATES.md)。

## 项目结构

| 路径 | 内容 |
| --- | --- |
| `src/android/` | 手机 / TV WebView 界面、桥接与数据源解析 |
| `android/app/src/tvNative/` | 独立原生 TV 启动配置；界面由 Java `Tv*` 类实现 |
| `android/` | 原生播放器、DLNA、浏览器接收、缓存与本机记录 |
| `server/login/` | 历史自建服务源码（Android 0.12.11 起不再连接） |
| `src/native/` | 与桌面版共享的部分取源实现 |
| `webos/` | webOS 电视客户端（开发中） |
| `ANDROID.md` | Android 版本记录、功能说明与验证情况 |

## 来源与许可

基于 [jackotom/hongguo-drama](https://github.com/jackotom/hongguo-drama) 追加 Android 手机、TV 与局域网投屏实现，感谢上游作者。原项目及第三方声明继续保留，采用 [GPL-3.0](LICENSE)；请同时阅读 [NOTICE](NOTICE) 与 [第三方声明](THIRD-PARTY-NOTICES.md)。

这是社区开源修改版，不是来源平台的官方客户端。剧集、清晰度和可播放范围由片源决定；自动化验证不等同于全部手机、电视或接收端上的实机播放验收。

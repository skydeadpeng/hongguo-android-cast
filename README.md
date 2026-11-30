# 红果 Android Cast（红果短剧 Hongguo Drama）

> **红果短剧多端第三方客户端** —— 已发布：📱 Android 手机 · 📺 Android TV（WebView / 原生双版本）；开发中：🔵 webOS（LG 电视）· 🍎tv Apple TV（tvOS）。
> 桌面版（Windows / macOS / Linux）由上游项目发布，本仓库专注手机与电视客户端。全部客户端见 [客户端总览](docs/CLIENTS.md) 或 [Releases](https://github.com/skydeadpeng/hongguo-android-cast/releases)。

**红果短剧的 Android 客户端：手机选剧，电视接着看。** 面向 Android 手机与 Android TV，看红果短剧（免费短剧平台）的独立客户端，支持局域网 DLNA 视频投屏与苹果/浏览器接收：手机选电视、选集控播、锁屏与通知栏后台切集、切其他 App 持续自动下一集、断线后台自动重连、提前缓存后 5 集、看过的临时缓存自动清理；支持按剧分组下载、整部无损合并导出、扫码/手机号登录后云同步收藏与观看进度。

**手机版与 TV WebView 版内置 21 个多源「影视来源」（含苹果CMS 采集源、综合影视、韩剧、动漫与短剧源，默认隐藏，可在「关于 → 影视来源 → 显示影视来源」中开启）。** 涵盖爱看机器人（ikanbot）、韩小圈、鬼片、青空、量子资源、暴风资源、非凡资源、极速资源、红牛资源、魔都资源、360资源，以及黄果 AI、黄果视频、禁果短剧、剧果、帝果、野果、黑桃、笔盒、Hanime1、MissAV 等，点开即在线播放（手机支持横竖屏切换与 DLNA／浏览器投屏，TV 支持遥控器方向键选源选集）。

<p align="center">
  <a href="https://github.com/skydeadpeng/hongguo-android-cast/releases/latest"><img alt="最新版本" src="https://img.shields.io/github/v/release/skydeadpeng/hongguo-android-cast?style=flat-square"></a>
  <img alt="Android 8.0 或更新版本" src="https://img.shields.io/badge/Android-8.0%2B-3ddc84?style=flat-square&logo=android&logoColor=white">
  <a href="LICENSE"><img alt="GPL-3.0 许可证" src="https://img.shields.io/badge/license-GPL--3.0-555555?style=flat-square"></a>
</p>

[下载安装](#下载与安装) · [内置影视来源（21 源）](#内置影视来源手机--tv-webview-21-源) · [近期更新](#近期更新01291--0131) · [Android 详细说明](ANDROID.md) · [应用内更新](docs/ANDROID-UPDATES.md) · [客户端总览](docs/CLIENTS.md) · [上游项目](https://github.com/jackotom/hongguo-drama)

## 近期更新（0.12.91 ～ 0.13.1）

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

## 内置影视来源（手机 / TV WebView 21 源）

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

### 扩展短剧与限制级源（10 个，需在源中心按需开启）

| 影视来源 | 模块 ID | 内容与特点 |
|---|---|---|
| **黄果 AI**（HuangguoAI） | `huangguoai` | AI 漫剧 / AI 短剧，加密协议直连与封面解密 |
| **黄果视频** | `huangguo-video` | 视频剧集在线播放 |
| **禁果短剧** | `jinguoduanju` | 推荐、分类短剧、在线搜索 |
| **剧果** | `huangju` | 热门、最新、分类短剧 |
| **帝果** | `dsd` | 分类视频、在线搜索 |
| **野果** | `yeguo` | 分类短剧、在线搜索 |
| **黑桃** | `heitao` | 分类短剧、在线搜索 |
| **笔盒** | `beabox` | 分类视频、在线搜索 |
| **Hanime1** | `hanime1` | 分类视频、在线搜索、多清晰度（日本 IP 无法访问） |
| **MissAV** | `missav` | 分类视频、在线搜索（受上游 Cloudflare 校验影响） |

> 说明：上述 21 个外部影视来源面向手机版与 TV WebView 版提供**在线播放**（不支持下载与收藏）；**手机版自 0.13.1 起支持 DLNA 电视投屏与浏览器接收**（支持「代理直投」与「转 MP4 兼容」双模式），TV WebView 版仅在线播放。实际播放与投屏可用性取决于对应源站状态与当前网络线路（如部分苹果CMS CDN 仅限国内直连 IP）。原生 TV 版保持专注红果短剧。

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

当前发行（2026-11-30）：手机 **0.13.1**，TV WebView **0.13.0**，原生 TV **0.1.42**。按设备下载一个 APK 安装即可；手机／TV WebView 要求 Android 8.0+，原生 TV 支持 Android 6.0+。手机与 TV WebView 均含四大热播榜与题材筛选、21 个可选影视来源（含全源并发搜索与独立续播）、32 位子进程 SDK 自愈、更新最速线路记忆与画面比例切换；手机版另含 21 源 DLNA／浏览器投屏（代理直投 / 转 MP4 兼容双模式）、手势操控、紧凑美化播放器与点击即隐、锁屏通知栏切集与切其他 App 后台自动下一集修复，包体约 2.7～3.0 MB。

| 客户端 | 版本 | 下载 | 说明 |
|---|---|---|---|
| Android 手机 / 平板 | 0.13.1 | [下载 APK（arm64）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.1/Hongguo-0.13.1-phone-release-compatible-arm64-v8a.apk) · [32 位](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.1/Hongguo-0.13.1-phone-release-compatible-armeabi-v7a.apk) | 21 源 DLNA/浏览器投屏（代理直投 / 转 MP4 兼容双模式）、触屏手势操控、画面比例切换、四大热播榜/题材筛选、紧凑美化播放器与点击即隐、后台切集与连播、21 源聚合搜索与独立续播、扫码/手机号登录云同步 |
| Android TV / 盒子（WebView） | 0.13.0 | [下载 APK（arm64）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.0/Hongguo-0.13.0-tv-release-compatible-arm64-v8a.apk) · [32 位电视](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.0/Hongguo-0.13.0-tv-release-compatible-armeabi-v7a.apk) | 遥控器友好的 WebView 界面（含热播榜、题材筛选、21 源聚合搜索与续播、画面比例切换），原生解码播放；32 位电视子进程 SDK 取源与低内存自愈（应用内更新自动匹配架构） |
| Android 原生 TV | 0.1.42 | [下载 APK（arm64）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.1.42/HongguoNative-0.1.42-tvNative-release-compatible-arm64-v8a.apk) · [32 位](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.1.42/HongguoNative-0.1.42-tvNative-release-compatible-armeabi-v7a.apk) | 不依赖系统 WebView 的全原生电视界面，支持 Android 6.0+，解码方式可设（含内置软解） |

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

## 开发中：webOS 与 Apple TV

- **webOS 电视版（LG 电视）**：复用 web 界面与桌面版 JS 取源链路（纯浏览器运行时 + webOS 跨域许可），遥控器焦点导航，HTML5 视频播放，打包为 webOS `.ipk`。源三接口已实测、ipk 已打包，webOS 实机播放待验收。
- **Apple TV 版（tvOS）**：SwiftUI + AVPlayer 原生方案，取源签名链按黄金向量测试移植到 Swift。将以 Xcode 源码工程形式发布：tvOS 应用必须经 Xcode 签名才能安装到设备（免费 Apple ID 亦可），无法像 APK 一样直接分发安装包。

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

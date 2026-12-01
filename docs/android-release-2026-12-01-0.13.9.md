# Android 0.13.9 发行记录（2026-12-01，TVBox 播放器真全屏与自动横屏 + 点击显示完整视频与实时播放信息）

冻结源码：`e4d09d8`（标签 `v0.13.9`，修复 TVBox 播放器横竖屏切换后画面卡在旧尺寸小方块的问题，新增手机宽屏影视剧自动横屏全屏、进度条一键全屏/竖屏切换、全面屏挖孔与系统安全区适配，以及点击视频即显的 2 层视频信息栏与可点开「影片与播放信息」完整详情浮层，提版 `0.13.9 / code 132`）。本轮同步发布手机版与 TV WebView 版共 6 个安装包（各含 `arm64-v8a`、`armeabi-v7a`、`universal`），均在冻结源码上构建并通过兼容证书校验；原生电视版 `tvNative` 零新增依赖且无改动，维持 `0.1.42 / code 43`。

## 内容

- **真正全屏、自动横屏与全面屏安全区适配**（`TvBoxPlayerActivity.java`、`PlayerGestures.java`、`IptvPlayerActivity.java`）：
  - `rootLayout` 绑定 `OnLayoutChangeListener`，在旋转、分屏或系统栏收起后布局完成瞬间通过 `PlayerGestures.computeSurfaceSize()` 实时重算 `SurfaceView` 尺寸（支持非方像素比 SAR，并在切集时重置画面尺寸），彻底根除旋转后仍残留旧竖屏小方块的问题；「铺满」模式放大上限提升至 `2.4×` 居中裁切，20:9 / 21:9 全面屏可 100% 铺满无黑边。
  - 手机播放宽屏影视剧（`effectiveWidth > height × 1.12`）自动切入 `SCREEN_ORIENTATION_SENSOR_LANDSCAPE` 全屏（竖屏短剧仍保持竖屏全屏），进度条最右侧新增一键「全屏 / 竖屏」按钮，随时手动锁定切换。
  - `TvBoxPlayerActivity` 与 `IptvPlayerActivity` 统一启用 `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES` 并监听 `WindowInsets`（`systemBars() | displayCutout()`），视频画面延伸至挖孔/刘海边缘，控制栏与标题信息安全避开状态栏与底部手势条。
- **点击视频显示完整影片与实时播放信息**（`TvBoxPlayerActivity.java`、`TvBoxPage.jsx`）：
  - `TvBoxPage.jsx` 启动播放时完整透传 `typeName`、`vodYear`、`vodArea`、`vodRemarks`、`vodDirector`、`vodActor`、`vodContent` 元数据。
  - 顶栏改为宽敞两层排版（`外播` 迁至底栏次级芯片区）：第一行展示完整片名与集数、`详情`、`投屏`；第二行展示来源站、线路、实时分辨率、视频/音频编码与帧率（由 ExoPlayer `getVideoFormat()` / `getAudioFormat()` 实时生成），以及年份、地区、分类、更新状态与主演摘要。
  - 点击片名、顶部视频信息区或「详情」按钮弹出「影片与播放信息」可滚动浮层（完整导演、主演、剧情简介、实时分辨率/编码/声道/采样率/进度与一键切换比例）。
  - `topBar`/`bottomBar` 增加点击拦截防止误关控制栏；TV 端同步放开鼠标/触摸单击画面显示/隐藏视频信息栏，遥控器 `INFO` / 上下键可在不暂停的情况下唤出视频信息栏。

## 验证

- 离线单测与门禁：
  - `android/tests/run-tvbox-core-tests.sh`（`TvBoxCoreTest`）：**101 / 101 通过**（新增 `PlayerGestures.computeSurfaceSize()` 横屏适应、20:9 铺满、竖屏短剧与非方像素比 SAR 校验）。
  - `npm run check:android`：**62 / 62 通过** + `ANDROID_PROJECT_OK`；`scripts/check-android-browser-receiver.mjs`：**9 组 / 48 项通过**。
  - `lintVitalPhoneRelease`、`lintVitalTvRelease` 零报错；`compileTvNativeDebugJavaWithJavac` 确认 `tvNative` 零改动；`main/AndroidManifest.xml`（`usesCleartextTraffic="false"`）与 `network_security_config.xml` 零改动。
  - 6 个 `0.13.9` 兼容签名正式包经 `check-android-release.mjs --compatible-with`（对比 `0.13.8` 同端正式包）均 **10 / 10 通过**，签名证书 `3a883cc4…53ab` 一致。
- 静音 `phone36`（Android 16）模拟器真机截图验收（《多喜一家人》`红牛资源 · hnm3u8`）：
  - 打开自动横屏全屏：`root=[0,0][2340,1080]`、`SurfaceView=[210,0][2130,1080]`（完整 `1920×1080`）；切换「铺满」后 `SurfaceView=[0,0][2340,1080]` 100% 无黑边铺满。
  - 点击画面弹出完整两层顶部视频信息栏，点击「详情」完整展示导演/主演/剧情简介与实时 `1920×1080 / H.264 / AAC · 2ch · 48kHz` 参数。
  - 实测 `竖屏`（`[0,0][1080,2340]`，`SurfaceView=[0,866][1080,1474]`）↔ `全屏`（`[210,0][2130,1080]`）往返切换均即时满屏无残留。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.9/code132（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.9/Hongguo-0.13.9-phone-release-compatible-arm64-v8a.apk) | `463db7af5a5dcd2cbae8dbe6f454cda9812fb72b782849b9be02ae6ac465d230` | 6613256 |
| [phone 0.13.9/code132（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.9/Hongguo-0.13.9-phone-release-compatible-armeabi-v7a.apk) | `bb808f64ed4e8954b2c5fc11423c02ef87ba73873d6573c22d1c488459fe8ec8` | 6752273 |
| [phone 0.13.9/code132（通用多架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.9/Hongguo-0.13.9-phone-release-compatible.apk) | `7f1be7b182ac607e6e191aeabd1cd6e094556a365dfd1193a7c1f9f263618fdc` | 8525324 |
| [tv 0.13.9/code132（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.9/Hongguo-0.13.9-tv-release-compatible-arm64-v8a.apk) | `fb2933c90ac935f67e8a10548e61359f6a05c6d48d116775634971fdb84fb9ae` | 6606308 |
| [tv 0.13.9/code132（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.9/Hongguo-0.13.9-tv-release-compatible-armeabi-v7a.apk) | `0fec6890bef656abd5571a2a60d38840889510121b9a0f74a35a361b963cdc1a` | 6745329 |
| [tv 0.13.9/code132（通用多架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.9/Hongguo-0.13.9-tv-release-compatible.apk) | `17f2173f2ab5f25cdda11f9c99bb1a2f72887490df6258238f4f9680e4a29f68` | 8518376 |

全部 6 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物完全一致。

## 限制

- 原生电视版 `tvNative` 本轮无改动，维持 `0.1.42 / code 43`。

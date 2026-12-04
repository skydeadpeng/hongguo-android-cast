# Android 0.13.19（phone / tv）发行记录（2026-12-04，IPTV Media3/EPG/隐藏、TVBox 弹幕/同名聚合、画中画/锁屏/定时与封面流式代理）

冻结源码：`128aa05`（标签 `v0.13.19`，手机与 TV WebView 提版至 `0.13.19 / code 142`）。本轮共构建 6 个兼容签名正式包（手机 3 包、TV WebView 3 包），均通过 `lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease`、`aapt`、`apksigner` 与 `ANDROID_RELEASE_OK (10/10)` 校验（兼容证书 `3a883cc4…53ab`）；原生电视版 `tvNative` 维持 `0.1.46 / code 47` 不变。

## 核心改动

- **IPTV 电视直播升级与 EPG 电子节目单（`IptvPlayerSurface`、`IptvExoSurface`、`IptvEpgEngine`、`IptvParser`、`IptvStore`、`IptvPlayerActivity`、`IptvPage.jsx`）**：
  - 手机与 TV WebView 直播播放表面切换至 Media3 ExoPlayer（`IptvExoSurface`，仅连本地 `IptvMediaProxy` 回环维持全局 `usesCleartextTraffic="false"`，开启编解码回退、约束放宽与多音轨选择）。
  - 新增 8 秒首帧看门狗、14 秒播中卡顿看门狗、单线路重连、工作线路自动记忆、比例模式持久化、频道手动隐藏与回收站恢复、TV 遥控器 `0–9` 数字换台 OSD；手机端清单声明 `IptvPlayerActivity` 为 `sensorLandscape` 避免切屏二次旋转开销。
  - 新增纯 Java 双协议 EPG 引擎 `IptvEpgEngine`：支持 DIYP JSON（内置国内默认源）与 XMLTV（`.xml` / `.xml.gz` 自动探测 GZIP 解压），内置频道名归一化（如 `CCTV-1 综合 HD` ↔ `cctv1`）、跨零点节目处理、128 频道 4 小时 LRU 缓存；自动解析 M3U 头部 `url-tvg`/`x-tvg-url` 与 `tvg-id`，支持订阅管理页开关/自定义地址（含 `{name}`/`{ch}`/`{date}` 占位符与回环 SSRF 拦截），并在播放器顶栏、TV 换台 OSD 与「节目单」弹窗展示当前/下个节目与当日节目表。
- **TVBox 弹幕系统、跨源同名聚合与播放加固（`TvBoxDanmakuClient`、`DanmakuOverlay`、`TvBoxParserResolver`、`TvBoxPlayerActivity`、`TvBoxStore`、`TvBoxPage.jsx`）**：
  - 复用现有 `DanmakuOverlay` 接入 TVBox 弹幕系统：支持解析接口返回 `danmaku`/`danmu`/`dm`/`barrage` 及自定义接口模板（`{title}`/`{ep}`/`{url}`），兼容 B 站/弹弹play XML（`<d p="...">`）与 DPlayer/弹弹play JSON，按 500ms 窗口去重；播放器支持弹幕开关、字号/透明度、±5 秒时间轴偏移（±600s 内）、重拉与画中画自动隐藏。
  - 全站搜索新增本地搜索历史标签（最多 12 条，可一键清空）与「同名合并」开关（多站源同名结果聚合成单卡并显示「N 站源」，点击弹出选源弹窗并接入 TV 返回键逐层关闭）。
  - `TvBoxPlayerActivity` 加固解码回退/缓冲策略、新增线路失败自动切换、投屏期间接管底部进度条、登记活播防更新打断、`onSaveInstanceState` 恢复与 10 秒定期进度落盘、历史单条删除并修正预置源文案。
- **三端播放器统一能力与局域网伴侣（`PlayerPipHelper`、`PlayerSleepTimer`、`PlayerActivity`、`TvBoxLanPushServer`、`TvBoxBridge`）**：
  - 红果短剧、IPTV、TVBox 三套播放器统一接入画中画（PiP，比例钳制在 `[1/2.35, 2.35]`）、锁屏防误触与睡眠定时关闭（15/30/60 分钟或播完当前集）。
  - 局域网伴侣页新增 IPTV 推送、EPG 配置、向当前播放视频实时推弹幕，以及 IPTV + TVBox 非敏感数据一键 JSON 备份与恢复（严禁导出网盘 Cookie/Token 或自动开启 `allowJar`）。
- **低内存封面代理、TV 30 集分组与手机底栏精简（`NativeBridge`、`MainActivity`、`App.jsx`、`HongguoApplication`）**：
  - 移除 `homeFeed` 阻塞下载与 Base64 内联，改为 `MainActivity.shouldInterceptRequest` 对官方字节系封面域名透明按需转码（≤480px JPEG），底层使用共享 `OkHttpClient`（HTTP/2 复用、`NetworkGuard.sourceAddresses` Fake-IP DoH 解析、5 分钟域名缓存）与有界 LRU 缓存（TV 4 MB / 手机 6 MB），支持 `onTrimMemory`/`onLowMemory` 自动回收。
  - TV 详情页启用 30 集遥控器分组芯片（`1–30 集` / `31–60 集`…）；手机端开启 TVBox 时自动折叠重复底栏「搜索」保持 6 项舒适布局并常驻顶栏搜索入口；`HongguoApplication` 对 `tvNative` 跳过未使用的 `SourceService` 启动初始化。

## 验证

- **离线单测与三端构建校验全绿**：
  - `npm run build:android:ui && npm run check:android`：**62/62 通过**（`ANDROID_PROJECT_OK phone+tv native_bridge independent_source iptv_bridge_parity`）。
  - `bash android/tests/run-iptv-tests.sh`：**417/417 通过**（含新增 28 项 EPG 用例）。
  - `bash android/tests/run-tvbox-core-tests.sh`：**113/113 通过**（含新增 9 项弹幕与模板/SSRF 用例）。
  - `bash android/tests/run-player-hud-tests.sh`（84 + 65）、`run-update-checkpoint-tests.sh`（38）、`run-source-cast-tests.sh`（44 + 5）、`run-cover-variant-tests.sh`（12）、`check-android-browser-receiver.mjs`（48）、`check-android-source-proxy.mjs` 全部通过。
  - `lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease` 及 6 个安装包 `ANDROID_RELEASE_OK (10/10)` 全部零报错通过。
- **双静音模拟器真实素材端到端验收**（`phone36` API 36 + `tv34_dpad` API 34，均 `-no-audio` 启动且确认 `STREAM_MUSIC = 0`，非彩条真实内容，验收后已安全关机）：
  - **实测发现并当场修复的 3 项问题**：① 修复 `NativeBridge.downloadCover` 在 Fake-IP/并发首屏下裸 `HttpURLConnection` 超时导致的发现页「暂无封面」，升级为共享 `OkHttpClient` + `NetworkGuard.sourceAddresses` DoH + 5 分钟域名缓存后首屏及续看首卡均正常高清出图；② 修复 `IptvPage.jsx` 中误插入 `loadState` 内的重复 Hook 导致直播页卡在读取状态；③ 在 `phone/AndroidManifest.xml` 为 `IptvPlayerActivity` 预声明 `sensorLandscape` 消除切屏二次旋转开销。
  - **手机版（`phone36`）**：热播榜与续看封面全彩清晰加载；随机选取真实短剧《万妖图录传第十五季》第 1 集流畅出画面播至 `00:24 / 01:12`，锁屏防误触与解锁浮钮正常；IPTV 自动拉取 330 台，进入 `IptvPlayerActivity` 正常加载 Media3 与完整底/顶控制栏；开启 TVBox 后底栏精简为 6 项并保留顶栏搜索；导入「精选直连仓」20 站后全站搜呈现「✓ 同名合并」与 `2 站源` 聚合卡；真实影片《去你的岛》（`红牛资源 · hnm3u8`）在 `TvBoxPlayerActivity` 全屏横屏流畅播至 `01:06 / 1:58:41`（`1920×800 · H.264 · AAC`），横屏控制栏含弹幕/定时/锁屏/小窗清晰无遮挡，全程零崩溃。
  - **电视版（`tv34_dpad`）**：大屏深色主题封面正常出图；《初见玫瑰》（78 集）详情页正常展示遥控器 `1–30 集 / 31–60 集 / 61–78 集` 分组芯片；IPTV 330 台 `CCTV3` 经 Media3（`IptvExoSurface`）2.2 秒极速全屏出画面，遥控器按数字键 `1` + `2` 即时弹出 `012 风云剧场 · 央视频道 · 线路 1/1` 数字换台 OSD，全程零崩溃与零 ANR。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.19/code142（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.19/Hongguo-0.13.19-phone-release-compatible-arm64-v8a.apk) | `181a90848fab30f640bf02a15456418f6c196467ab7d60c7e88f26e825071fd5` | 6702012 |
| [phone 0.13.19/code142（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.19/Hongguo-0.13.19-phone-release-compatible-armeabi-v7a.apk) | `0d6b741a4fba9e2f862d77ffc7c122b78a4ca5809031d4e97030e841df5ad011` | 6841029 |
| [phone 0.13.19/code142（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.19/Hongguo-0.13.19-phone-release-compatible.apk) | `53b014f51dce070c06f5ea02e0f93844fc9f9cfa74d6e02f7cec5411f7c648d8` | 8614080 |
| [tv 0.13.19/code142（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.19/Hongguo-0.13.19-tv-release-compatible-arm64-v8a.apk) | `c3a195996bafef8622f63fd8f4eb0a7c466b2d867b94cacf141ded400ca5d726` | 6693132 |
| [tv 0.13.19/code142（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.19/Hongguo-0.13.19-tv-release-compatible-armeabi-v7a.apk) | `d92f8000ad1017155480a7f894346b349c625526e825a49f8311bc4c1ecfdb8f` | 6832153 |
| [tv 0.13.19/code142（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.19/Hongguo-0.13.19-tv-release-compatible.apk) | `ab141a63f53d2d187f27572c4861ed3476c8e6c5be67a74ae3772586adcbc6f7` | 8605200 |

全部 6 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物及 `android/update-phone.json`、`android/update-tv.json` 完全一致；`android/update-tvnative.json` 维持 `0.1.46` 不变。

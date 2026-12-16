# Android 手机 / TV WebView `0.13.32` 与原生 TV `tvNative 0.1.55` 联合发行记录（2026-12-16）

## 发行标识

- **冻结源码提交**：`2e8550a`
- **发布仓库**：`skydeadpeng/hongguo-android-cast`
- **手机版 & TV WebView 版**：`0.13.32`（`versionCode = 155`，`minSdk = 26`，标签 `v0.13.32`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.13.32
  - 更新清单：`android/update-phone.json`、`android/update-tv.json`（均含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段）
- **原生 TV 版（无 WebView）**：`0.1.55`（`versionCode = 56`，`minSdk = 21`，标签 `v0.1.55`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.1.55
  - 更新清单：`android/update-tvnative.json`（`minSdk = 21`，含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段；Android 4.2–4.4 老设备由 `UpdatePolicy` 自动保留在 `0.1.48`）
- **签名证书**：沿用兼容证书（SHA-256 `3a883cc41a4ce34b462a8c12c0d289e6c985d3e2c0d6ecf2b516b5cc75e353ab`），各端设备可直接覆盖升级并完整保留本机数据。

## 核心改动

### 一、TV 版旋转画面与窄竖屏控制栏自适应（GitHub Issue #25）
1. **背景**：低版本 Android 手机安装 TV 版后固定为横屏，无法旋转为竖屏全屏观看竖版短剧。
2. **方案**：
   - `PlayerOptions` 新增原子布尔偏好 `tvPortrait`（默认 `false` 保持电视横屏），新增 `TvPlayerOrientation` 共享方向控制器（兼容固定 HDMI 电视无法物理旋转时二次点击平滑复位）。
   - 在 `PlayerActivity`、`VlcSoftLayer`、`Media3VodLayer`、`TvBoxPlayerActivity` 与 `IptvPlayerActivity` 五套播放界面顶栏均提供「`竖屏 / 横屏`」切换按钮，并在原生 TV「设置 → 播放 → 播放画面方向」与 TV WebView「关于 → 播放画面方向」提供全局默认竖屏开关。
   - `PlayerActivity` 在窄竖屏（`< 560dp`）下自动将 TV 底栏折为上下两排防止挤爆裁切，并对带触摸屏的 TV 安装包放开单指点击显隐、双击暂停、滑动进度/音量/亮度与长按 2× 倍速手势。

### 二、修复 Android 5.0 TVBox 闪退并支持在「设置」页直接自定义接口（GitHub Issue #26）
1. **根因确认**：
   - 经对 `tvNativeRelease` DEX 字节码与 `api-versions.xml` 全量扫描，`TvBoxStandardSite.home()` 调用了 API 24 的 `java.util.concurrent.CompletableFuture.supplyAsync(...)`（`desugar_jdk_libs` 不覆盖该类）。Android 5.0–6.0（`API 21–23`）设备首次导入内置「精选直连仓」或任意苹果CMS JSON 站源后触发 `NoClassDefFoundError`（继承自 `Error`，逃逸出 `catch (Exception)`）直接闪退，且因 `activeSiteKey` 已落盘导致后续每次点 TVBox 立即重复崩溃。
   - 此外，Android 5.0–7.1（`API < 26`）的 `DexClassLoader` 仅读取主 `classes.dex` 而忽略多 DEX 社区 `.jar` 爬虫内的 `classes2.dex`，且第三方爬虫调用高版本系统 API 抛出的 `LinkageError` 未被后台线程拦截。
2. **修复方案**：
   - `TvBoxStandardSite.home()` 移除 `CompletableFuture`，改用兼容 API 21 的守护线程池 `HOME_DETAIL_POOL` + `Future<JSONObject>`；`TvBoxJarLoader.buildCompatDexPath()` 在 `API < 26` 自动将多 DEX `.jar` 拆包为只读单 DEX 子包拼接加载；`TvBoxEngine`、`TvUi`、`TvBoxNativeActivity`、`TvBoxDetailActivity`、`TvBoxPlayerActivity` 与 `TvBoxBridge` 全链路捕获 `Throwable` / `LinkageError` 并转为友好中文提示；新增 `TvNativePrefs.beginTvBoxSiteLoad` / `finishTvBoxSiteLoad` 启动闪退自愈守卫（连续异常自动进入安全恢复模式）。
   - **设置页直接自定义 / 重置接口**：在原生 TV `TvNativeActivity`「设置 → 扩展功能」常驻新增「**TVBox 接口配置（自定义 URL / 切换 / 重置）**」（由 `TvSyncHelper` 驱动），在 WebView `App.jsx`「关于 → TVBox 订阅与自定义接口」同步新增自定义单仓/多仓 URL 输入、免 Jar 直连仓导入、已存接口切换/删除与 `TvBoxStore.resetConfigs()` 一键清空接口与缓存（保留收藏与历史），无需先进入 TVBox 即可配置。

### 三、修复手机端小窗（画中画 PiP）自动播放下一集停止问题（GitHub Issue #27）
1. **根因确认**：
   - Android 8.0+ 进入画中画小窗悬浮态时，系统会调用 `Activity.onPause()`（处于 `STARTED` 可见态而非 `RESUMED`），仅在展开全屏时才调用 `onResume()`。`PlayerActivity.onPause()` 将 `active` 置为 `false`，导致当前集播完自动切入下一集 `onPrepared` 时 `if (active && !userPaused) video.start();` 不成立，下一集停在首帧直至打开全屏才继续播放。
2. **修复方案**：
   - `PlayerPipHelper` 新增 `isVideoPlaybackForeground(resumedActive, activityStarted, inPip, enteringPip)`、`shouldPauseOnActivityPause(...)`、`shouldResumeOnActivityStartInPip(...)` 与 `updateAspectRatio(...)`。
   - `PlayerActivity` 在小窗可见态（`started && (isInPipMode() || enteringPip)`）下保持下一集 `onPrepared` 自动开播、无缝切清晰度、每 15 秒观看进度持久化、准备/缓冲超时看门狗及 `805` 硬解黑屏降级激活；小窗锁屏熄屏（`onStop()`）时静音暂停，亮屏解锁回到小窗（`onStart()`）时自动恢复播放。
   - `Media3VodLayer` 补齐手机端「小窗」按钮与小窗态控制栏静默隐藏，`TvBoxPlayerActivity` 与 `IptvPlayerActivity` 同步加固 `enteringPip` 过渡防误停、`onStart()` 亮屏复播及小窗切集防误旋转与 HUD/OSD 抑制。

## 产物与 GitHub Releases 公开 API 回读核对（8/8 一致）

| 通道 / 标签 | 文件名 | 字节数 | 本地与 GitHub API 服务端 SHA-256 |
| --- | --- | ---: | --- |
| `phone` (`v0.13.32`) | `Hongguo-0.13.32-phone-release-compatible.apk` | `8,971,451` | `d48b4f37a559650b8f01114c23839b21ad55065d1770efe009d5e001d99b3ca7` |
| `phone` (`v0.13.32`) | `Hongguo-0.13.32-phone-release-compatible-arm64-v8a.apk` | `7,059,379` | `1a2f4949e55bb8576ca0e817aca642bd9023d2a4640e4d1ec02a04239fc47b07` |
| `phone` (`v0.13.32`) | `Hongguo-0.13.32-phone-release-compatible-armeabi-v7a.apk` | `7,198,400` | `fde51f60e0846c39bf9dd1fc50fe1f60f8611710eac632d52feb187ac20a10f7` |
| `tv` (`v0.13.32`) | `Hongguo-0.13.32-tv-release-compatible.apk` | `8,963,259` | `05848046589dbb982af7aba10ec936361b0adeea7deb3119905283d65c295740` |
| `tv` (`v0.13.32`) | `Hongguo-0.13.32-tv-release-compatible-arm64-v8a.apk` | `7,051,187` | `c8b38cbfe524b6ba6d54fed02f880960aebe36e42864dff6b09e4f0c5bdab13e` |
| `tv` (`v0.13.32`) | `Hongguo-0.13.32-tv-release-compatible-armeabi-v7a.apk` | `7,190,208` | `65c83bdab26c8beb83a60617eb588550d2798f759a85d31731c19ea222fa79bf` |
| `tvNative` (`v0.1.55`) | `HongguoNative-0.1.55-tvNative-release-compatible-arm64-v8a.apk` | `28,504,016` | `de68c6c185cad9d4bc8d6d52b665783a11a86821c55f6d5d4ba99bdc459e69cb` |
| `tvNative` (`v0.1.55`) | `HongguoNative-0.1.55-tvNative-release-compatible-armeabi-v7a.apk` | `28,296,827` | `203186b1d5e3d075f62143891133354eabb559101ca769cb82d2d356566481da` |

## 验证汇总

- **离线单测与真实回调契约**：
  - `PlaybackAutoplayActivityTest`（11 组 / 30 项，含画中画 `PAUSED + STARTED` 多集无缝连播与锁屏 `started=false` 静音守卫生产回调验证）
  - `PlaybackProgressHarness`（10 组 / 25 项，含画中画 15s 进度持久化生产回调验证）
  - `PlaybackFailureActivityTest`（24 组 / 84 项）、`BackgroundAudioPolicyTest`（62/62）
  - `TvBoxCoreTest`（含 `TvBoxStandardSite` 零 `CompletableFuture` 字节码断言、API 21 多 DEX `.jar` 拆包、`LinkageError` 转换、`TvBoxStore.resetConfigs()` 隔离重置与 `PlayerPipHelper` 状态机断言）
  - `TvPlayerOrientationTest`（含横竖屏切换持久化、固定 HDMI 复位、窄竖屏两排阈值与 TVBox 启动崩溃自愈守卫）+ `PlayerOptionsTest`（165/165）
  - `npm run check:android`（67/67 + `ANDROID_PROJECT_OK`）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）
- **DEX 字节码 API 21 审计与安装包校验**：
  - `tvNativeRelease` 合并后 DEX 经 `dexdump` + `api-versions.xml` 扫描确认应用类 `CompletableFuture` 引用数为 `0`，无未受 `SDK_INT` 保护或未脱糖的高版本 API 调用。
  - `lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease` 零错误通过；6 个手机/TV 包通过 `check-android-release.mjs` 实包核验，全部 8 个包通过 `apksigner verify`、`aapt dump badging` 与 GitHub 公开 Releases API 服务端 SHA-256 摘要及字节数 8/8 一致性校验。

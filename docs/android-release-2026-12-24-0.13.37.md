# Android 手机版 `0.13.37` 发行记录（2026-12-24，修复鸿蒙 2.0 / Android 9–10 刘海屏浅色模式全屏白条，Issue #36）

## 发行标识

- **冻结源码提交**：`aef45d1`（`aef45d1df0960f884e7f1d2c85bb481c473487af`）
- **发布仓库**：`skydeadpeng/hongguo-android-cast`
- **手机版**：`0.13.37`（`versionCode = 160`，`minSdk = 26`，标签 `v0.13.37`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.13.37
  - 更新清单：`android/update-phone.json`（含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段）
- **TV WebView 版 & 原生 TV 版**：本轮无 TV 端行为变更，TV WebView 维持 `0.13.36`（`android/update-tv.json` 不变），原生 TV `tvNative` 维持 `0.1.60`（`android/update-tvnative.json` 不变）。
- **签名证书**：沿用兼容证书（SHA-256 `3a883cc41a4ce34b462a8c12c0d289e6c985d3e2c0d6ecf2b516b5cc75e353ab`），手机端可直接覆盖升级并完整保留本机数据。

## 核心修复（Issue #36）

1. **统一全屏沉浸式与刘海安全区控制器（`PlayerFullscreen`、`PlayerActivity`、`IptvPlayerActivity`、`TvBoxPlayerActivity`、`Media3VodLayer`）**：
   - 根因定位：华为 Mate 30 5G（`TAS-AN00`，`2340×1080` 顶部 `81px` 宽刘海）运行鸿蒙 2.0（底层 Android 10 / `SDK_INT = 29`）且处于系统浅色模式时，`Window.setDecorFitsSystemWindows(false)`（API 30+）不存在；此前 `applyImmersiveUi()` 漏设 `SYSTEM_UI_FLAG_LAYOUT_STABLE | SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION`，导致 `PhoneWindow` `mContentRoot`（`screen_simple.xml` `fitsSystemWindows="true"`）将 `android:id/content` 向内缩进 `81px` 并外露 `AppTheme` 的 `#F5F5F7` 浅色窗口底色，同时 `playerRoot` 的 `DisplayCutout` 监听又二次叠加 `81px` 顶栏/左栏偏移。
   - 新增 `PlayerFullscreen` 统一补齐 API < 30 的 `LAYOUT_STABLE | LAYOUT_FULLSCREEN | LAYOUT_HIDE_NAVIGATION | FULLSCREEN | HIDE_NAVIGATION | IMMERSIVE_STICKY` 与 API 30+ `WindowInsetsController`，在 `setContentView()` 前以及 `onResume`、`onConfigurationChanged`、`onWindowFocusChanged(true)` 全生命周期自动维持无边全屏；`IptvPlayerActivity` 补齐 API 28–29 `DisplayCutout` 安全区回调，`Media3VodLayer` 兼容解码层顶/底控制栏同步避让手机刘海区。
2. **独立纯黑 `PlayerTheme` 与厂商刘海兼容声明（`res/values*/styles.xml`、`AndroidManifest.xml`）**：
   - 新增独立纯黑 `PlayerTheme`（`windowBackground = #000000`、透明状态栏与导航栏、API 28+ `windowLayoutInDisplayCutoutMode = shortEdges`），并为三个播放器补充华为 `android.notch_support=true` 与小米 `notch.config=portrait|landscape` 声明，彻底隔离浅色模式 `#F5F5F7` 底色（`MainActivity` 不受影响）。

## 产物与 GitHub Releases 公开 API 回读核对（3/3 一致）

| 通道 / 标签 | 文件名 | 字节数 | 本地与 GitHub API 服务端 SHA-256 |
| --- | --- | ---: | --- |
| `phone` (`v0.13.37`) | `Hongguo-0.13.37-phone-release-compatible.apk` | `8,984,643` | `f2abecb0dd68bc8e9e4c091941c05659720ca2718fd25d2af993a01aa9b6aa9c` |
| `phone` (`v0.13.37`) | `Hongguo-0.13.37-phone-release-compatible-arm64-v8a.apk` | `7,072,575` | `872f45f97a3565da157fd82870e7e3b3af8583234e13e5e45e1ce833c2e56d95` |
| `phone` (`v0.13.37`) | `Hongguo-0.13.37-phone-release-compatible-armeabi-v7a.apk` | `7,211,596` | `7d71a110dee7a07f4b7d301f69e9aee98ff0349327f9972499e67b2abfa598f2` |

## 验证汇总

- **离线单测与静态门禁**：
  - 新增 `PlayerFullscreenTest`（47/47）与 `check-android-project.cjs` `player_fullscreen_cutout` 静态门禁；
  - `npm run check:android`（68/68）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）、`PlayerHudActivityTest` / `PlayerHudTest`、`IptvPlayerHudFocusTest`、`TvPlayerOrientationTest`、`PlaybackFailureActivityTest`、`PlaybackAutoplayActivityTest`、`PlaybackProgressTest`、`TvBoxCoreTest` 全绿。
- **洁净工作树构建与实包核验**：
  - 基于 `HEAD`（`a57d983`）洁净临时 worktree 仅合入本次修复并冻结 `aef45d1`，完成 `scripts/build-android.sh --phone-release-compatible`、三端 `lintVitalPhoneRelease` / `lintVitalTvRelease` / `lintVitalTvNativeRelease`（零错误）、3 个手机正式包 `check-android-release.mjs`（10/10）、`apksigner`、`aapt` 及 GitHub 公开 Releases API 服务端 SHA-256 摘要与字节数 3/3 一致性校验。
- **静音 API 29 刘海屏浅色模式真剧实测**：
  - 临时 AVD（Android 10 / `SDK_INT = 29`，`1080×2340`，`-no-audio` + `STREAM_MUSIC = 0`，开启顶部 `144px` `DisplayCutout` + `Night mode: no`）随机选取红果综合热播榜《持械入宋：第十二季》第 1–2 集真实缓存播放：竖屏 `android:id/content` 为 `[0,0][1080,2340]`、横屏为 `[0,0][2340,1080]`，弹窗关闭后自动恢复 `[0,0][2340,1080]`；竖屏顶部与横屏左侧 `144px` 刘海带浅色亮像素数均为 `0`，返回按钮单次避让刘海无二次偏移（测试后临时 AVD 与新装 API 29 镜像已清理）。

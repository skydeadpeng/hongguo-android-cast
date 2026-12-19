# Android 手机 / TV WebView `0.13.34` 与原生 TV `tvNative 0.1.57` 联合发行记录（2026-12-19）

## 发行标识

- **冻结源码提交**：`dc01c81`
- **发布仓库**：`skydeadpeng/hongguo-android-cast`
- **手机版 & TV WebView 版**：`0.13.34`（`versionCode = 157`，`minSdk = 26`，标签 `v0.13.34`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.13.34
  - 更新清单：`android/update-phone.json`、`android/update-tv.json`（均含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段）
- **原生 TV 版（无 WebView）**：`0.1.57`（`versionCode = 58`，`minSdk = 21`，标签 `v0.1.57`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.1.57
  - 更新清单：`android/update-tvnative.json`（`minSdk = 21`，含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段；Android 4.2–4.4 老设备由 `UpdatePolicy` 自动保留在 `0.1.48`）
- **签名证书**：沿用兼容证书（SHA-256 `3a883cc41a4ce34b462a8c12c0d289e6c985d3e2c0d6ecf2b516b5cc75e353ab`），各端设备可直接覆盖升级并完整保留本机数据。

## 核心改动

### 一、消除切集主线程同步落盘与缓存目录磁盘阻塞
1. **移除连播与手动换集主线程 `commit()` 阻塞**：
   - 此前 `PlayerActivity` 在自动连播完成回调（硬解 `onCompletionListener`、Media3/libVLC `onSoftEnded`、后台听剧 `audioOnlyPlayer`）与 `loadAtInternal` 连续两次执行 `persistProgress(..., true)`（主线程同步 `SharedPreferences.Editor.commit()`），在 TV 慢速 eMMC 闪存上易引发明显卡顿。
   - 现将跨集切换的 4 处进度写入统一改为异步 `apply()`（`flush = false`），同时在退出播放器、`onPause`、`onSaveInstanceState`、定时暂停与本剧播完仍保留同步 `commit()` 落盘保护。
2. **解耦缓存窗口推进与磁盘清理**：
   - `PlaybackCachePolicy.QueueWindow` 与 `PlaybackCache.QueueWindow` 新增 `moveToNoPrune(int)`，仅在内存中更新窗口坐标与标记过时传输、不在 UI 线程执行 `directory.listFiles()` / `file.delete()` / `fitBudget()`；`loadAtInternal` 改用 `moveToNoPrune(current)`，并将后台 `pruneCache()` 延至新集就绪（`onPrepared` / `launchSoftDecoder`）后执行，消除切集瞬间与缓存读取的锁竞争及闪存 I/O 争抢。
   - `PlayerActivity.resolver` 由单线程升级为 2 线程固定池，避免快速连切时新分集排队等待旧网络取消。

### 二、修复 Media3 / libVLC 软解缺失下集预取并实现跨集热实例复用
1. **补齐软解/兼容解码模式预取并修复缓存保护泄漏**：
   - 修复 `PlayerActivity.launchSoftDecoder` 此前从未调用 `schedulePrefetch(token)` 导致 Media3 兼容解码、libVLC 软解及 805 自动回落模式下每集都必须重新联网整集下载的问题；同时移除 `launchSoftDecoder` 中误调用的 `releaseCurrent()`，避免当前在播缓存文件失去保护。
2. **跨集复用已热身播放器与覆盖层（免销毁重建黑屏顿挫）**：
   - `SoftDecoder` 新增 `supportsReuse` / `switchMedia` 反射桥接，`Media3VodLayer` 与 `VlcSoftLayer` 完整实现 `switchMedia(uri, ua, referer, startAtMs, title, startHidden)`：同层连续切集时直接复用已初始化的 `ExoPlayer` / `LibVLC`、`SurfaceView` 与 `PlayerHud` 控制层，同步更新标题与上一集/下一集按钮可见性，保留上一集尾帧直至新集首帧渲染（`STATE_ENDED` / `EndReached` 改用 `hud.quiet()` 仅在真正退出 `stop()` 时 `hud.destroy()`；请求头变化时安全回落重建）。
   - `Media3VodLayer` 起播缓冲参数由 `1000ms / 2000ms` 调优至 `500ms / 1500ms`，缩短跨集起播首帧延迟。

## 产物与 GitHub Releases 公开 API 回读核对（8/8 一致）

| 通道 / 标签 | 文件名 | 字节数 | 本地与 GitHub API 服务端 SHA-256 |
| --- | --- | ---: | --- |
| `phone` (`v0.13.34`) | `Hongguo-0.13.34-phone-release-compatible.apk` | `8,974,075` | `fec7e9b6fa16c1b9081c81c4f94d1c1f8eecb174061030465029f77994ac5e58` |
| `phone` (`v0.13.34`) | `Hongguo-0.13.34-phone-release-compatible-arm64-v8a.apk` | `7,062,003` | `e6a8784a061d79ec93a5e51def62dd582c61b0900538d574ccd20d9c4b3fdf2a` |
| `phone` (`v0.13.34`) | `Hongguo-0.13.34-phone-release-compatible-armeabi-v7a.apk` | `7,201,024` | `2e701ae327d563232a48ee44afe1e73187096596f502c65c452d5db88dbda1d3` |
| `tv` (`v0.13.34`) | `Hongguo-0.13.34-tv-release-compatible.apk` | `8,967,943` | `8decea20cee132f0d7fddd388d6fbd93b6eafb0fc1d54ba0c8e97be31e81d65d` |
| `tv` (`v0.13.34`) | `Hongguo-0.13.34-tv-release-compatible-arm64-v8a.apk` | `7,055,871` | `b8cf7dd2917046549e9b87f20ff5ab211e4c2e97aa73e3ffd3657dce48fcda12` |
| `tv` (`v0.13.34`) | `Hongguo-0.13.34-tv-release-compatible-armeabi-v7a.apk` | `7,194,892` | `ee675ecda4bed40df9e39a2b4ed0b854e6df1ce2d658763ace79ce187ffca6a0` |
| `tvNative` (`v0.1.57`) | `HongguoNative-0.1.57-tvNative-release-compatible-arm64-v8a.apk` | `28,508,374` | `f61f97a0f35bb90025efa733499baa2a986aa7d31c13339a4de265fb0f400e75` |
| `tvNative` (`v0.1.57`) | `HongguoNative-0.1.57-tvNative-release-compatible-armeabi-v7a.apk` | `28,301,181` | `bb3bff00090f9b798e6d62bfa7b7fafcb8fa3b83da491e5fae0e5d74c51b3230` |

## 验证汇总与已知限制

- **离线单测与检查**：
  - `npm run check:android`（68/68 + `ANDROID_PROJECT_OK`）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）
  - `PlaybackProgressTest`（10 组 / 25 项）、`PlaybackCachePolicyTest`（453 项）、`CastCacheWindowTest`（11 组 / 187 项）、`SeasonQueueCacheTest`（54 项，含新增 `moveToNoPrune` 延迟清理校验）
- **构建与签名核验**：
  - `lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease` 零错误通过；手机/TV 6 个包通过 `check-android-release.mjs` 实包核验（`ANDROID_RELEASE_OK passed=10 failed=0`），全部 8 个包通过 `apksigner verify`、`aapt dump badging`、`generate-android-update.mjs` 与 GitHub 公开 Releases API 服务端 SHA-256 摘要及字节数 8/8 一致性校验。
- **已知限制**：本轮应用户要求在关闭安卓模拟器后直接打包发版，未在实机/模拟器完成端到端切集耗时实测；若在默认系统硬解（`VideoView`）仍感觉切集存在黑帧停顿，可在播放设置中切换为「Media3 兼容解码」以获得跨集热实例复用体验。

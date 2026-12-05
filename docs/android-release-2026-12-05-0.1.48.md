# Android 原生 TV 版 `tvNative 0.1.48` 发行记录（2026-12-05）

## 发行标识

- **冻结源码提交**：`d54163f`
- **发布仓库**：`skydeadpeng/hongguo-android-cast`
- **原生 TV 版（无 WebView）**：`0.1.48`（`versionCode = 49`，`minSdk = 17`，标签 `v0.1.48`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.1.48
  - 更新清单：`android/update-tvnative.json`（`minSdk = 17`，含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段）
- **手机 / TV WebView 版**：无改动，维持 `0.13.21`（`code 144`，`minSdk = 26`，`android/update-phone.json` 与 `android/update-tv.json` 不变）
- **签名证书**：沿用兼容证书（SHA-256 `3a883cc41a4ce34b462a8c12c0d289e6c985d3e2c0d6ecf2b516b5cc75e353ab`），覆盖升级不迁移不清理数据。

## 核心改动

### 一、修复 GitHub Issue #16（4 项老旧电视兼容问题）
1. **彻底移除 `java.nio.file` 依赖**（`LegacyFiles`、`RegisteredPlaybackModel`、`PlaybackCache`、`PlaybackCachePolicy`、`SdkDigestBridge`、`SdkPlaybackClient`、`SdkSigner`、`TabPlaybackSigner`、`TvDownloads`、`DownloadDeletion`、`AppUpdater` 等）：全链路改用 `java.io` 原子写与临时文件替换，修复 Android 6.0 / 7.x 老电视设备注册与缓存写盘失败。
2. **存储权限与私有目录自动降级**（`TvDownloads`、`LibraryStore`、`TvDetailActivity`、`MediaProvider`）：下载与离线播放前按需申请存储读写权限；当老电视外置存储拒写（`EACCES`）或未授权时自动落盘至应用内部私有目录并保证 `MediaProvider` 可读可播。
3. **修复暂停态修改倍速报错 `-38`**（`PlayerOptions`、`PlayerActivity`）：兼容小米 MiPlayer 等严格状态机，不对 `MEDIA_PLAYER_PREPARED`（state 8）状态重复调用 `pause()`；`API < 23` 跳过 `PlaybackParams` 调用避免 `NoClassDefFoundError`。
4. **修复单解码器电视切清晰度卡死 / `error 100`**（`PlayerActivity.singleDecoderSwitch()`）：`tvNative` 与 `API < 26` 切清晰度先完整停止并释放旧 `VideoView` 解码实例，再携带原播放进度与已确认倍速重新准备新档位，避免 Amlogic 等单实例硬解并发崩溃。

### 二、Android 4.2+（`minSdk 17`）全栈兼容与实测加固
1. **现代 TLS / ALPN `h2` / 根证书与 MultiDex 兼容栈**（`android/app/build.gradle`、`HongguoApplication`、`LegacyTlsCompat`、`res/raw/legacy_root_cas.pem`）：
   - 仅针对 `tvNative` 引入 `OkHttp 3.12.13`（API 9+）+ `Conscrypt 2.5.3` + `MultiDex 2.0.1` + 41 个内置公开现代根证书（`ISRG Root X1`、`DigiCert`、`GlobalSign` 等），在 Android 4.2–6.0 老设备补齐 TLS 1.2/1.3、ALPN `h2` 与证书校验；`phone`/`tv` 维持 `minSdk 26` 与 `OkHttp 4.12.0` 不变。
   - 新增 `/proc/cpuinfo` NEON/ASIMD 运行时探测（`LegacyTlsCompat.hasArmNeon()`），无 NEON 的早期 32 位 ARMv7 芯片自动跳过 `libconscrypt_jni.so` 与 `libvlc.so`，安全退化至 `Tls12SocketFactory` + 41 根证书校验，彻底避免 `SIGILL`。
   - 为 Android 4.2–4.4 AOSP `OpenSSLSocketImpl` 反射补齐非 IP 域名 `setHostname(host)`（SNI），修复裸 `SSLSocket` 通道握手失败。
2. **旧系统 UI、凭据保险箱与安装交接**（`src/tvNative/res/values*/styles.xml`、`OfficialAccountVault`、`AccountTokenVault`、`AppUpdater`、`TvUi`）：
   - 补齐 `Theme.Holo.NoActionBar` pre-21 暗色主题、`API < 23` Encrypt-then-MAC（AES-CBC + HMAC-SHA256）凭据持久化、`API < 24` 更新安装 `file://` 交接及全可达代码 `Closeable` 替换 `AutoCloseable`（`lintTvNativeRelease` 可达代码 `NewApi` 错误为 0）。
   - `minSdk 17` 启用原生库压缩打包后，单包体积由 ~47 MB 降至 **~23 MB**（缩减约 50%）。
3. **Android 4.4 / 5.0 播放器实测问题修复**（`PlayerActivity`、`SoftDecoder`、`VlcSoftLayer`）：
   - `PlayerActivity.attachPreparedListener` 分辨率不达标时改以 `main.post` 异步触发 `failCurrentMedia`，修复 Android 4.4 `VideoView$2.onPrepared` 同步释放引发的 `IllegalStateException`。
   - `adoptMedia` 阶段即保存 `adoptedMedia`（修复 `prepareAsync` 阶段报错无法切软解），`onError` 补充捕获 `extra == -38` / `Integer.MIN_VALUE`；`SoftDecoder.detachBrokenNuPlayer` 仅在 API 21–22 剥离报错 `VideoView.mMediaPlayer` 并交由守护线程释放，根治 Android 5.0–5.1 AOSP `NuPlayerDriver::reset()` 主线程 ANR 死锁。
   - `VlcSoftLayer` 在 `attachViews()` 后及 `SurfaceView.OnLayoutChangeListener` 中同步 `getVLCVout().setWindowSize(w, h)`，修复内置 `libVLC` 软解仅渲染在屏幕左下角 1/4 视口的问题。

## 产物与 GitHub Releases 公开 API 回读核对（2/2 一致）

| 通道 / 标签 | 文件名 | 字节数 | 本地与 GitHub API 服务端 SHA-256 |
| --- | --- | ---: | --- |
| `tvNative` (`v0.1.48`) | `HongguoNative-0.1.48-tvNative-release-compatible-arm64-v8a.apk` | `23,587,190` | `7be64ee95a3ef56f6c78f4dea02285c21389a141d857ac60030badcc0b610142` |
| `tvNative` (`v0.1.48`) | `HongguoNative-0.1.48-tvNative-release-compatible-armeabi-v7a.apk` | `23,231,969` | `ed28bc57433a977a5e66e8efb54d660dae63896b21e0026c61600d5a1c929905` |

## 离线测试与多版本模拟器静音实测验收

- **三端构建与离线单测**：
  - `assembleTvNativeRelease` / `lintVitalTvNativeRelease` / `assemblePhoneRelease` / `lintVitalPhoneRelease` / `assembleTvRelease` / `lintVitalTvRelease` 全通过，`lintTvNativeRelease` 对全部 `tvNative` 可达类 `NewApi = 0`。
  - `LegacyCompatTest`（35）、`PlayerOptionsTest`（145 + SDK35）、`AdaptiveQualityTest`（17）+ `AdaptiveActivityTest`（51）、`PlaybackFailureActivity`（76）、`PlaybackAutoplayActivity`（25）、`RegisteredPlaybackModelTest`（351 + JS 投影 + 调度）、`PreparedDownloadTest`（40）、`DownloadDeletionTest`（126）、`UpdatePolicyTest` + `UpdateResumeTest`（30）、`OfficialAccountFlowTest`（107 + 13）、`PlayerHudActivityTest`（84 + 65）、`generate-android-update.test.mjs`（32/32）、`npm run check:android`（62/62）全绿。
- **Android 4.2–14 多版本模拟器静音实测**（严格遵守 2026-10-29 规则：红果真实热播剧、全程 `-no-audio` 静音；验收后已彻底删除全部临时 AVD 与新装 Android 4.2–5.0 镜像）：
  - **Android 4.2.2（API 17 `armeabi-v7a` Dalvik）**：安装、MultiDex 拆包、Holo 首页渲染与无 NEON 保护通过（零 `SIGILL`/崩溃）。
  - **Android 4.4.2（API 19 `armeabi-v7a` Dalvik）**：SNI 修复后首页 12 部热播榜与封面出图、详情 187 集、`registered-identity.json`、`player/v1` (`http=200`)、第 1 集下载（5.24 MB `.mp4`）与播放降级零崩溃全部通过。
  - **Android 5.0.2（API 21 `arm64-v8a` ART + ASIMD）**：Conscrypt 2.5.3 原生加载、`register`/`warmup`/`player/v1` (`http=200`)、187 集详情、第 1 集下载（5.32 MB `.mp4`）、默认 `自动` 解码下 `(1, -38)` 自动无卡死回落全屏 `libVLC` 软解静音播放（1280×720 清晰出帧至 `00:08/01:12`）与返回零 ANR、检查更新 HTTPS 校验全部通过。
  - **Android 6.0（API 23 `arm64-v8a`）**：Conscrypt + ALPN `h2`、`registered-identity.json`、静音出画面播放、暂停态切 `1.25×` 倍速零 `-38`、单解码器先停后起切 `720p` (`1280×720`) 保留进度与倍速、第 1 集下载 3.07 MB 零 `EACCES`、检查更新全部通过。
  - **Android 14 TV（API 34 `arm64-v8a`）**：冷启动 311 ms、静音起播至 `00:58/01:12`、单解码器切 `720p` 保留 `00:58`、第 1 集下载 3.07 MB 全部通过。

## 已知边界

- 极早期无 NEON 指令集的 32 位 ARMv7 芯片（Android 4.2–4.3）为避免 `SIGILL` 会安全跳过 Conscrypt 与 `libVLC`，此时 HTTPS 加密套件受设备原厂 OpenSSL 限制；具备 NEON 的主流 Android 4.2+ 电视/盒子（含 4.4/5.0/6.0+）均正常启用 Conscrypt 2.5.3 与内置 `libVLC` 软解。
- `API < 23` 系统不提供 `MediaPlayer.PlaybackParams`，倍速控制保持 1× 原速不报错。

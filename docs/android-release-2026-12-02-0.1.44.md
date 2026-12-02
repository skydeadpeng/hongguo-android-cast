# Android Native TV（tvNative）0.1.44 发行记录（2026-12-02，红果 7.4.5.32 V5 取源恢复）

冻结源码：`46e9968`（标签 `v0.1.44`，在 `0.13.12` 红果取源修复基础上单独为原生电视版 `tvNative` 提版至 `0.1.44 / code 45`，`minSdk 23` 覆盖 Android 6.0+ 低版本与 32 位电视）。本轮发布 `arm64-v8a` 与 `armeabi-v7a` 共 2 个兼容签名正式包，均在冻结源码上构建并通过 `lintVitalTvNativeRelease`、`aapt2` 与 `apksigner` 证书校验（`3a883cc4…53ab`）。

## 内容

- **恢复红果短剧全集取源（纯 Java V5 `7.4.5.32` + Medusa `field21 = 312`）**：
  - 共享 `PlaybackSignerV5.java`、`RegisteredPlaybackModel.java` 与 `AppMediaSource.java` 修复：由 `7.4.5.32 + field21 = 312` 五级梯子（`preload/v1` 主 `reading.snssdk.com` / 备 `sinfonlineb`、`device_level = 4` → `player/v1` `sinfonlinea`、`device_level = 1` → `video_tab` 主 `sinfonlineb` / 备 `hl`）领衔取源，360P–1080P 全档稳定返回兼容片源，不再依赖 `arm64` SDK 或旧版 `7.4.3.32` 协议，低版本 Android 6.0+ 与 32 位电视均可秒级取源并配合内置 libVLC 软解播放。
  - 修复 `AppMediaSource.decode()` 漏读 `video_meta.codec_type` 回退。
  - 确认 `coreLibraryDesugaring`（`desugar_jdk_libs:2.1.5`）已将 `java.util.Base64` 等 API 26+ 调用完整脱糖为 `j$.util.Base64`，保持 `minSdk 23` 兼容且不引入 TVBox 额外依赖。

## 验证

- 复用 `0.13.12` 同源全量离线单测（`RegisteredPlaybackModelTest` 30 组 / 334 项、`AppEpisodeListTest` 92 项、`SdkPlaybackVectorsTest` 77 项、`AppMediaSourceTest` 32 项、`EpisodeResolverTest` 347 项、`PlaybackProgressHarness` 24 项）与真实线上多集取源、真实下载 `CencDecryptor.decryptInPlace` 解密及 `ffprobe` / `ffmpeg` 解码校验。
- `lintVitalTvNativeRelease` 零报错；`generate-android-update.mjs --device tvnative` 通过两份分架构包的 `aapt2 dump badging`（`packageName=io.github.jackotom.hongguo.android.tvnative`、`versionCode=45`、`versionName=0.1.44`、`minSdk=23`、非调试版）与 `apksigner verify` 兼容证书一致校验。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [tvNative 0.1.44/code45（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.1.44/HongguoNative-0.1.44-tvNative-release-compatible-arm64-v8a.apk) | `7f6bba80fc1643441c2d519f9423735a4fea9d247b97831984c5f106b2f18caa` | 48451622 |
| [tvNative 0.1.44/code45（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.1.44/HongguoNative-0.1.44-tvNative-release-compatible-armeabi-v7a.apk) | `6abed71cf6cafa911201921cb7315922a09d58b39cec03d6751bc242b6072d2f` | 44691076 |

两份资产均已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物及 `android/update-tvnative.json` 完全一致。

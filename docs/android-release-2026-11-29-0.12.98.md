# Android 0.12.98 发行记录（2026-11-29，32 位电视/手机 64 位内核子进程 SDK 取源）

冻结源码：`666b085`（合入 32 位静态 arm64 子进程 SDK 摘要方案并提版 `0.12.98 / code 121`）。6 个安装包均在冻结源码上构建并通过兼容证书校验。`tvNative` 本轮无改动，维持 `0.1.42 / code 43`。

## 内容

- **32 位电视 / 手机接入 SDK 取源路线**（`sdk_exec.c`、`SdkDigestBridge.java`、`SdkPlaybackClient.java`、`HongguoApplication.java`、`build.gradle`）：
  - 针对常见 32 位 Android 系统 + 64 位 ARMv8 内核（`armv8l`，如 TCL Android 11 电视）无法在 32 位进程内直接映射 AArch64 `libmetasec_ml.so`、导致回退旧签名接口全部返回空体（`http=200 bytes=0`）的问题，新增静态编译的 AArch64 摘要子进程程序 `libhongguo_sdkx.so`（422 KB），随 `lib/armeabi-v7a/` 打包并开启 `useLegacyPackaging = true`（`extractNativeLibs=true`），安装时自动解压至 `nativeLibraryDir`。
  - `SdkDigestBridge` 优先加载 64 位进程内 `libhongguo_sdk.so`；32 位环境（或 64 位设备运行 32 位包）检测内核 `armv8/aarch64/arm64` 且 `libhongguo_sdkx.so` 可执行时，自动切换至独立子进程通过 `stdin/stdout` 协议完成镜像加载与摘要调用，并保留超时看门狗与故障自动降级。
  - `universal` 兼容包同时包含 `lib/arm64-v8a/libhongguo_sdk.so` 与 `lib/armeabi-v7a/libhongguo_sdkx.so`，可直接在 32 位与 64 位 ARM 设备安装；分架构清单 `abis` 精确匹配 `arm64-v8a` 与 `armeabi-v7a`。

## 验证

- 离线单测：`run-registered-playback-model-tests.sh`（77 组 SDK 向量、321 项注册模型检查、39 项素材检查）、`npm run check:android`（56/56）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）、`:app:buildSdkExec`、`:app:lintVitalPhoneRelease`、`:app:lintVitalTvRelease` 全部通过。
- 实机内核实测（TCL Android 11 电视，`armv8l` Cortex-A55 32 位系统）：静态 AArch64 `sdk_exec` 在电视内核加载真实 4.5 MB `libmetasec_ml.so` 并调用摘要核心，`memfd`（`carrier=1`）与 `ashmem`（`carrier=0`）均返回 `status=0` 及一致 20 字节摘要。
- 模拟器验收（`phone36`，静音 `-no-audio` + `STREAM_MUSIC=0`）：`arm64-v8a` 包正常初始化 `HongguoSDK: bridge state=1` 与 `ready`。
- 发行校验：手机与 TV 共 6 个安装包 `check-android-release.mjs --compatible-with` 对比 `0.12.97` 各 10/10，签名证书 `3a883cc4…53ab` 一致，全部包含 `android:extractNativeLibs=true`。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.12.98/code121（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.98/Hongguo-0.12.98-phone-release-compatible-arm64-v8a.apk) | `9cc1a29a210d2b83996036c8c5782cf56b0acf9613afc84fc4ca888c6bca5132` | 2762250 |
| [phone 0.12.98/code121（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.98/Hongguo-0.12.98-phone-release-compatible-armeabi-v7a.apk) | `6cd8f8838fc31a294be6d9b1fb96189e5867898cde20303a36230dc91c51a730` | 2949317 |
| [phone 0.12.98/code121（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.98/Hongguo-0.12.98-phone-release-compatible.apk) | `46e45da79b8f7ae1c021cdf4035d9b72b13a4c1dd764a06aad8ed31f7fbfc832` | 2958242 |
| [tv 0.12.98/code121（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.98/Hongguo-0.12.98-tv-release-compatible-arm64-v8a.apk) | `f8ff933ede26d4c665428743c5c8c9ee5a72cb0890fa1c9fc28bb74b6db8c173` | 2759946 |
| [tv 0.12.98/code121（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.98/Hongguo-0.12.98-tv-release-compatible-armeabi-v7a.apk) | `6414af1d88dad62375f994320c680e331d586ff12fe56436133cb176e6865d1e` | 2947017 |
| [tv 0.12.98/code121（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.98/Hongguo-0.12.98-tv-release-compatible.apk) | `b282605b01a010c64b0b20c367ace7716f2e10cfef9d0a1414e0219bbd103f2d` | 2955942 |

全部 6 个包均已匿名整包下载回读，SHA256 与冻结构建产物一致。

## 限制

- 纯 32 位内核（非 `armv8l`/ARMv7 硬件）无法执行 AArch64 子进程，仍按既有逻辑回退旧签名梯子。
- 32 位 TCL 电视实机因 TCL `pmStrategy` 拦截静默 `adb install` 且媒体中心隐藏本地 APK，将通过本版 OTA 升级后于电视实机验收应用内 `untrusted_app` SELinux 下的端到端播放。
- 原生电视版 `tvNative` 暂未合入该 32 位子进程适配，仍维持 `0.1.42`。

# Android 手机 / TV WebView `0.13.28` 与原生 TV `tvNative 0.1.51` 联合发行记录（2026-12-09）

## 发行标识

- **冻结源码提交**：`e173763`
- **发布仓库**：`skydeadpeng/hongguo-android-cast`
- **手机版 & TV WebView 版**：`0.13.28`（`versionCode = 151`，`minSdk = 26`，标签 `v0.13.28`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.13.28
  - 更新清单：`android/update-phone.json`、`android/update-tv.json`（均含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段）
- **原生 TV 版（无 WebView）**：`0.1.51`（`versionCode = 52`，`minSdk = 21`，标签 `v0.1.51`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.1.51
  - 更新清单：`android/update-tvnative.json`（`minSdk = 21`，含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段；Android 4.2–4.4 老设备由 `UpdatePolicy` 自动保留在 `0.1.48`）
- **签名证书**：沿用兼容证书（SHA-256 `3a883cc41a4ce34b462a8c12c0d289e6c985d3e2c0d6ecf2b516b5cc75e353ab`），各端设备可直接覆盖升级并完整保留本机数据。

## 核心改动（修复 GitHub Issue #19）

### 一、两套软解层统一接入 `PlayerHud` 4 秒空闲自动隐藏状态机
1. **原生 TV libVLC 内置软解层**（`VlcSoftLayer`）：
   - 修复旧版覆盖层仅绘制固定「关闭」「暂停」「进度条」而完全无自动隐藏机制的问题；接入 `PlayerHud` 状态机，在首帧起播（`Playing` / `TimeChanged`）、取消暂停恢复播放与拖动进度结束后自动执行 4 秒倒计时隐藏，暂停与缓冲期间保持显示。
2. **手机 / TV WebView / 原生 TV Media3 兼容软解层**（`Media3VodLayer`）：
   - 修复旧版仅在 `start()` 启动时投递单次 4 秒隐藏任务，导致首帧缓冲超过 4 秒或暂停后恢复播放（`onPlaybackStateChanged(STATE_READY)` / `onIsPlayingChanged(true)`）时进度条永久常驻屏幕的缺陷。

### 二、大屏 TV 遥控器交互补齐与软解态底层焦点隔离
1. **遥控焦点围栏与快捷控播**（`VlcSoftLayer`、`Media3VodLayer`、`SoftDecoder`）：
   - 软解覆盖层重写 `focusSearch` 将遥控焦点严格限制在软解层内，按钮新增 TV 焦点高亮描边与轻微放大反馈；隐藏态支持左右方向键 `±10 秒` 快进快退、确认键暂停/继续、上下/菜单键唤出控制栏；聚焦 `SeekBar` 时支持左右键直接跳转进度；补齐倍速切换（`0.5x–3.0x`）、画面比例切换（适应 / 铺满）、上一集 / 下一集切换与 `SoftDecoder` 反射接口对齐。
2. **底层控制栏隔离与返回键优先收起进度条**（`PlayerActivity`）：
   - `softActive` 激活期间自动挂起 `controlsHud` 并隐藏底层 `PlayerActivity` 顶/底栏（`View.GONE`），透传遥控按键与触屏事件；播放中软解控制栏可见时，首次按返回键优先收起软解进度条（`SoftDecoder.hideHudIfVisible`），再次按返回键保存进度并退出播放器；点击软解层「关闭 / 返回」直接干净退出播放器。

## 产物与 GitHub Releases 公开 API 回读核对（8/8 一致）

| 通道 / 标签 | 文件名 | 字节数 | 本地与 GitHub API 服务端 SHA-256 |
| --- | --- | ---: | --- |
| `phone` (`v0.13.28`) | `Hongguo-0.13.28-phone-release-compatible.apk` | `8,938,687` | `1345e1642416982baaee4b546f00fb640d242fdded226140013d55622c6f8a81` |
| `phone` (`v0.13.28`) | `Hongguo-0.13.28-phone-release-compatible-arm64-v8a.apk` | `7,026,619` | `a4e5ddbea6b4542a8f596358b966ae852046cbb437977a39e5c086b7698aefa2` |
| `phone` (`v0.13.28`) | `Hongguo-0.13.28-phone-release-compatible-armeabi-v7a.apk` | `7,165,636` | `d192e51e73b31b4c1b6f97f5591d98a448f35754cb95d20855ec9f689e311aa7` |
| `tv` (`v0.13.28`) | `Hongguo-0.13.28-tv-release-compatible.apk` | `8,928,651` | `a021ef128cbef21834c78d42bd5f3df62a97a698617ecf171b2d709a7a9ff767` |
| `tv` (`v0.13.28`) | `Hongguo-0.13.28-tv-release-compatible-arm64-v8a.apk` | `7,016,579` | `e2f916d40f99e6e6677e79f3a02dfb8eb7cd201956f748402dd99a627776f5a2` |
| `tv` (`v0.13.28`) | `Hongguo-0.13.28-tv-release-compatible-armeabi-v7a.apk` | `7,155,600` | `68a8bc223bc8d922390bf59feffba2f9916d54c93f92051e57a72e71054ffb30` |
| `tvNative` (`v0.1.51`) | `HongguoNative-0.1.51-tvNative-release-compatible-arm64-v8a.apk` | `28,472,965` | `2a4ec90b1e792c23f3e43ebac922eb5abbf9289e18c8937afea18601be864155` |
| `tvNative` (`v0.1.51`) | `HongguoNative-0.1.51-tvNative-release-compatible-armeabi-v7a.apk` | `28,265,772` | `a77fa737f388b8c673feb028a2c2b2a7e4cecc775ac3e9aae78048346df55b5f` |

## 验证汇总

- `PlayerHudActivityTest`（90/90，含 `softActive` 底层控制栏隔离与首次返回键收起软解进度条断言）、`PlayerHudTest`（71/71，含软解慢起播 `>4s` 与取消暂停恢复自动隐藏断言）、`DLNA_UI`（74/74）、`BROWSER_CAST_UI`（25/25）、`PLAYBACK_PROGRESS`（9 组/24 项）。
- `npm run check:android`（66/66 + `ANDROID_PROJECT_OK`）、`npm run check:android:playback`（10 组/56 项）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）。
- `lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease` 零错误通过；6 个手机/TV 包均通过 `check-android-release.mjs`（11/11），全部 8 个包通过 `apksigner verify`、`aapt dump badging` 与 GitHub 公开 Releases API 服务端 SHA-256 摘要一致性校验。

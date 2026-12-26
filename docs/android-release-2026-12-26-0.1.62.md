# Android 原生 TV 版 `tvNative 0.1.62` 发行记录（2026-12-26）

## 发行标识

- **冻结源码提交**：`0816318`
- **发布仓库**：`skydeadpeng/hongguo-android-cast`
- **原生 TV 版（无 WebView）**：`0.1.62`（`versionCode = 63`，`minSdk = 21`，标签 `v0.1.62`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.1.62
  - 更新清单：`android/update-tvnative.json`（`minSdk = 21`，含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段）
- **手机 / TV WebView 版**：本轮未单独发包（`minSdk = 26` 不受 API 23 影响），维持 `0.13.38`（`versionCode = 161`），`android/update-phone.json` 与 `android/update-tv.json` 保持不变
- **签名证书**：沿用兼容证书（SHA-256 `3a883cc41a4ce34b462a8c12c0d289e6c985d3e2c0d6ecf2b516b5cc75e353ab`），Android 5.0+ 设备可直接覆盖升级并完整保留本机数据；Android 4.2–4.4 老设备由 `UpdatePolicy` 自动保留在 `0.1.48`。

## 核心修复（Issue #43：Android 6.0 电视 IPTV 直播全部报错 `CLEARTEXT communication to localhost not permitted`）

1. **新增 `LoopbackCallFactory` 精准打通 Android 6.0 本机代理回环传输**：
   - 根因：`AndroidManifest.xml` 维持全局 `usesCleartextTraffic="false"`，而 `network_security_config.xml` 的按域豁免自 Android 7.0（API 24）才生效；在 Android 6.0（API 23）上，OkHttp 4.12 的 `AndroidPlatform.isCleartextTrafficPermitted(host)` 退化为无参 `NetworkSecurityPolicy.isCleartextTrafficPermitted()`，对 `localhost` / `127.0.0.1` 一律返回 `false`。
   - 新增 `LoopbackCallFactory`（实现 `okhttp3.Call.Factory` 包装现有 `OkHttpClient`，供 Media3 `OkHttpDataSource.Factory` 直接复用）：仅在目标为 `http://localhost` 或 `http://127.0.0.1`、**端口精确等于本进程活动代理端口**，且运行时系统 `NetworkSecurityPolicy` 拒绝该主机明文（API 23 恒触发；API 24+ 个别异常 ROM 误拦时同步兜底；正常 API 24+ 与 API 21–22 零改动）时，改用直连 `127.0.0.1:<port>` 的 HTTP/1.1 `Socket` 传输，完整保留 `OkHttpDataSource` 原有 `Range`/`206`/`416`/`skipFully`/`TransferListener`/最终 `getUri()` 语义，支持 `Content-Length`、`Transfer-Encoding: chunked`、无长度实时流（`stream.ts` / `udpxy`）、`HEAD`/`POST`/`100 Continue`、同代理与外链 `302` 交回原 `OkHttpClient`（保留 TLS/Conscrypt/DoH 与防 SSRF），并在 `response.close()` 与 `call.cancel()` 时立即关闭底层 `Socket`。
2. **一并修复 Android 6.0 全部三条 Media3 本地回环代理链路**：
   - **IPTV 电视直播**：`IptvMediaProxy` 暴露 `activePort()` / `isActivePort(int)` → `IptvExoSurface` 接入（直接修复 Issue #43）。
   - **TVBox / 云盘 / 外挂字幕 / 内置 DLNA 接收**：`TvBoxHttp.playerCallFactory()` 绑定 `TvBoxProxyServer.shared().activePort()` → `TvBoxPlayerActivity` 接入。
   - **25 个外部影视源**：`SourceMediaProxy` 暴露 `activePort()` / `isActivePort(int)` → `Media3VodLayer` 接入。

## 产物与 GitHub Releases 公开 API 回读核对（2/2 一致）

| 通道 / 标签 | 文件名 | 字节数 | 本地与 GitHub API 服务端 SHA-256 |
| --- | --- | ---: | --- |
| `tvNative` (`v0.1.62`) | `HongguoNative-0.1.62-tvNative-release-compatible-arm64-v8a.apk` | `28,622,165` | `d5e2a62dc76e0397ffbdc0b6fadf6778ee4b065559f2530558f67f57ab5a4f1c` |
| `tvNative` (`v0.1.62`) | `HongguoNative-0.1.62-tvNative-release-compatible-armeabi-v7a.apk` | `28,414,970` | `16c4bbca76ca10a99d05108826b6df7159c678da1ec15028fd50c49ab0a78680` |

## 验证汇总

- **离线单测与静态门禁**：
  - `LoopbackCallFactoryTest`（10/10，覆盖 API 21–24+ 策略矩阵、`localhost`/`127.0.0.1`、`206 Range`、`chunked`、无长度实时流断连、`HEAD`/`POST`/`100 Continue`、代理内与外链 `302` 重定向、非本代理端口与外网明文拦截、`enqueue` + `cancel()` 即时中断，以及模拟 API 23 `UnknownServiceException` 下直通真实 `IptvMediaProxy` 拉取 HLS 清单与分片）
  - `IptvTest`（507/507）、`TvBoxCoreTest`（163/163）
  - `npm run check:android`（68/68 + `ANDROID_PROJECT_OK`）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）
- **独立洁净构建与实包核验**：
  - 基于 `publish/main`（`f3b9e70`）洁净临时 worktree 仅合入本次修复并冻结 `0816318`，完成 `scripts/build-android.sh --tvnative-release-compatible` 与 `lintVitalTvNativeRelease`（零错误）；`apksigner verify`（兼容证书 SHA-256 一致）、`aapt dump badging`（`versionCode=63`、`versionName=0.1.62`、`sdkVersion=21`、非 debuggable）、分架构原生库检查及 GitHub 公开 Releases API 服务端 SHA-256 摘要与字节数 2/2 一致性校验全部通过。
- **已知限制**：本轮未在物理 Android 6.0 电视真机上实测，需由 Issue #43 反馈者在乐视超4 X4-65S 等 Android 6.0 电视升级验证确认。

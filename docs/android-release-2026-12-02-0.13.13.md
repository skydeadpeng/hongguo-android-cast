# Android 0.13.13 手机版发行记录（2026-12-02，小鹏等车机 DLNA 精确片尾暂停自动下一集）

冻结源码：`378b9bf`（标签 `v0.13.13`，提版至 `0.13.13 / code 136`）。本轮仅发手机版 3 个安装包（`arm64-v8a`、`armeabi-v7a`、通用双架构），均在冻结源码上构建并通过兼容证书校验；TV WebView 无改动（无 DLNA 投屏功能），维持 `0.13.12 / code 135`；`tvNative` 原生电视版无改动，维持 `0.1.44 / code 45`。

## 内容

- **问题根因**：小鹏车机实机 DLNA 投屏诊断（设备 `鹏友2049258的屏幕`，`state=PAUSED_PLAYBACK`，`position/duration=49000/49000`，连续 6 次采样 `PAUSE=:49000/49000`）证实其片尾行为与极氪车机一致——播完一集后不上报 `STOPPED`，而是保持同集 URI 停在 `PAUSED_PLAYBACK` 精确片尾；但此前 `DlnaSession` 的 `pausedEofProfile` 硬编码仅匹配 `Zeekr-xxxx_投屏`，导致小鹏及自定义昵称车机落入 `STANDARD` 路径并清掉片尾证据，无法自动播放下一集。
- **修复方案**（`DlnaSession.java`）：
  - 移除 `pausedEofProfile` 的极氪设备名白名单限制，对所有 DLNA 接收端统一启用严格的精确片尾暂停判定（诊断标识 `profile=PAUSED_EOF`）。
  - 保留全部防误跳守卫：必须先观测到真实向前 `PLAYING` 推进、手机侧维持播放意图（点暂停绝不切）、同集 URI、`positionMs == durationMs` 精确到达片尾（提前 1 秒暂停亦不触发）、连续 3 次且持续 ≥ 2 秒稳定、期间无用户手动操作或异常状态；原有 `STOPPED` / `NO_MEDIA_PRESENT` 标准电视路径与防误跳逻辑完全不变；任意设备 `seek` 时同步重置 `ended=false`。
- **测试扩充**（`DlnaPausedEofCompatibilityTest.java`、`DlnaZeekrTimingTest.java`、`DlnaZeekrTailTransitionTest.java`）：
  - 新增小鹏 `鹏友2049258的屏幕` 49 秒 `49000/49000`（`current 166 -> 167`）实测回放、自定义昵称设备与普通电视精确/非精确暂停守卫校验。

## 验证

- **9 组 DLNA 回归套件全绿（1,058 / 1,058 项检查）**：
  - `DlnaSessionTest`（188）、`DlnaSessionFileTest`（19）、`DlnaSessionDiagnosticsTest`（11 组 / 27 项）、`DlnaIntegrationTest`（55）、`DlnaAutoplayCompatibilityTest`（26 组 / 94 项）、`DlnaPausedEofCompatibilityTest`（10 组 / 163 项）、`DlnaZeekrTimingTest`（23 组 / 225 项）、`DlnaZeekrTailTransitionTest`（35 组 / 214 项）、`DlnaPrefetchTest`（10 组 / 73 项）。
- **项目与构建校验**：
  - `npm run check:android`（62/62 + `ANDROID_PROJECT_OK`）。
  - `:app:compilePhoneDebugJavaWithJavac`、`:app:compileTvDebugJavaWithJavac`、`:app:lintVitalPhoneRelease` 全部零报错通过。
  - 3 个手机安装包 `check-android-release.mjs --compatible-with` 对比 `0.13.12` 均 10/10，签名证书 `3a883cc4…53ab` 一致。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.13/code136（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.13/Hongguo-0.13.13-phone-release-compatible-arm64-v8a.apk) | `fb9bf49fadbbe71f7bf0f8ef6bdd6d790ba927e65684a28bcb40a31dea14adcd` | 6628072 |
| [phone 0.13.13/code136（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.13/Hongguo-0.13.13-phone-release-compatible-armeabi-v7a.apk) | `a1283501794d9317b993e8fd13a75b21212ee1795174d95ef6f1d4089bc1386f` | 6767093 |
| [phone 0.13.13/code136（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.13/Hongguo-0.13.13-phone-release-compatible.apk) | `b709ab719dc00b0ff37f62699540449b0c7adbe177bde48b64311dfe8c7b5e53` | 8540144 |

全部 3 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物及 `android/update-phone.json` 完全一致。

## 限制

- 本轮仅升级手机版（`android/update-phone.json` 切至 `0.13.13`）；TV WebView 版无改动维持 `0.13.12`（`android/update-tv.json` 不变），原生电视版 `tvNative` 维持 `0.1.44`。
- 小鹏实车上已依据实机诊断回放验证通过，升级后需由用户实车复核切集体验。

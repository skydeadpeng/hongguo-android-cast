# 安卓影视来源恢复验收记录（2026-11-28）

基线：`b678fbc`（黄果AI）之后，接入其余 12 个备份源与 7 个苹果CMS 采集源，共 **21 个外部源**（备份 14 + 苹果CMS 7）。播放统一走现有 `PlayerActivity` + 本地回环代理 `SourceMediaProxy`，不回归 Media3。本轮未发版。

## 改动汇总

- **模块**：
  - 备份 12 个模块放回 `vendor/source-modules/`（哈希按实际文件重算）。
  - 新增苹果CMS 模板 `scripts/templates/maccms-module.js`、生成器 `scripts/gen-maccms-modules.cjs` 与清单 `scripts/maccms-providers.json`：量子（`lzzy`）、暴风（`bfzy`）、非凡（`ffzy`）、极速（`jszy`）、红牛（`hnzy`）、魔都（`modu`）、360（`zy360`），均为普通级。
- **白名单**：`SourceModuleRuntime.IDS/ORDINARY`、`scripts/build-android-source-modules.cjs` 的 `SOURCE_IDS` 增加 7 个采集源。
- **代理与会话修复**：
  - `SourcePlaybackSessions.mediaAddress`：在不放松红果官方接口（仍严格 443）的前提下，允许外部媒体使用合法非 443 HTTPS 端口（修复红牛资源分片走 `:65` 端口被报“仅接受标准 HTTPS 链接”的问题），并同步修正 `origin()` 对非默认端口的匹配。
  - `SourcePlaybackSessions`：清单 `mediaReferer: "none"` 时不回落 `baseUrl` 作为 Referer（避免采集站第三方 CDN 拒收外站 Referer）。
  - `SourceMediaProxy`：清单内分片与 30x `Location` 的 `http://` 自动升级为 `https://`；建连/TLS 握手瞬断时在发送响应前最多重试 2 次（共 3 次尝试）；上游对无 `Range` 请求返回 `206` 时规范化为 `200`（消除魔都资源部分分片 `1/-1007` 异常）。
  - `SourceModuleRuntime`：来源请求遇到 `SOURCE_NETWORK`（TLS 握手重置）时同地址最多 3 次尝试。
- **诊断日志**：仅记录主机名、状态码、异常类与去 URL 消息，不记录路径、查询或签名地址。

## 静态与单测验证

- `node scripts/gen-maccms-modules.cjs`：生成 7 个苹果CMS 模块并刷新 `vendor/source-modules/index.json`。
- `node scripts/build-android-source-modules.cjs`：通过（21 模块 / 42 锁定文件）。
- `node --test scripts/check-android-source-bundle.test.cjs`：pass 1 / fail 0。
- `node scripts/check-android-source-rhino.cjs`：通过（`modules=21 categories=21 networkRequests=0`）。
- `node scripts/check-android-source-proxy.mjs`：OK。
- `node scripts/check-android-project.cjs`：OK。
- `sh android/tests/run-source-playback-sessions-tests.sh`：通过（`checks=43 networkRequests=0`）。
- `run-network-guard-tests.sh` 第 28 行用例在本机失败：本机代理 Fake-IP 将 `example.com` 解析到 `198.18.x.x`，属环境问题（改动前同样失败）。
- `./gradlew assemblePhoneDebug`：成功，`app-phone-arm64-v8a-debug.apk` 体积 **4.1 MB**。

## 模拟器实机播放验收（21 源全量）

- 环境：`emulator-5554`（phone36，Android 16 / arm64），`-no-audio` 启动并设置媒体音量为 0，全程静音；素材均为各源真实剧集。
- 宿主机出口说明：测试主机全局经由海外机房出口 IP（`US Nevada`），且直连 TLS 握手易被重置；国内部分采集站 CDN 会对海外/机房 IP 返回伪 `404`/`403`/`444`。
- 判定标准：以 `MediaPlayerNative: info/warning (3, 0)`（首帧上屏）与截屏真实视频画面为准。

### 一、已确认可真实出画面播放（10 个）

| 来源 | ID | 目录/搜索/详情 | 取源 | 模拟器出画面实测 |
|---|---|---|---|---|
| 黄果AI | `huangguoai` | ✅ | ✅ | ✅ 1280×720，第 1→2 集切换流畅 |
| 黄果视频 | `huangguo-video` | ✅（无搜索） | ✅ | ✅ 真实画面 |
| 剧果 | `huangju` | ✅ | ✅ | ✅ 720×1280（00:04 / 03:11） |
| 笔盒 | `beabox` | ✅ | ✅ | ✅ 真实画面 |
| Hanime1 | `hanime1` | ✅ | ✅ | ✅ 真实画面 |
| 黑桃 | `heitao` | ✅ | ✅ | ✅ 真实画面 |
| 禁果短剧 | `jinguoduanju` | ✅ | ✅ | ✅ 真实画面 |
| 红牛资源 | `hnzy` | ✅ | ✅ | ✅ 1920×1080（00:01 / 123:51，修复 `:65` 端口后通过） |
| 360资源 | `zy360` | ✅ | ✅ | ✅ 高清真实画面 |
| 魔都资源 | `modu` | ✅ | ✅ | ✅ 真实画面（规范化非 Range `206→200` 后消除 `1/-1007`；注：含多段广告拼接的极个别片源仍可能受系统播放器兼容限制） |

### 二、当前海外出口下被 CDN 地域屏蔽（6 个，接口与取源正常）

| 来源 | ID | 目录/搜索/详情 | 取源 | 失败现象与原因 |
|---|---|---|---|---|
| 量子资源 | `lzzy` | ✅ | ✅ | CDN `v.cdnlz28.com` 返回 HTML `404`（同片官方 `/share/` 页亦返回 `404`，属海外 IP 屏蔽） |
| 暴风资源 | `bfzy` | ✅ | ✅ | CDN `v.fengbao14.com` 返回 HTML `404`（海外 IP 屏蔽） |
| 非凡资源 | `ffzy` | ✅ | ✅ | CDN `super.ffzy-online6.com` / `svip.feifei-play.com` 返回 `403`（海外 IP 屏蔽） |
| 极速资源 | `jszy` | ✅ | ✅ | CDN `vv.jisuzyv.com` 返回 `444` 直接断连（海外 IP 屏蔽） |
| 鬼片 | `guipian` | ✅ | ✅ | CDN `v15.rstu6.com` 返回 `403`（同索尼系 CDN 海外 IP 屏蔽） |
| 爱看机器人 | `ikanbot` | ✅ | ✅ | 默认线路 CDN `v.gsuus.com` 返回 `444`（海外 IP 屏蔽） |

### 三、当前网络下缓冲超时 / 握手不稳（2 个）

| 来源 | ID | 目录/搜索/详情 | 取源 | 失败现象与原因 |
|---|---|---|---|---|
| 帝果 | `dsd` | ✅ | ✅ | 已通过反代 `dsd.skydeadpeng.online` 拉回 4760 行完整 m3u8，但首片拉取耗时超过播放器 20 秒起播超时（`stop called in state 4`） |
| MissAV | `missav` | ✅（搜索/详情） | 间歇失败 | `missav.live` TLS 握手频繁重置（`EOFException: connection closed`），未稳定进入播放 |

### 四、源站需登录 / 风控验证 / 域名失效（3 个）

| 来源 | ID | 目录/搜索/详情 | 取源 | 失败现象与原因 |
|---|---|---|---|---|
| 青空 | `sorani` | ✅ | ❌ | 明确要求登录账号（`请先登录此来源`） |
| 韩小圈 | `hanxiaoquan` | ❌ | — | 源站触发额外反爬访问验证（`来源要求额外的访问验证，当前仅支持公开内容`） |
| 野果 | `yeguo` | ❌ | — | 上游域名持续失败/断连（`来源请求未完成，请重试`） |

## 限制

- 上述第 二 类 6 个源的 API 与取源均通过，仅媒体 CDN 在当前美西出口 IP 下返回 403/404/444，需在国内网络真机进一步复验。
- 外部源仅在线播放，无下载/收藏；不做下一集预取。
- TV WebView 与 tvNative 未平移。

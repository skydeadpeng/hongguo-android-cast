# 安卓影视来源恢复验收记录（2026-11-28）

基线：`b678fbc`（黄果AI）之后，本轮在工作区接入其余 12 个备份源与 5 个苹果CMS 采集源，共 19 个外部源。本轮未发版。

## 改动

- 模块：备份 12 个模块原样放回 `vendor/source-modules/`（哈希按实际文件重算）；新增苹果CMS 模板 `scripts/templates/maccms-module.js` 与生成器 `scripts/gen-maccms-modules.cjs`、清单 `scripts/maccms-providers.json`（量子 `lzzy`、暴风 `bfzy`、非凡 `ffzy`、极速 `jszy`、红牛 `hnzy`，均为普通级）。
- 白名单：`SourceModuleRuntime.IDS/ORDINARY`、`build-android-source-modules.cjs` 的 `SOURCE_IDS` 增加 5 个采集源。
- 运行时：来源请求在 TLS 握手被重置（SOURCE_NETWORK）时同地址重试一次；`SourceMediaProxy` 打开连接失败重试，播放清单中的 `http://` 分片升级为 `https://`。
- 会话：清单 `mediaReferer: "none"` 时不再用 `baseUrl` 作为 Referer（采集源 CDN 对外站 Referer 返回 403/404/444）。
- 诊断日志：只记录主机、异常类与去 URL 的消息，不记录路径、查询或签名地址。

## 验证

- 静态：`build-android-source-modules.cjs`（19 模块 / 38 锁定文件）、`check-android-source-bundle.test.cjs`、`check-android-source-rhino.cjs`（19 模块语法通过）、`check-android-source-proxy.mjs`、`check-android-project.cjs`通过。`run-network-guard-tests.sh` 第 28 行用例在本机失败：本机代理 Fake-IP 把 example.com 解析到 198.18.x，系统解析兜底被公网校验拒绝，属环境问题（改动前同样失败）。手机 debug 包 arm64 约 4.1 MB。
- 模拟器：phone36（Android 16 / arm64），以 `-no-audio` 启动，全程静音；素材为各来源真实剧集。宿主网络直连 TLS 握手大量被重置，后半程模拟器改经宿主代理（`-http-proxy`）以区分网络问题与代码问题。
- 自动化：经 WebView 桥逐源调用 `settings → categories → catalog → search → detail → play`，再调起 `PlayerActivity`。

| 来源 | 目录/搜索/详情 | 取源 | 播放器实际出画面 |
|---|---|---|---|
| 黄果AI | ✅ | ✅ | ✅ 1280×720，第 1→2 集切换 |
| 黄果视频 | ✅（无搜索能力） | ✅ | 已调起，未截到画面 |
| 剧果 | ✅ | ✅ | ✅ 720×1280 |
| 笔盒 | ✅ | ✅ | ✅ |
| Hanime1 | ✅ | ✅ | ✅ |
| 帝果、黑桃、禁果短剧 | ✅ | ✅ | 已调起，20 秒内仍在缓冲 |
| 鬼片、爱看机器人 | ✅（时好时坏） | ✅ | 片源 CDN 返回 403/444 |
| 量子/暴风/非凡/极速/红牛 | ✅ | ✅ | 修正 Referer 后不再报 403；本机网络下清单取回经常握手失败，20 秒内未出画面 |
| MissAV | ✅ | 间歇失败 | 未验 |
| 青空 | ✅ | ❌ 需登录 | — |
| 韩小圈 | ❌ 源站要求额外验证 | — | — |
| 野果 | ❌ 请求未完成 | — | — |

## 限制

- 本机网络（含代理）对多数境外 / 成人站 TLS 握手频繁重置，上表"未出画面"多数伴随 `connection closed`，不能据此判定来源本身不可用；需在稳定网络或真机复验。
- 外部源仅在线播放，无下载/收藏；不做下一集预取。
- TV WebView 与 tvNative 未平移。

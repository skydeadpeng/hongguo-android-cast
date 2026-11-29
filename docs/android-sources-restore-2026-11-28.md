# 安卓影视来源恢复验收记录（2026-11-28）

基线：`b678fbc`（黄果AI）之后，接入其余 12 个备份源与 7 个苹果CMS 采集源，共 **21 个外部源**（备份 14 + 苹果CMS 7）。播放统一走现有 `PlayerActivity` + 本地回环代理 `SourceMediaProxy`，不回归 Media3。本轮未发版。

## 改动汇总

- **模块**：
  - 备份 12 个模块放回 `vendor/source-modules/`（哈希按实际文件重算）。
  - 新增苹果CMS 模板 `scripts/templates/maccms-module.js`、生成器 `scripts/gen-maccms-modules.cjs` 与清单 `scripts/maccms-providers.json`：量子（`lzzy`）、暴风（`bfzy`）、非凡（`ffzy`）、极速（`jszy`）、红牛（`hnzy`）、魔都（`modu`）、360（`zy360`），均为普通级。
  - **鬼片 (`guipian`) 修复**：[manifest.json](file:///Users/xiaomingpeng/Desktop/红果/vendor/source-modules/guipian/manifest.json) 设置 `mediaReferer: "none"`、[main.js](file:///Users/xiaomingpeng/Desktop/红果/vendor/source-modules/guipian/main.js) 不再向第三方 CDN 发送 `guipianwu.com` Referer；`pickPlaylist` 按线路优先级选线（`高清云 > 鬼片云 > 量子云 > 高速云 > 百度云`），避开已过期停放的 `fentvoss.com` 并优先命中可用 CDN。
  - **野果 (`yeguo`) 修复**：原主域 `*.vgbyziuz.cc` 已 301 跳转至新域 `*.ozfhbaep.cc`，已在 [manifest.json](file:///Users/xiaomingpeng/Desktop/红果/vendor/source-modules/yeguo/manifest.json) 与 [main.js](file:///Users/xiaomingpeng/Desktop/红果/vendor/source-modules/yeguo/main.js) 补齐 `*.ozfhbaep.cc` 并设为首选。
- **代理与会话修复**：
  - `SourcePlaybackSessions.mediaAddress`：在不放松红果官方接口（严格 443）的前提下，允许外部媒体使用合法非 443 HTTPS 端口（修复红牛资源 `:65` 端口），并修正 `origin()` 对非默认端口的匹配。
  - `SourcePlaybackSessions`：清单 `mediaReferer: "none"` 时不回落 `baseUrl` 作为 Referer。
  - `SourceMediaProxy`：清单分片与 30x `Location` 的 `http://` 自动升级为 `https://`；发送响应前对建连/TLS 握手瞬断最多重试 2 次（共 3 次尝试）；上游对无 `Range` 请求返回 `206` 时规范化为 `200`；`serve()` 在 `finally` 中必关连接（修复 Cloudflare Worker 等 `Transfer-Encoding: chunked` 无 `Content-Length` 响应不发 EOF 导致播放器死等超时的问题，并消除连接泄漏）；HLS 模式下将伪装成 `image/*` 的密钥/分片响应头规范化为 `application/octet-stream`。
  - `SourceModuleRuntime`：来源请求遇到 `SOURCE_NETWORK` 时同地址最多 3 次尝试。
- **播放器与封面修复（2026-11-29）**：
  - `PlayerActivity`：手机版播放器顶部控制栏右侧增加「横屏 / 竖屏」切换按钮，切屏不断流并保留进度。
  - `src/android/App.jsx`：在「关于」（设置）页新增「影视来源 → 显示影视来源」开关（`localStorage` 持久化，默认关闭）；开启后在发现页显示「影视来源」入口并在设置卡片下方提供「打开影视来源」快捷按钮，关闭时立即隐藏入口。
  - `SourceService.Lane.image`：移除过严的 `imageHosts` 精确白名单（原规则把 18/21 个源的外链图床与带参封面清空为「暂无封面」），改为 `http://` 自动升级 `https://` 并走 `SourcePlaybackSessions.mediaAddress` 公共域名安全校验（兼容 360 资源 `:7788` 等非 443 HTTPS 端口）。
  - `SourceImageLoader`（在 `MainActivity.shouldInterceptRequest` 拦截非主文档 HTTPS GET）：
    - `*.doubanio.com`（爱看机器人 / 360）：补 `Referer: https://movie.douban.com/`，解决豆瓣 `418`。
    - `/upload_01/upload/...`（黄果 AI `pic.qnlycc.cn` / 野果 `pic.vojggi.cn`）：使用站点公开 AES-128-CBC 参数解密为原始图片流。
    - `/resources/.../*.txt`（笔盒 `8fevd.gkkqay.com`）：对前 4096 字节按 `0x12` 异或还原 `data:image/...;base64,...` 后 Base64 解码。
- **诊断日志**：仅记录主机名、状态码、异常类与去 URL 消息，不记录路径、查询或签名地址。

## 静态与单测验证

- `node scripts/build-android-source-modules.cjs`：通过（21 模块 / 42 锁定文件）。
- `node --test scripts/check-android-source-bundle.test.cjs`：pass 1 / fail 0。
- `node scripts/check-android-source-rhino.cjs`：通过（`modules=21 categories=21 networkRequests=0`）。
- `node scripts/check-android-source-proxy.mjs`：OK。
- `node scripts/check-android-project.cjs`：OK。
- `sh android/tests/run-source-playback-sessions-tests.sh`：通过（`checks=43 networkRequests=0`）。
- `./gradlew assemblePhoneDebug`：成功，`app-phone-arm64-v8a-debug.apk` 体积 **4.1 MB**。

## 模拟器实机真实界面验收（21 源全量）

- 环境：`emulator-5554`（phone36，Android 16 / arm64），去掉 `-http-proxy` 后直连局域网，`-no-audio` 启动并静音，素材均为各源真实剧集。
- 判定标准：从真实 App 界面「影视来源」点击进入片单 → 详情 → 第 1 集，以 `MediaPlayerNative: info/warning (3, 0)`（首帧上屏）及截屏画面为准。

### 一、已确认直接出画面播放（15 个）

| 来源 | ID | 级别 | 模拟器实测 |
|---|---|---|---|
| 鬼片 | `guipian` | 普通 | ✅ 真实界面播放成功（《两京十五日》第 1 集，`1920×1080`，优先高清云线路 12s 出画面；仅含量子/暴风单线路影片仍受海外分流限制） |
| 爱看机器人 | `ikanbot` | 普通 | ✅ 真实界面播放成功（《可能的爱》） |
| 极速资源 | `jszy` | 普通 | ✅ 真实界面播放成功（《七爷，夫人马甲藏不住了》） |
| 红牛资源 | `hnzy` | 普通 | ✅ 真实界面播放成功（`1080×1920`，《转身后再无雨季》） |
| 魔都资源 | `modu` | 普通 | ✅ 真实界面播放成功（`1920×1080`，《两京十五日》） |
| 360资源 | `zy360` | 普通 | ✅ 真实界面播放成功（《十万狂花入梦来》） |
| 黄果视频 | `huangguo-video` | 限制级 | ✅ 真实界面播放成功（《赛博之城》） |
| 黄果 AI | `huangguoai` | 限制级 | ✅ 真实界面播放成功（`1280×720`，《神瞳觉醒》，支持第 1→2 集切换） |
| 禁果短剧 | `jinguoduanju` | 限制级 | ✅ 真实界面播放成功 |
| 剧果 | `huangju` | 限制级 | ✅ 真实界面播放成功（`720×1280`） |
| 帝果 | `dsd` | 限制级 | ✅ 实机出画面播放成功（10s 出画面；修复 `SourceMediaProxy` chunked 响应未关闭 socket 导致 EOF 死等 + `image/jpeg` 伪装分片 MIME 规范化） |
| 野果 | `yeguo` | 限制级 | ✅ 实机出画面播放成功（更新主域 `*.ozfhbaep.cc` 后恢复） |
| 黑桃 | `heitao` | 限制级 | ✅ 真实界面播放成功 |
| 笔盒 | `beabox` | 限制级 | ✅ 真实界面播放成功 |
| Hanime1 | `hanime1` | 限制级 | ✅ 真实界面播放成功 |

### 二、路由器分流至海外 IP 导致 CDN 拒流（4 个，目录/详情/取源全部正常）

| 来源 | ID | 级别 | 失败原因 |
|---|---|---|---|
| 韩小圈 | `hanxiaoquan` | 普通 | 目录/89集详情/取源正常；仅含量子(`lz-cdn`)与优质(`yzzy`)两条线路，CDN 返回 404/403 |
| 量子资源 | `lzzy` | 普通 | 目录/详情/取源正常；CDN 返回 HTML `404`（海外 IP 屏蔽） |
| 暴风资源 | `bfzy` | 普通 | 目录/详情/取源正常；CDN 返回 HTML `404`（海外 IP 屏蔽） |
| 非凡资源 | `ffzy` | 普通 | 目录/详情/取源正常；CDN `vip.ffzy-online5.com` 返回 `403`（海外 IP 屏蔽） |

### 三、源站限制（2 个）

| 来源 | ID | 级别 | 失败原因 |
|---|---|---|---|
| 青空 | `sorani` | 普通 | 目录/详情正常，取源强制要求登录账号 |
| MissAV | `missav` | 限制级 | 上游 `missav.live` 触发 Cloudflare `403 Just a moment...` 人机验证 |

## 封面图片验收（2026-11-29）

- 修复前：仅 3/21 源有封面（其余 18 源因 `imageHosts` 白名单清空、豆瓣 `418`、非 443 图床端口、AES 加密或 XOR 编码显示「暂无封面」）。
- 修复后：模拟器 WebView 实测 **21/21 源封面均可正常加载**：
  - 普通直链图床（16 源）：`guipian`、`hanxiaoquan`、`lzzy`、`bfzy`、`ffzy`、`jszy`、`hnzy`、`modu`、`huangguo-video`、`jinguoduanju`、`huangju`、`dsd`、`heitao`、`hanime1`、`missav`、`sorani` 均已出图（极个别单条上游失效外链如 `pic3.yzzyimg.online`/`img.lzipic.com` 仍会跳过）。
  - `SourceImageLoader` 拦截处理（5 源）：`zy360`（20/20，含 `:7788` 与豆瓣）、`ikanbot`（21/24 首屏全出，豆瓣 `418` 修复）、`huangguoai`（24/24，AES 解密）、`yeguo`（首屏全出，AES 解密）、`beabox`（19/20，前 4096 字节 XOR `0x12` 解码）。

## 限制

- 第 二 类 4 个源（韩小圈/量子/暴风/非凡）需路由器 `192.168.9.1` 将对应 CDN 域名走国内直连，或在国内 4G/5G 真机下验证。
- 外部源仅在线播放，无下载/收藏；不做下一集预取。
- TV WebView 与 tvNative 未平移。

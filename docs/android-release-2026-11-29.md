# Android 0.12.93 发行记录（2026-11-29，手机影视来源恢复与封面/横屏完善）

冻结源码：`2a16ad9`（含 `d0d8171` 0.12.93/code116 提版与 `network_security_config.xml` 发布 lint 修复）。两个安装包均在 `2a16ad9` 的干净工作树中构建。`tvNative` 本轮无改动，维持 `0.1.42 / code 43`。

## 内容

- **恢复手机端第三方「影视来源」子系统（共 21 源）**：备份 14 源（黄果视频、黄果AI、鬼片、爱看机器人、禁果短剧、青空、韩小圈、剧果、帝果、野果、黑桃、笔盒、Hanime1、MissAV）+ 新增 7 个苹果CMS 采集源（量子、暴风、非凡、极速、红牛、魔都、360）。统一走现有 `PlayerActivity` + 本地回环代理 `SourceMediaProxy`，不再回归 Media3，通用发布包体积保持在 **2.6 MB** 量级。
- **设置页开关控制入口**（`src/android/App.jsx`）：「影视来源」入口默认关闭，可在「关于（设置）→ 影视来源 → 显示影视来源」中手动开启，开启后在发现页显示入口并在设置卡片下方提供「打开影视来源」快捷按钮，状态持久保存。
- **21 源封面图片全量修复**（`SourceService.java`、`SourceImageLoader.java`、`MainActivity.java`）：移除过严 `imageHosts` 精确白名单，改以 `SourcePlaybackSessions.mediaAddress` 校验并升级 `https://`（兼容非 443 端口如 `:7788`）；新增 `SourceImageLoader` 处理豆瓣图床 Referer（`*.doubanio.com`）、AES-128-CBC 加密封面（`/upload_01/upload/`）及前 4096 字节 XOR `0x12` 编码封面（`/resources/.../*.txt`）。
- **手机播放器横屏按钮**（`PlayerActivity.java`）：顶部控制栏右侧新增「横屏 / 竖屏」切换按钮，切屏不断流并保留当前播放进度。
- **流媒体代理与网络稳健性**：
  - `SourceMediaProxy`：`Location` / 分片 `http://` 自动升级 `https://`、无 Range 收 `206` 规范化 `200`、发送响应前 TLS 瞬断最多 3 次尝试、`finally` 必关连接兼容无 `Content-Length` 的 chunked 响应（修复帝果）、HLS 伪装 `image/*` MIME 规范化为 `application/octet-stream`。
  - `NetworkGuard` / `SourcePlaybackSessions`：DoH 顺序调整为 `1.1.1.1 → 1.0.0.1 → 1.12.12.12 → 223.5.5.5`；外部媒体允许合法非 443 HTTPS 端口（如红牛 `:65`）；`mediaReferer: "none"` 不回落 `baseUrl`。
  - `huangguoai` 适配新版分通道加密协议；`yeguo` 切换新主域 `*.ozfhbaep.cc`；`guipian` 调整可用线路优先级。

## 验证

- **离线与发行校验**：
  - `node scripts/build-android-source-modules.cjs`：21 模块 / 42 锁定文件。
  - `node --test scripts/check-android-source-bundle.test.cjs`：pass 1 / fail 0。
  - `node scripts/check-android-source-rhino.cjs`：`modules=21 categories=21 networkRequests=0`。
  - `node scripts/check-android-source-proxy.mjs`：OK。
  - `sh android/tests/run-source-playback-sessions-tests.sh`：`checks=43 networkRequests=0`。
  - `npm run check:android`：56/56 通过，`ANDROID_PROJECT_OK`。
  - `scripts/check-android-release.mjs`（手机与 TV 兼容发布包各 10/10 通过，签名证书 `3a883cc41a4ce34b462a8c12c0d289e6c985d3e2c0d6ecf2b516b5cc75e353ab` 与 `0.12.92` 一致）。
- **模拟器实测**（`emulator-5554`，Android 16 / arm64，无音频启动并静音）：
  - 21 源全量播放验收：15 源实机出画面播放，4 源因路由器海外分流被 CDN 403/404 屏蔽，2 源受登录/Cloudflare 限制（详见 `docs/android-sources-restore-2026-11-28.md`）。
  - 21 源封面验收：21/21 源封面在 WebView 中均可加载，关键加密/防盗链源（360、爱看机器人、黄果 AI、野果、笔盒）均验证出图。
  - 手机播放器横竖屏切换：切屏不断流，进度连续前进。
  - 设置页「显示影视来源」开关：默认关闭隐藏发现页入口、开启后显示入口与直达按钮、强杀重启持久化保留。
  - 最终发行包 `Hongguo-0.12.93-phone-release-compatible.apk` 覆盖安装并冷启动至首页通过（`versionCode=116 / versionName=0.12.93`）。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.12.93/code116](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.93/Hongguo-0.12.93-phone-release-compatible.apk) | `6f78196df2ad929e2704a9c38ac8fb5e6c21d7b80270137b01a18aa17da8d3eb` | 2773282 |
| [tv 0.12.93/code116](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.93/Hongguo-0.12.93-tv-release-compatible.apk) | `bb8001990860fd1dd0621e0db1eaa4279e43bf1891c0da5fafe19a514b7cd2e0` | 2773110 |

手机与 TV 两个发布包均已匿名整包下载回读，SHA256 与冻结构建产物逐字节一致。

## 限制

- 外部影视来源仅面向手机端提供入口（默认关闭），仅支持在线播放，不含下载与收藏，不做下一集预取。
- TV WebView 本轮随 0.12.93 同步提版并验证构建与签名兼容，未开放影视来源入口；`tvNative` 维持 `0.1.42`。
- 未在实体设备上验收；部分国内采集源 CDN 在海外代理出口下会返回 403/404，需国内直连网络。

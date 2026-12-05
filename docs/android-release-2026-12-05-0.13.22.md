# Android 0.13.22（phone / tv）发行记录（2026-12-05，影视来源上游同步、新增 4 源至 25 源与运行时/hlsKey 加固）

冻结源码：`1194e0c`（标签 `v0.13.22`，手机与 TV WebView 提版至 `0.13.22 / code 145`）。本轮共构建 6 个兼容签名正式包（手机 3 包、TV WebView 3 包），均通过 `lintVitalPhoneRelease`、`lintVitalTvRelease`、`aapt`、`apksigner` 与 `ANDROID_RELEASE_OK (11/11)` 校验（含全部 25 个模块资源与兼容证书 `3a883cc4…53ab` 一致性）；原生电视版 `tvNative` 无影视来源界面，维持 `0.1.48 / code 49` 不变。

## 改动汇总

- **影视来源上游同步（4 源）**：
  - **黄果 AI（`huangguoai` `v1.0.1 → v1.0.2`）**：切至上游公开接口（移除停用的 `dx150-edge-v1` 加密通道，动态拉取分类），保留自建反代 `huoguo.skydeadpeng.online` 首位配置；按服务端 `sort` 倒序排列让「短剧 / 漫剧」优先展示，并对已下线分类（HTTP `410`）即时终止，不再轮询 17 个镜像超时。
  - **野果（`yeguo` `v1.0.1 → v1.0.2`）**：同步上游配置持久化与 `ygdj32.com` / `*.wgssxzmb.cc` / `*.ukbitjmg.cc`，并跟进最新 301 活跃域 `attract.mwfygywc.cc`（`*.mwfygywc.cc`）。
  - **MissAV（`missav` `v1.0.1 → v1.0.2`）**：切换主域至 `missav.ai` 并接入 5 域轮换（`ai`/`ws`/`live`/`fans`/`media`）与站点改版链接解析。
  - **青空（`sorani` `v1.0.1 → v1.0.2`）**：同步游客注册流程、播放地址兼容并新增「国漫」分类。
- **新增 4 个上游限制级源（默认关闭，总计 21 → 25 个外部源）**：
  - **黄果旧版（`huangguo-old` `v1.0.0`）**：旧 API 剧库（CloudFront 节点 + 访客会话）。
  - **短剧one（`duanju-one` `v1.0.0`）**：AI 短剧（`duanju.one`），补充 `format` 声明以兼容 302 跳转至 `cdn.duanju.one` 的无后缀 `/player/...` MP4 地址。
  - **黄豆（`huangdou` `v1.0.0`）**：精选短剧（6 域轮换、二进制 AES+GZIP 协议、静态 16 字节 `hlsKey`、直出 `/drama/list`）。
  - **潮流AV（`chaoliu` `v1.0.9`）**：分类视频（`mjv001`–`mjv015.com` 36 域轮换、年龄确认 Cookie、多画质选流）。
- **Android 外部源运行时与代理升级**：
  - `SourceRuntimeSupport.preserveIntegers()` 改写为线性非递归扫描器，修复长 JSON 字符串触发 Java 递归正则 `StackOverflowError` 的缺陷，并新增有界 `gzip`/`gunzip`。
  - `SourceModuleRuntime` 扩充 `IDS`（25 外部源）与 `hosts` 上限至 64、扩展 `STATE_SOURCES`、按源最小权限放行专属请求头与 `chaoliu` 年龄确认 Cookie / `Set-Cookie`，新增二进制 `fetch`（`Uint8Array` 请求体与 `binary: true` 响应）、JSON 对象型 `cacheSet`/`cacheGet` 及 `prepareMedia` 透传 `hlsKey`。
  - `SourceService` 放行 `chaoliu` 三段路径型 `seriesKey` 并在 `categories()` 兼容 `huangdou` 空分类哨兵 `{ items: null }`；`SourcePlaybackSessions`、`SourceMediaProxy`（`/s/<id>/hlskey`）与 `SourceCastProxy` 全链路支持 16 字节静态 `hlsKey`；`src/android/App.jsx` 设置页说明同步更新为 25 个外部影视来源。

## 验证

- 离线构建与单测：`node scripts/build-android-source-modules.cjs`（25 模块 / 50 锁定文件）、`check-android-source-bundle.test.cjs`（1/1）、`check-android-source-rhino.cjs`（25/25）、`run-source-module-runtime-tests.sh`（25 模块 / 12 项契约含 24 KB `preserveIntegers` 回归）、`run-source-playback-sessions-tests.sh`（46 项含 `hlsKey`）、`run-source-cast-tests.sh`（44 + 5 项）、`check-android-source-proxy.mjs`、`npm run check:android`（62/62 + 双向桥接校验）、`generate-android-update.test.mjs`（32/32）全部通过。
- 编译与发布校验：`lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease` 与 6 个安装包 `ANDROID_RELEASE_OK (11/11)` 全绿。
- 实网端到端验证（`categories → catalogPage → detail → resolveMedia → SourcePlaybackSessions.Session`）：`huangguoai`、`yeguo`、`huangguo-old`、`duanju-one`、`huangdou`（带 16B `hlsKey`）、`chaoliu` 均全链路通过；`sorani` 4 分类/目录/详情通过（取流需登录源站账号）；`missav` 当前网络仍遇上游 Cloudflare 403。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.22/code145（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.22/Hongguo-0.13.22-phone-release-compatible-arm64-v8a.apk) | `3efe69c5d341b06fd1d72b6c661bfbc10a8cdd2fe5acd134088aef499d154b20` | 6832459 |
| [phone 0.13.22/code145（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.22/Hongguo-0.13.22-phone-release-compatible-armeabi-v7a.apk) | `6f38b1b1664e8d7b723145e967c931f7309b4e2b7345b5975b6a69f91b565e93` | 6971480 |
| [phone 0.13.22/code145（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.22/Hongguo-0.13.22-phone-release-compatible.apk) | `1aa5a1f4ee8421c2740a22fa40a61969b022523034c3177964f78e464fb07012` | 8744531 |
| [tv 0.13.22/code145（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.22/Hongguo-0.13.22-tv-release-compatible-arm64-v8a.apk) | `1ee5e425005d9b05c5bba29153438459119fd8456a38945f4ed414fdf1c76444` | 6825899 |
| [tv 0.13.22/code145（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.22/Hongguo-0.13.22-tv-release-compatible-armeabi-v7a.apk) | `dbd72650699b9fe00c8d05a5797608b4d7c19c0865d68a559cbf0a26e205772a` | 6964920 |
| [tv 0.13.22/code145（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.22/Hongguo-0.13.22-tv-release-compatible.apk) | `a400309fb4103598fae293dd76ca28a3ec51d55ec6490c24e7b5e75cd6588b49` | 8737967 |

全部 6 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物及 `android/update-phone.json`、`android/update-tv.json` 完全一致；`android/update-tvnative.json` 维持 `0.1.48` 不变。

# Android 0.13.16（phone / tv）发行记录（2026-12-03，IPTV 省源直连修复与并发镜像提速）

冻结源码：`4a90129`（标签 `v0.13.16`，手机与 TV WebView 提版至 `0.13.16 / code 139`）。本轮在冻结源码上共构建 6 个兼容签名正式包（手机 3 包、TV WebView 3 包），均通过 `lintVital*`、`aapt`、`apksigner` 与 `ANDROID_RELEASE_OK (9/9)` 校验（兼容证书 `3a883cc4…53ab`）；原生电视版 `tvNative` 无 IPTV 直播界面，无改动维持 `0.1.45 / code 46`。

## 内容

- **修复 IPTV 省级源直连点击立即报错与防回归静态校验（`src/android/iptv-bridge.mjs`、`scripts/check-android-project.cjs`）**：
  - 补齐前端桥接白名单 `METHODS` 中缺失的 `'loadProvinceDirect'`，解决 `0.13.15` 点击「直接加载 XX IPTV」在 JS 层直接报 `直播操作无效` 的问题。
  - `scripts/check-android-project.cjs` 新增 `iptv_bridge_parity` 自动检查，强制校验 `iptv-bridge.mjs`、`IptvBridge.java` 与 `IptvPage.jsx` 的所有 `iptvCall` 方法双向一致。
- **全部 29 省 / 55 份省级 IPTV 源直连项目仓库 + 4 路并发镜像竞速 + gzip（`IptvDefaults.java`、`IptvStore.java`、`IptvHttp.java`）**：
  - `IptvDefaults.PROVINCE_SOURCES` 由旧版 6 省第三方外链全面替换为本项目 GitHub 仓库的 **29 省 / 55 份**直链（`https://raw.githubusercontent.com/skydeadpeng/hongguo-android-cast/main/iptv/isp/<code>-<isp>.m3u`），即使首次未拉取 `isp-registry.json` 也全部直连本仓库。
  - 新增 `fastly.jsdelivr.net` 与 `gcore.jsdelivr.net` 镜像节点；`IptvStore.fetchTextWithMirrors()` 升级为 **4 路并发竞速**（首波并发 `fastly` / `gcore` / `cdn.jsdelivr` / `gh-proxy.org`，缓存最快节点后优先单路试探 1.5s 超时再并发对冲），并新增 `validateFetchedText()` 拦截代理节点返回的 HTTP 200 HTML 拦截页或非 JSON 响应。
  - `IptvHttp.open()` 新增 `allowCompression` 开关，文本订阅与清单拉取启用透明 gzip 压缩，同时保持音视频代理链路 `Accept-Encoding: identity` 不变。
- **省/运营商智能联动与提示（`IptvDefaults.provinceIspsJson`、`IptvStore.java`、`src/android/IptvPage.jsx`）**：
  - `autoConfig.provinceIsps` 透出各省已收录运营商列表，前端选择省份时自动选中该省可用运营商（如选广东自动匹配联通，标注 `电信（同省兜底）`，并对暂未收录的天津/海南清晰提示并禁用直连按钮）。

## 验证

- `bash android/tests/run-iptv-tests.sh`：`IptvTest` **323 / 323 全绿**（含 29 省 / 55 份仓库直链校验、`provinceIspsJson`、并发镜像竞速、热命中与对冲故障转移、HTML/非 JSON 拦截过滤）。
- `npm run check:android`（62 / 62 + `ANDROID_PROJECT_OK ... iptv_bridge_parity`）、`npm run build:android:ui`、`lintVitalPhoneRelease`、`lintVitalTvRelease` 与 6 个安装包 `ANDROID_RELEASE_OK (9/9)` 全部零报错通过。
- 静音 `phone36` 模拟器真实 UI 点击验收（测完已关闭模拟器）：进入 `直播` → `+ 订阅` → 选 `广东`（自动选 `联通`）→ 点 `直接加载 广东联通 IPTV` → 4 秒内成功加载 **286 台**且旧 `精选直播（vbskycn）` 自动移除；切换 `广电` → 点 `直接加载 广东广电 IPTV` → 3 秒内切换至 **209 台**，全程无报错。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.16/code139（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.16/Hongguo-0.13.16-phone-release-compatible-arm64-v8a.apk) | `c4bcf6ccfab88513b67050eee008c7501e4de2a7e79282108300b6f98c7ee45d` | 6644308 |
| [phone 0.13.16/code139（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.16/Hongguo-0.13.16-phone-release-compatible-armeabi-v7a.apk) | `aa3a9304fff84012d206f2f339d3235110d948313c61616663fdb5159b9ad05b` | 6783329 |
| [phone 0.13.16/code139（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.16/Hongguo-0.13.16-phone-release-compatible.apk) | `0d6b35d000af1ecd549d73fb943e41d2b8158a1f4515236133d743dfdde39695` | 8556380 |
| [tv 0.13.16/code139（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.16/Hongguo-0.13.16-tv-release-compatible-arm64-v8a.apk) | `ad86f01c1a01e3aaeb3c2766b82827def666785f9fd29149d8b506ec730355b6` | 6636228 |
| [tv 0.13.16/code139（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.16/Hongguo-0.13.16-tv-release-compatible-armeabi-v7a.apk) | `3f0ecc00c36b36ad830afa5dea0b1bd018b3ac0b24041003dcf240c541cbc6df` | 6775249 |
| [tv 0.13.16/code139（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.16/Hongguo-0.13.16-tv-release-compatible.apk) | `0cfee2a1334cf86c1da380fd63dded3888535308802d3ef70b42cf599bdf0ac8` | 8548300 |

全部 6 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物及 `android/update-phone.json`、`android/update-tv.json` 完全一致；`android/update-tvnative.json` 维持 `0.1.45` 不变。

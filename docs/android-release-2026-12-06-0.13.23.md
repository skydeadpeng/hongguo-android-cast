# Android 0.13.23（tv）发行记录（2026-12-06，TV WebView 原生大屏输入弹窗与 IPTV 省份网格选择器）

冻结源码：`5a67a88`（标签 `v0.13.23`，TV WebView 提版至 `0.13.23 / code 146`）。本轮仅发 TV WebView 版 3 个兼容签名正式包（`arm64-v8a`、`armeabi-v7a`、通用双架构），均通过 `lintVitalTvRelease`、`lintVitalPhoneRelease`、`lintVitalTvNativeRelease`、`aapt`、`apksigner` 与 `ANDROID_RELEASE_OK (11/11)` 校验（含全部 25 个模块资源与兼容证书 `3a883cc4…53ab` 一致性）；手机端无行为变更维持 `0.13.22 / code 145`（`android/update-phone.json` 不变），原生电视版 `tvNative` 维持 `0.1.48 / code 49`（`android/update-tvnative.json` 不变）。

## 改动汇总

- **TV WebView 输入框根因修复与原生大屏输入弹窗**：
  - 修复 `src/android/bridge.mjs` 与 `NativeBridge.java` 的 `METHODS` 白名单此前漏注册 `showKeyboard` / `hideKeyboard` 导致 TV 按确认键始终无法唤起软键盘的缺陷，正式注册 `showKeyboard` / `hideKeyboard` / `promptTextInput`，并在 `scripts/check-android-project.cjs` 新增 `App.jsx` `nativeCall` 白名单静态一致性校验。
  - 在 `MainActivity.java` 新增顶部居中暗色原生输入弹窗 `promptTextInput`（全量 API 兼容 `minSdk 17` 零 `NewApi`）：使用系统原生 `EditText` 可靠拉起各类电视输入法与语音遥控器输入且不被软键盘遮挡，自动适配单行/搜索/URL/数字/密码/多行文本，内置「搜索 / 确定」「清空」「取消」遥控大按钮；同时加固 `showSoftKeyboard()` 为 `restartInput(web)` + `SHOW_IMPLICIT`/`SHOW_FORCED` 兜底。
  - 在 `src/android/tv-input-guard.mjs` 与 `src/android/App.jsx` 升级 TV 遥控输入守护：浏览态维持 `readOnly` 保证方向键顺滑滑过不卡死；按确认键弹出原生弹窗并用原生 prototype setter 准确回写 React 受控状态（单搜索框确认后自动提交，多字段表单仅回填不误提交）；外接蓝牙/USB 实体键盘支持免弹窗直接打字；新增 `DPAD_CENTER`（`keyCode 23`）与 IME 组合键（`isComposing`/`keyCode 229`）归一化处理及弹窗关闭防幽灵 click 重入。
- **全新 TV 大屏选择器 `TvSelect` 替换全端 TV `<select>`**：
  - 新增 `src/android/TvSelect.jsx` 及 `style.css` / `iptv.css` 样式（手机端原样保留原生 `<select>`），TV 端改为遥控器触发按钮 + 居中暗色模态浮层；在 `useTvNavigation` 新增模态焦点陷阱（锁定在最顶层 `[role="dialog"][aria-modal="true"]` 内不穿墙）、`tvdialogback` 返回键优先拦截及关闭后焦点精准还原，并补齐 TV 全局 `:focus` 高亮外框。
  - 全面替换 7 处 TV 可触达原生 `<select>`：`IptvPage.jsx` 归属省份（「自动检测」置顶 + 5 列 31 省大卡片网格，标注「暂未收录」）与运营商（5 项大按钮列表，标注「同省兜底」）、`App.jsx` 详情页清晰度/播放倍速/播放解码引擎、`TvBoxPage.jsx` 默认解析接口与 `SourcesDesktop.jsx` 播放线路。

## 验证

- **离线单测与静态校验**：`npm run check:android`（66/66，含 `check-android-tv-navigation.test.mjs` 新增按键归一化、弹窗配置提取、React 受控值回填与省份 5 列网格导航测试及双向主桥接/IPTV 桥接校验）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）全绿。
- **编译与发布校验**：`npm run build:android:ui`、`lintVitalTvRelease`、`lintVitalPhoneRelease`、`lintVitalTvNativeRelease` 及 3 个 TV 兼容签名包 `ANDROID_RELEASE_OK (11/11)`（对比 `0.13.22` 兼容证书一致）全绿。
- **静音 TV 模拟器（`tv34_dpad` API 34，`-no-audio` + `STREAM_MUSIC = 0`）端到端实测**：
  - IPTV 订阅源管理：遥控器打开「选择归属省份」5 列网格流畅滚动到底行（新疆）并选定「福建」，关闭后焦点精准还原、自动解锁并匹配「运营商：电信」且显示「直接加载 福建电信 IPTV」；打开「选择运营商」按返回键仅关弹窗不退管理页。
  - IPTV 手动导入 URL 框：按确认弹出顶部暗色原生输入框并自动拉起电视软键盘，输入后收键盘点「确定」准确回填并激活「导入订阅」按钮。
  - 红果搜索页：方向键滑过搜索框不卡死；按确认弹出「搜索短剧名称」弹窗与搜索键盘，输入 `ai` 回车自动提交并加载 19 条真实剧集结果；详情页播放设置选择器展示完整，`logcat` 零 `AndroidRuntime:E` / `HongguoWebView:E`（验收完毕已关机）。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [tv 0.13.23/code146（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.23/Hongguo-0.13.23-tv-release-compatible-arm64-v8a.apk) | `461838878037889f30731cf788cd9f4f08b4b5828948f70a1c105f783b56a340` | 6831947 |
| [tv 0.13.23/code146（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.23/Hongguo-0.13.23-tv-release-compatible-armeabi-v7a.apk) | `ad39dc465a48dee83f87fbbd33bad8ff0d8b57a48d8a61c796bb7cd58665e102` | 6970964 |
| [tv 0.13.23/code146（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.23/Hongguo-0.13.23-tv-release-compatible.apk) | `df1753faff44cd6e4b150f940940aa24cfd0bec6646f221ea649cf433ceab24d` | 8744015 |

全部 3 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物及 `android/update-tv.json` 完全一致；`android/update-phone.json` 维持 `0.13.22`、`android/update-tvnative.json` 维持 `0.1.48` 不变。

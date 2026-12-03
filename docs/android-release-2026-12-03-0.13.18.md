# Android 0.13.18（phone / tv）发行记录（2026-12-03，修复影视来源模块打包缺失与防回归校验）

冻结源码：`8472632`（标签 `v0.13.18`，手机与 TV WebView 提版至 `0.13.18 / code 141`）。本轮在纯净冻结源码（不含工作区未提交的 IPTV 在研改动）上共构建 6 个兼容签名正式包（手机 3 包、TV WebView 3 包），均通过 `lintVital*`、`aapt`、`apksigner` 与升级后的 `ANDROID_RELEASE_OK (10/10)` 校验（兼容证书 `3a883cc4…53ab`）；原生电视版 `tvNative` 无影视来源界面，维持 `0.1.46 / code 47` 不变。

## 根因与修复

- **修复 `0.13.17` 点击「打开影视来源」报错（`scripts/build-android.sh`）**：
  - `android/app/build.gradle` 虽声明引入 `build/generated/androidSourceModules/assets`，但 `scripts/build-android.sh` 此前未自动调用 `node scripts/build-android-source-modules.cjs`，导致 `0.13.17` 在全新干净工作树构建时漏打全部 21 个 `assets/source-modules/*` 资源，打开影视来源即触发模块读取报错。
  - 修复 `scripts/build-android.sh` 在每次 `npm run build:android:ui` 后强制执行 `node scripts/build-android-source-modules.cjs`，保证任何干净目录或 `./gradlew clean` 后的构建都完整生成并哈希校验全部 21 个影视来源模块。
- **新增发布安装包内置模块防回归校验（`scripts/check-android-release.mjs`）**：
  - 发布校验脚本由 9 项扩充至 **10 项**，通过 `aapt list` 强制检查每个手机/TV 正式 APK 内必须存在 `assets/source-modules/index.json` 与全部 21 个模块的 `manifest.json` / `main.js` / `runtime.js`（已反测确认对缺失资源的 `0.13.17` 包会立刻失败拦截）。

## 验证

- `node scripts/check-android-source-bundle.test.cjs`、`npm run check:android`（62/62 + 主桥/IPTV 双向校验）、`lintVitalPhoneRelease`、`lintVitalTvRelease` 与 6 个安装包 `ANDROID_RELEASE_OK (10/10)` 全部零报错通过。
- 逐包解压核对全部 6 个 APK 均包含 `assets/source-modules/index.json` 与 21/21 个 `runtime.js` 模块。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.18/code141（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.18/Hongguo-0.13.18-phone-release-compatible-arm64-v8a.apk) | `c99959a7d9ebe5fc2cca937f723b87ed17e5cd451cea1bc7ab49fb675c04f5bb` | 6654764 |
| [phone 0.13.18/code141（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.18/Hongguo-0.13.18-phone-release-compatible-armeabi-v7a.apk) | `4f679394157f550256f5bbb40a0d5b36f3829fd62f17f93cc5434eb1cbe634c9` | 6793785 |
| [phone 0.13.18/code141（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.18/Hongguo-0.13.18-phone-release-compatible.apk) | `15612797794fe5a56a65a63cab7eda8d539c5588b6da64d48142e876a922e448` | 8566836 |
| [tv 0.13.18/code141（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.18/Hongguo-0.13.18-tv-release-compatible-arm64-v8a.apk) | `c24ce4ed26ab2ab2a623d9331a1e701a1736f33a2fc4e40382c3f638479fef05` | 6646204 |
| [tv 0.13.18/code141（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.18/Hongguo-0.13.18-tv-release-compatible-armeabi-v7a.apk) | `cdc4de623c91f49a8df637eb0759f4c53ceaf7aaf5c372cb59042eb6a0a141ba` | 6785221 |
| [tv 0.13.18/code141（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.18/Hongguo-0.13.18-tv-release-compatible.apk) | `3955ffd72ced5d5f74f4c7fa8b54a295e882c9a9594f15ec3feb7da60251c442` | 8558272 |

全部 6 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物及 `android/update-phone.json`、`android/update-tv.json` 完全一致；`android/update-tvnative.json` 维持 `0.1.46` 不变。

# Android 原生 TV 版 `tvNative 0.1.63` 发行记录（2027-01-02）

## 发行标识

- **冻结源码提交**：`ebd8190`
- **发布仓库**：`skydeadpeng/hongguo-android-cast`
- **原生 TV 版（无 WebView）**：`0.1.63`（`versionCode = 64`，`minSdk = 21`，标签 `v0.1.63`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.1.63
  - 更新清单：`android/update-tvnative.json`（`minSdk = 21`，含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段）
- **手机 / TV WebView 版**：本轮未发包（WebView `IptvPage.jsx` 已读取 `geoProvince` / `geoIsp`，不受影响），维持 `0.13.38`（`versionCode = 161`），`android/update-phone.json` 与 `android/update-tv.json` 保持不变
- **签名证书**：沿用兼容证书（SHA-256 `3a883cc41a4ce34b462a8c12c0d289e6c985d3e2c0d6ecf2b516b5cc75e353ab`），Android 5.0+ 设备可直接覆盖升级并完整保留本机数据；Android 4.2–4.4 老设备由 `UpdatePolicy` 自动保留在 `0.1.48`。

## 核心修复（原生 TV IPTV「省源直连」省份与运营商选择失效）

1. **对齐 `autoConfig` 键名读取**：
   - 根因：`TvIptvActivity.showProvinceMenu()` 与 `showProvinceGridPicker()` 误读 `autoConfig.optString("province")` / `optString("isp")`，而 `IptvStore.buildAutoConfigJsonLocked()` 实际仅返回 `geoProvince` / `geoIsp`，导致当前省份恒为空：菜单始终显示「自动检测」、网格 ✓ 不动、一键加载报「请先选择所在省份」，且选运营商时会传空省份把已存省份清掉。
   - 修复：`showProvinceMenu()` 改为读取 `geoProvince` / `geoIsp`。
2. **补齐选省默认运营商与联动反馈**：
   - 新增 `pickProvinceIsp()`（对齐 WebView 端逻辑：当前运营商可用则沿用 → 该省首个可用运营商 → 当前运营商 → `telecom`），防止运营商为空（归一化为 `other`）时被 `IptvStore.saveGeoOverride` 丢弃所选省份。
   - `showIspPicker()`：未选省份时提示并跳转省份网格；首项改为「自动检测（清除省份锁定）」，选中时同时清空省份锁定。
   - 为 `runStoreAction` 增加成功回调重载，保存省份、运营商或切换「纯本省源模式」后自动重开省源菜单即时显示更新结果。

## 产物与 GitHub Releases 公开 API 回读核对（2/2 一致）

| 通道 / 标签 | 文件名 | 字节数 | 本地与 GitHub API 服务端 SHA-256 |
| --- | --- | ---: | --- |
| `tvNative` (`v0.1.63`) | `HongguoNative-0.1.63-tvNative-release-compatible-arm64-v8a.apk` | `28,622,493` | `2b3cd25802acfda92e92b7fbd1fe1a4cf67af4dd9c3d2f93bcd6bb9748407435` |
| `tvNative` (`v0.1.63`) | `HongguoNative-0.1.63-tvNative-release-compatible-armeabi-v7a.apk` | `28,415,301` | `10d56cfec94e420aee89c7db0c1ea158fb9eecf293f58f0082678bfc19c8dfc3` |

## 验证汇总

- **离线单测与静态门禁**：
  - `npm run check:android`（68/68 + `ANDROID_PROJECT_OK`）
  - `generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）
  - `IptvTest`（507/507）
- **独立洁净构建与实包核验**：
  - 基于 `publish/main`（`445e143`）洁净临时 worktree 仅合入本次修复并冻结 `ebd8190`（排除主工作区未提交的无关开发改动），完成 `scripts/build-android.sh --tvnative-release-compatible` 与 `lintVitalTvNativeRelease`（零错误）；`apksigner verify`（兼容证书 SHA-256 一致）、`aapt dump badging`（`versionCode=64`、`versionName=0.1.63`、`sdkVersion=21`、非 debuggable）、分架构原生库检查（`arm64-v8a` / `armeabi-v7a` 各仅含对应目录）及 GitHub 公开 Releases API 服务端 SHA-256 摘要与字节数 2/2 一致性校验全部通过。
- **已知限制**：本轮验证环境未连接物理 TV 或运行中的模拟器，未执行 IPTV 省源菜单实机点击验收。

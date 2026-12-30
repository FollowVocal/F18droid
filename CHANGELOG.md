# Changelog

Public releases are listed first in reverse chronological order. Historical internal development records are preserved below the divider without rewriting their original dates or evidence.

## [0.4.0] - 2026-12-31

**Public Release.** versionName `0.4.0`, versionCode `1522`, tag `v0.4.0`, commit `93ada4eb5a576da8913e787548cd2598c87be790`, package `org.f18droid.panel.preview`.

This release is based on the audited R118.6 display-system source. It keeps the existing Preview internal test certificate (DN contains `NOT FOR RELEASE`; not a Google Play production signature).

### Added

- **Real DisplayCutout handling:** reads the Android DisplayCutout Region, classifies camera cutout windows, applies deep-rectangle safety checks, rejects invalid Regions, and falls back to original geometry.
- **Runtime cutout refresh:** display mode changes publish or retract cutout information; `none` falls back to the original SystemAperture and idle state avoids repeated refreshes. Non-fullscreen modes do not pursue physical cutout alignment.
- **SpringBoard lock-screen preference protection:** atomic updates preserve Managed/mobile plist keys, owner/group/mode, and SELinux xattrs.
- **Automated test expansion:** PhoneDisplay, DisplayCutoutPath, ApertureGeometry, display mode/defaults/settings, and fwprep SpringBoard preference tests.
- **Camera and imaging (developed after 0.3.0; first public inclusion in 0.4.0):** D93 camera controls for 0.5× ultra-wide, 1×/2×, and a 5× telephoto compatibility shortcut; Live Photo capture and metering integration; HEIF/HEIC bridge with EXIF injection and photo metadata synchronization. The 0.4.0 smoke test covered camera launch and the top flash control only; full regression of these paths is not claimed.
- **Graphics updates (developed after 0.3.0; first public inclusion in 0.4.0):** Mesa Turnip driver included in the default GPU build, plus GLES2/GLES3 compatibility work in the GPU host path. Packaging Turnip does not verify full Adreno 840 hardware compatibility.

### Improved

- **Dynamic Island geometry:** constrained native aperture height, top safe gap, and side content scale; status-bar time and icons avoid the island.
- **D93 (iPhone 16 Pro) display adaptation:** native 402 pt profile geometry and real-device waiting-state Dynamic Island / status-bar layout.
- **Status-bar avoidance:** measured D93 left/right spacing around the island shows no overlap.
- **SystemAperture compatibility (limited scope):** standby and compact Live Activity states work; full Live Activities lifecycle is not claimed.
- **Preview in-place upgrade continuity:** 1521 → 1522 in-place installation was verified on the smoke device with package, UID, signature, and Guest data preserved.

### Fixed

- Invalid or unsupported DisplayCutout data is rejected and falls back to stock geometry instead of propagating an invalid cutout specification.
- Runtime cutout state is refreshed or retracted correctly when switching display modes; `none` restores stock SystemAperture behavior without idle duplicate refreshes.
- SpringBoard lock-screen plist updates preserve existing managed keys, ownership, mode, and SELinux metadata.

### Release verification and scope

- **APK:** `F18droid-0.4.0.apk` (29,207,244 bytes)
- **APK SHA-256:** `191cef45a8ba6281123a3bd5497cf54329f0e77d04d7cbb9df1453b3f8a17c18`
- **Preview certificate SHA-256:** `f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f`
- **Release:** https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0
- **Not included:** Apple Photographic Styles, Tone/Color palettes, full Live Activities lifecycle, Bilibili IJK/XPC fixes, cellular network, and Bluetooth adaptation. Turnip is packaged, but Adreno 840 full hardware compatibility is NOT VERIFIED.
- **Known issues:** Persistent Navigation Bar has no visible effect when enabled; Bilibili official IJK player detail page shows a black screen. See [docs/KNOWN-ISSUES.md](docs/KNOWN-ISSUES.md).

## [0.3.0] - 2026-12-25

**Preview release (`0.3.0-preview`, versionCode `1239`, Pre-release).** Published from the R117.8 verified baseline; earlier 1236/1237 Preview builds and their tags remain preserved. Package `org.f18droid.panel.preview`; existing Preview signing certificate retained.

### Added

- **Camera disable/enable:** runtime camera gate rejects new preview/capture/recording/zoom connections and releases the Android camera when disabled; re-enabling reopens preview.
- **Camera video audio path:** improved video AAC audio track capture and camera microphone device registration.
- **LogCenter log management:** read-only log classification, cleanup preview and confirmation, cleanup audit, retention/rotation limits, and protected-path checks. Automatic log rotation was not implemented.
- **StorageActivity physical usage:** reports allocated blocks (`st_blocks * 512`) separately from logical size, detects sparse files, and identifies hard links/symlinks.
- **Full SHA-256 duplicate detection:** streams complete hashes for same-size candidates without following symlinks; hard links are counted once.
- **Reclaimable-space analysis:** theoretical, safe, and owner-approval estimates are read-only estimates, not already-released space.
- **Simplified F18 Settings UI:** simplified camera, microphone, frame-rate, icon, theme, and log wording, with storage and log management entries.

### Improved

- Camera photo and video recording paths from the R117.8 baseline.
- Storage scan cache: 60-second TTL, head/tail fingerprint validation, fingerprint recalculation after scan completion, and filtering of high-frequency runtime noise.
- Device identity and photo metadata synchronization retained from the R117.x camera work.

### Fixed

- CMCapture `CaptureSourceInfo` cache was not invalidated during capture-source preparation.
- Camera microphone device registration and video AAC audio track capture.
- Storage misreported sparse file logical size as physical usage and could reuse stale scan caches.
- Preview upgrade path compatibility and restoration of the R117.8 wallpaper cache, CoreBrightness registry, and launchd trimming policy in the 1239 recovery build.

### Release metadata

- **Baseline commit:** `977b54969a42580ed7a2b21c7ce728e37efac8fa` (R117.8); recovery build commit `103b7b6fd1366b160781b501182e16637ac0b99d` (version metadata only).
- **APK:** `F18droid-0.3.0-preview-recovery-1239.apk` (25,573,452 bytes)
- **APK SHA-256:** `fe1c8f9c0884dc58f39fd9541b897742d6245fec17eaed248b39c404a6c578a8`
- **Tag:** `v0.3.0-preview-build1239`
- **Known limits:** experimental Preview; GPU/Bluetooth/cellular not fully adapted; automatic log rotation not implemented; reclaimable space figures are estimates.

## [0.2.0-alpha.1] - 2026-12-23

**Public test Pre-release (versionCode `1222`).** Wi-Fi consolidation build without Bluetooth H4.

### Added

- Wi-Fi control-bridge fixes and regression tests for write-failure retry and reconnect replay.
- Named Wi-Fi release matrix tests and real-device Wi-Fi/GPU/Home Ready validation in the Preview line.

### Improved

- Wi-Fi link, association, SSID, BSSID, RSSI, band, IPv4, mask, and gateway synchronization with the Android host.
- Production GPU environment variables, FPS overlay, Settings, and display modes retained from the preceding baseline.

### Fixed

- `hostlink.cpp` Wi-Fi control command cursor no longer advances when a write fails, preventing `kCmdScan` loss.
- Background Wi-Fi sessions use a cursor-aware path so reconnects can replay pending commands.

### Release metadata

- **APK:** `F18droid-0.2.0-alpha.1-preview.apk`
- **Package:** `org.f18droid.panel.preview`
- **Signing:** existing Preview internal test certificate (SHA-256 `f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f`)
- **Known limits:** Wi-Fi bridge syncs host network state; Android owns the radio. Real AP disconnect/reconnect, Bluetooth, cellular, and camera were outside this release scope.

---

## Historical development records

The entries below are retained from earlier internal development records for traceability. They are not additional public Releases.

## R116.10.6 — Display Defaults Reset, Navigation Bar Insets & Feedback Repository Fix

**状态：已实现；主机离线验证通过；尚未构建新 APK；真机验证待进行。**

- 新增 **Restore Display Defaults / 恢复默认显示设置**（Settings → Display）：确认对话框后以单个 SharedPreferences 事务恢复 `display_mode=auto`、`pixel-perfect=false`、390 pt 默认宽度与 `scale=auto`；保留省电模式 AUTO 倍率逻辑，不删除 Guest 数据、不清理 Shader Cache、不改导航栏/输入法/GPU/壁纸偏好；恢复后刷新 Settings 并通知 `PanelView` 重算布局、清理旧触摸状态；界面大小与渲染质量提示需重启 Guest。
- 新增 `DisplayDefaults.java`、`NavigationInsets.java`；调整 `MainActivity.applyPanelInsets()`、`Device.phoneDisplay()` / `rememberNavigationInsets()`、`PhoneDisplay.usablePanel()`、`PanelView.layoutScreen()`，尝试兼容 ColorOS Android 17 手势导航 insets，避免重复扣除并保留旧行为回退。
- 反馈入口修正：`AppInfo.OFFICIAL_REPO = FollowVocal/F18droid`、`FEEDBACK_URL = https://github.com/FollowVocal/F18droid/issues`；`AppInfo.UPSTREAM_REPO = tiann/iDroid` 与上游源码链接保持不变；补齐日文反馈资源，新增静态 URL 测试 `test_17_feedback_repository_url`。
- 离线验证：PhoneDisplayTest 105、DisplayModeTest 1310、DisplaySettingTest 7、DisplayDefaultsTest 52、NavigationInsetsTest 32、NavigationLayoutTest 62、Settings UI 17/17、identitytest 8/8、翻译检查、完整 javac 170 class 均通过。
- 尚未验证：R116.10.6 修复未进入正式 APK；Persistent Navigation Bar 在 ColorOS 上的实际有效区域、显示恢复默认真机点击与重启行为均需新候选 APK 复验。上游 `#4302` 提供不同 insets 处理思路，尚未移植。

## R116.10.4 — Final Device Regression Preparation (1207)

**状态：已实现（测试准备与构建）；离线验收通过；1207 随后在 DEV-A 实机回归；未公开发布。**

- 修正 1206 独立签名实验包的签名不连续问题：使用原 Preview 签名 `preview-test.jks` 重建 1207 实验 APK（`F18droid-v0.1.116.10.3-display-experimental.apk`），包名 `org.f18droid.panel.preview`，证书 SHA-256 与 R116.10-RC1 一致。
- 保留 1196–1206、R116.10-RC1、1204 INPUTTRACE/HID_DRAIN、1206 独立签名实验 APK、GPU Checker 与 `preview-test.jks`；未覆盖历史 APK。
- 完成显示/输入/GPU 测试矩阵、设备分配、日志命名（`F18droid-logs-`，兼容 `idroid-logs-`）、回滚方案与隐私验收文档；未修改 GPU/输入/显示生产源码。
- 已离线验证：PhoneDisplayTest 105、DisplayModeTest 1310、DisplaySettingTest 7、Settings UI 15/15、identitytest 8/8、翻译检查、完整 javac 168 class；1207 APK 签名、zipalign、ABI、组件与隐私扫描通过。
- 实机记录（R116.10.5 DEV-A，1207）：安装/启动/显示模式/Pixel-perfect/生命周期与 Spotlight 输入大部分通过；**Persistent Navigation Bar DM-06 异常**；多指、Pixel-perfect 406pt/2× 触摸、完整稳定性、逐 Format GPU 矩阵 = **NOT TESTED**。

## R116.10.3 — Display Experimental Build (1206)

**状态：已实现并构建独立实验 APK；离线验收通过；未实机验证（NOT TESTED）。**

- 基于 `r116.10.2-upstream-display` 构建 1206 独立签名实验 APK（`org.f18droid.panel.preview`，`versionName=0.1.116.10.3-display-experimental`），使用独立实验证书，不改 Preview 签名。
- 验收 Auto/Fit/Fill/Native、Pixel-perfect、406 pt、`usablePanel`、`hairlineSnap`、`snapToHostRim`、F1/F2/F3 与隐私组件；APK 64 条目、ARM64 库、kernel PACE=1/DIAG=0、GPU Bundle 与 RC1 逐字节一致。
- 明确未修改 GPU Feature 白名单、Maintenance8、Metal2Vulkan、`#1587`、AegirPoster、F1/F2/F3、Guest kbd/UIKit、HID、固定 Swap；未推送/未公开发布。
- 后续 R116.10.4 因签名连续性重建为 1207；1206 文件原样保留。

## R116.10.2 — Upstream Display Integration (#1860 / #1896)

**状态：已实现；离线验证通过；随后在 1207 DEV-A 实机覆盖主要显示路径；导航栏 insets 真机仍有异常。**

- 整合上游 `#1860` 物理比例高度与 `#1896` Pixel-perfect / 406 pt：`PhoneDisplay` 支持 320/346/390/406/460/520 pt、物理比例高度与偶数 Points 高度；新增 `pixel-perfect` 偏好，默认关闭。
- `Device.phoneDisplay()` 统一 Settings 预览、Kernel `--phone-display` 与 GPU 几何；`PhoneDisplay.usablePanel()` 扣除 Persistent Navigation Bar insets；`MainActivity.applyPanelInsets()` 缓存 insets 供后台启动线程使用。
- `DisplayMode.hairlineSnap()` 对应上游 hairline 补偿；`PanelView` 使用同一显示矩形绘制与触摸归一化；保留 Auto/Fit/Fill/Native；手动 `--panel` 兼容，非法 `--panel` 继续拒绝。
- 修复 `#1860` review 提出的显式 `--panel` 与导航栏有效区域两个边界问题（离线）。
- 离线验证：PhoneDisplayTest 105、DisplayModeTest 1310、DisplaySettingTest 7、Settings UI 15/15、identitytest 8/8、翻译、完整 javac 168 class。
- 尚未验证/后续：不同 DPI、SurfaceControl 裁切、系统边缘手势、insets 时序需真机；未移植上游 360 pt、Auto 宽度、旋转/`surfaceScale`、顶部手势条与 `RimTouch`。

## R116.10.1 — Display Mode + Shader Fallback Research

**状态：显示模式已实现并离线验证；Shader 降级仅研究/离线验证，未合入生产配置；尚未真机验证。**

- 新显示模式 Auto / Fit / Fill / Native 与 Settings → Display 持久化（`display_mode`）；Auto 沿用历史 Fit 算术；Fill 等比例放大裁切、不拉伸；Native 1:1 居中（大于视图时回落 Fit）。
- 不修改 Guest 原生分辨率、GPU Viewport 或固定 Swap 参数；黑边根因在源码层定位为旧 `PanelView` 固定 Guest 比例 Fit 居中。
- Shader `#1587` 隔离研究与离线验证：证明 nearest pixel-coordinate sampler + 动态常量整数偏移子集的数学等价、SPIR-V 编译/验证与线性反例；目标 Spotlight `cnnConvWinograd` Kernel 适用性 **UNKNOWN**，未修改正式 GPU Feature 白名单、Maintenance8 或 Metal2Vulkan。
- 未构建 APK、未分配 versionCode、未修改历史 APK。

## R116.10 — UI Refresh, F1/F2/F3 Input Fixes, Log Naming & Privacy Build Prep

**状态：已实现；主机离线验证通过；F1/F2/F3 与输入链路随后在 1207 DEV-A 实机验证（多指 NOT TESTED）；隐私构建仅预审。**

- 合并 Settings 分类页与本地化 `#2780`、统一 Material AlertDialog `#2048`，新增无设备 Settings UI 兼容性测试。
- 合并 F1/F2/F3（保留原始提交，`--no-ff`）：F1 final UP/CANCEL 清理剩余真实触摸 slot；F2 生命周期边界取消活动触摸；F3 同步触摸 slot 与连接代次（`PanelLink.connectionGeneration` / `PanelView.linkGeneration`）。
- 日志归档统一为 `F18droid-logs-YYYYMMDD-HHMMSS.zip` / `F18droid-logs/`，新增 `scripts/f18droid-logs.py` 与旧 `idroid-logs-*.zip` 读取兼容；LogShare 命名与旧日志兼容测试通过。
- 可选 `IDROID_PRIVACY_BUILD=1` 路径映射预审（默认关闭）及 5 项预检测试；未修改 GPU 白名单、Maintenance8、Metal2Vulkan、AegirPoster、HID 线格式与固定 Swap。
- 离线验证：Settings UI 13/13、PanelOutbox/Stress、hidpacktest、inputlifetest、翻译、LogShare 56 项、旧日志兼容 7 项、Privacy 5 项、完整 javac 161 class；未分配正式 versionCode、未发布 APK。
- 实机补充（DEV-A 1207）：普通触摸、CANCEL、Spotlight、软键盘中英文、删除、前后台/重启恢复通过；多指 = **NOT TESTED**；Persistent Navigation Bar 异常。

## R116.9 — GPU Compatibility Development

**状态：已实现并移植；主机/离线验证通过；实机验证待定（PENDING）。**

- 从 R116.8 / 1196 基线移植 8 项 A 类 GPU 修复并保留独立提交/补丁：GPU 客户端握手不持全局锁（#2610）、host 控制连接关闭等待（#3065）、signal backtrace 行计数 clamp（#2966）、Metal2Vulkan scalar fragment color 直接使用已知成员值、1D texture array 单层视图按 1D 处理、reims-vgpu pipeline identity、`setAlphaTestReferenceValue:` 转发、接受 `setPrimitiveRestartEnabled:`。
- 构建 1197 候选（`F18droid-v0.1.0-alpha.1-preview-r116.9.apk`）；`verify-kernel-build`、reims bundle、GPU host/shim、签名与逐条目差异验收通过；GpuInitPolicyTest、gpulocktest、test_gpu_control_wait、vulkanadapttest、Metal2Vulkan 定向测试通过。
- 已知限制：Metal2Vulkan 全量运行仍有历史/工具链校验失败（2586 passed / 38 failed / 18 ignored），未宣称全量通过；PanVK 未集成；隐私构建实验未进入 1197；8 项修复的设备场景、1196 继承 GPU 初始化/Adapter/PeerWatcher 交互与闪屏回归 = **PENDING**；GPU 低版本路径与广泛兼容性未验证。

## 早期内部基线归档

- **0.367-research（versionCode 367）：** 项目/应用统一更名 F18droid、集中身份配置、本地化品牌文案、独立 Intent action、host 脚本与 BootGuardTest 修复；未完成实机验收。
- **0.366-research：** 移除上游更新检查与 iOS27 产品入口，建立独立 applicationId/应用名/签名集中配置。

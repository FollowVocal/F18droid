# F18droid

**面向 ARM64 Android 设备运行 iOS Guest 环境的实验性兼容层。**

F18droid 基于开源项目 [tiann/iDroid](https://github.com/tiann/iDroid)（GPL-3.0-or-later）的非官方分支，与 Apple、Google、OPPO、MediaTek 及上游作者无隶属、赞助或背书关系。当前固定 Guest 目标为 **iPhone14,7 / iOS 18.6.2 (22G100) / Darwin 24.6.0**。本仓库不包含 Apple 专有固件、IPSW 或系统镜像；固件准备请用户按适用法律与 Apple 条款自行完成。

## 当前版本

- **版本：** F18droid **0.4.0**（Public Release / CURRENT STABLE BASELINE）
- **versionName / versionCode：** `0.4.0` / `1522`
- **Git Tag / Commit：** `v0.4.0` / `93ada4eb5a576da8913e787548cd2598c87be790`
- **发布分支：** `release/v0.4.0`
- **包名：** `org.f18droid.panel.preview`
- **应用显示名：** F18droid
- **签名：** 沿用既有 Preview 内部测试证书（`preview-test.jks`，SHA-256 `f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f`，DN 含 `NOT FOR RELEASE`）。**这不是 Google Play 正式发行签名。**
- **APK：** `F18droid-0.4.0.apk`（29,207,244 bytes）
- **APK SHA-256：** `191cef45a8ba6281123a3bd5497cf54329f0e77d04d7cbb9df1453b3f8a17c18`

## 0.4.0 主要更新

- 灵动岛几何优化：约束原生灵动岛高度、顶部安全间距与侧边内容缩放，状态栏时间/图标避让。
- 真实 DisplayCutout 识别：读取真实 Region、开孔形状分类、深矩形安全判断、无效 Region 拒绝与原厂几何回退。
- 运行期开孔刷新：Auto/Fill/Native/Pixel-perfect 切换时发布/回退开孔信息，`none` 回退原厂 SystemAperture。铺不满屏幕的模式不追求灵动岛与物理开孔对齐。
- SpringBoard 锁屏配置保护：原子更新保留 Managed/mobile plist 的键、owner/group/mode 与 SELinux xattr。
- 自动化测试完善：显示几何、DisplayCutout、显示模式/设置与 fwprep SpringBoard 偏好测试。
- 原生 SystemAperture 待机与紧凑态兼容；不宣称完整 Live Activities 生命周期。
- Preview 原位升级连续性：1521→1522 `adb install -r` 在 DEV-B 验证成功，UID `10501`、包名、签名和 Guest 数据保持。

### 0.4.0 不包含

Apple Photographic Styles、原生 Tone/Color 调色盘、完整 Live Activities 生命周期、B 站官方 IJK/XPC 修复、蜂窝网络、蓝牙新适配。Turnip/Vulkan driver 与 1521 使用相同哈希资产，但**已打包不代表已在 Adreno 840 上完成完整硬件兼容性验证（NOT VERIFIED）**。

## 下载与安装

公开下载入口：**https://github.com/FollowVocal/F18droid/releases**

当前版本：https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0

1. 下载 `F18droid-0.4.0.apk`、`SHA256SUMS` 及相关文档，核对 APK SHA-256。
2. 本版本沿用 Preview 内部测试签名，不是 Google Play 正式签名；请仅从本仓库 Releases 获取安装包。
3. 已安装 0.3.x Preview（包名 `org.f18droid.panel.preview`、签名一致）的设备可原位升级：`adb install -r F18droid-0.4.0.apk`。
4. **不要卸载旧版、清除应用数据或重建 Guest root。** 如遇签名冲突，立即停止并反馈，不要以清数据绕过。
5. 首次启动可能需要数十秒完成 Guest 启动；出现锁屏时可从屏幕底部上滑解锁。
6. 回退基线 1506 与完整回退说明见发布资产 `ROLLBACK-GUIDE.md`；版本登记见 [`VERSION-BASELINE.md`](VERSION-BASELINE.md)。

## 已知问题

完整列表见 [`KNOWN-ISSUES.md`](KNOWN-ISSUES.md)。当前包括：

- Persistent Navigation Bar 开启后没有实际显示（D93 FAIL）。
- D93 横屏及其他三个方向未验证（NOT VERIFIED）。
- D27 尚未完成实机验收（BLOCKED）。
- Live Activities 完整展开、收起、锁屏与横屏生命周期未验证。
- Surface 尺寸变化与真实非法开孔文件回退未完成实机验证。
- 相机仅验证启动与顶部闪光灯控件，不代表拍照、HEIF、Live Photo 或视频全部通过。
- GPU 多平台兼容、蓝牙、蜂窝网络仍非稳定支持范围。

## 历史与并行资产

- **1522 / 0.4.0**：CURRENT STABLE BASELINE（Public Release）。
- **1506**：HISTORICAL STABLE BASELINE / ROLLBACK。
- **1507**：GPU EXPERIMENTAL ASSET（独立 GPU 实验资产）。
- **1521**：HISTORICAL CANDIDATE（D93 实机验收历史资产）。
- **R118.5.3.2**：SUSPENDED / ARCHIVED。

## 开发与反馈

- 构建说明：[BUILDING.md](BUILDING.md)、[BUILD.md](BUILD.md)
- 更新日志：[CHANGELOG.md](CHANGELOG.md)
- 已知问题：[KNOWN-ISSUES.md](KNOWN-ISSUES.md)
- 贡献与分支约定：[CONTRIBUTING.md](CONTRIBUTING.md)
- 问题反馈：https://github.com/FollowVocal/F18droid/issues （请附脱敏日志与设备/版本信息；不要上传 keystore、密码、令牌、APK、Apple 固件或未脱敏日志）

## 许可证与商标

F18droid 采用 GNU GPL v3.0 或更高版本（GPL-3.0-or-later）。`metal2vulkan` 与 `reims-vgpu` 按 GPL-2.0-or-later OR LGPL-3.0-or-later 提供；`libadrenotools` 与 `linkernsbypass` 按 BSD-2-Clause 提供。详见 [`LICENSE`](LICENSE)、[`TRADEMARKS.md`](TRADEMARKS.md)、[`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md) 与 [`licenses/`](licenses/)。

---

- [English README](README.md)

# F18droid

F18droid 是基于开源 [iDroid](https://github.com/tiann/iDroid) 项目的 **Android 宿主环境实验性适配项目**，目标是在 Android 设备上运行 iOS Guest 环境。项目基于上游 `tiann/iDroid`（GPL-3.0-or-later）继续开发，面向 ARM64 Android 设备，当前固定 Guest 目标为 **iPhone14,7 / iOS 18.6.2 (22G100) / Darwin 24.6.0**。

F18droid 与 Apple、Google、OPPO、MediaTek 及上游 iDroid 作者均无关联，未获得其认可或赞助。仓库提供源码、构建脚本、文档与 Preview 构建发布信息；**不包含 Apple 专有固件、IPSW 或系统镜像**。固件准备由用户按适用法律与 Apple 条款自行完成；项目不提供固件、系统镜像或绕过授权、签名、认证的方法。

## 当前版本

- **版本：** F18droid **0.3.0 Preview**
- **Build：** **1239**（Recovery Build，基于 R117.8 已验证功能基线）
- **功能基线：** **R117.8**，提交 `977b54969a42580ed7a2b21c7ce728e37efac8fa`
- **恢复构建提交：** `103b7b6fd1366b160781b501182e16637ac0b99d`（仅调整版本元数据）
- **versionName：** `0.3.0-preview`
- **versionCode：** `1239`
- **Package ID：** `org.f18droid.panel.preview`
- **应用显示：** F18droid 0.3.0 Preview
- **Guest 目标：** `iPhone14,7`，iOS 18.6.2（22G100）
- **发布 Tag：** `v0.3.0-preview-build1239`
- **签名：** 沿用项目原 Preview 内部测试证书（SHA-256 `f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f`，证书 DN 含 `NOT FOR RELEASE`）

> 这是实验性 Preview 构建，**不是正式 Stable 版本**。1239 基于 R117.8 已验证功能源码，仅调整版本元数据以便原位升级并保留原有 Preview 签名身份；R117.9 实验功能不纳入当前版本。

## 主要功能（0.3.0 功能基线）

- iOS Guest 启动与运行。
- 相机拍照与视频录制。
- 麦克风音频支持。
- Wi-Fi 适配。
- 存储管理。
- 日志管理与安全清理。
- Guest 运行状态管理。
- FPS 浮窗。
- F18 设置。

以下模块**尚未完成适配，不属于稳定支持范围**：

- **GPU：** 多平台兼容仍在研究，不同设备的渲染兼容性存在差异，不作为稳定支持宣传。
- **蓝牙：** 尚未完成全面适配。
- **蜂窝网络：** 适配尚未完成。
- 不同 Android SoC 之间可能存在兼容差异；实际支持范围以 [KNOWN-ISSUES.md](KNOWN-ISSUES.md) 为准。

## 下载

公开下载入口（GitHub Releases）：

**https://github.com/FollowVocal/F18droid/releases**

当前 0.3.0 Preview Recovery Build 1239：

- Release 页面：https://github.com/FollowVocal/F18droid/releases/tag/v0.3.0-preview-build1239
- APK：`F18droid-0.3.0-preview-recovery-1239.apk`
- 文件大小：`25,573,452` B
- SHA-256：`fe1c8f9c0884dc58f39fd9541b897742d6245fec17eaed248b39c404a6c578a8`
- 校验文件：`SHA256SUMS.txt`（随 Release 一同提供）

历史版本 `v0.3.0-preview`（1237，原始 R117.8 基线构建）继续保留在：

- https://github.com/FollowVocal/F18droid/releases/tag/v0.3.0-preview

### 安装与升级

1. 从上述 Release 下载 APK 与 `SHA256SUMS.txt`，核对 SHA-256 与文件大小。
2. 本构建使用项目既有 Preview 内部测试证书，**不是正式 Stable 签名**；请仅从本仓库 Releases 获取安装包。
3. 已安装 1237 或旧版 Preview 的设备，在包名 `org.f18droid.panel.preview` 与签名一致且 `versionCode` 递增的前提下，可原位覆盖安装（`adb install -r <apk>` 或系统安装器），保留现有应用数据与 Guest 数据。
4. 升级前建议记录当前版本并做好备份；**不要卸载旧版、清除应用数据或清除 Guest 数据**。如出现签名冲突或安装失败，请停止操作并保留现场反馈，不要以清数据作为修复手段。
5. 首次使用仍需按项目要求准备 Guest 环境；固件与 Apple 系统镜像不在仓库中提供。

## DEV-B 恢复验证范围

以下为 0.3.0 Preview Build 1239 在 DEV-B（OPPO PLJ110 / Android 17）上的实际最小验证结果，不代表全量回归：

- 完成 1238 → 1239 原位升级；Package ID、Preview 证书、dataDir 与 `firstInstallTime` 保持连续。
- Guest 正常启动并进入 Home Screen；激活状态为 `Activated`。
- `TCC.db`、`persona.cache`、`Photos.sqlite` 哈希保留；原用户媒体保留。
- 原有壁纸在锁屏与 Home Screen 正常显示；Wi-Fi 在状态栏与 Guest `wifid` 日志中快速观察正常。
- R117.9 新增的四条 Wallpaper cache 补丁已恢复为原始指令（4/4 ORIGINAL）；CoreBrightness Registry 恢复为基线版本 `9`；launchd 恢复为基线裁剪版本 `p1-2-v17`。
- 相机 UI 可以正常启动；恢复版未重新执行完整拍照与录像专项验证，不将未验证等同于失败。
- R117.9 的 Files Document Tracking 新增代码已从恢复版移除；本轮未重新执行完整 Files 功能回归验收。

## 已知问题

完整列表见 [KNOWN-ISSUES.md](KNOWN-ISSUES.md)。当前包括：

- GPU 多平台兼容仍在研究。
- 蓝牙尚未完成全面适配。
- 蜂窝网络适配尚未完成。
- 不同 Android SoC 可能存在兼容差异。
- Preview 不代表正式 Stable。

## 日志导出与问题反馈

1. 复现问题后、**再次启动 F18droid 之前**导出日志（每次 Guest 启动会覆盖部分日志）。
2. 打开 F18droid → **Settings → Input & Logs → Export input-related logs**，或 **Settings → Advanced → Share logs**；选择系统分享目标保存 ZIP。
3. 当前归档为 `F18droid-logs-YYYYMMDD-HHMMSS.zip`，内部目录为 `F18droid-logs/`；旧版 `idroid-logs-*.zip` 仍可由仓库脚本读取。
4. 通过 [Bug report 模板](.github/ISSUE_TEMPLATE/bug.yml) 提交到 https://github.com/FollowVocal/F18droid/issues 。请附上日志 ZIP，并说明设备型号、Android 版本、F18droid 版本/versionCode、是否覆盖安装、复现步骤与预期结果。
5. 提交前请检查并移除个人敏感信息；**不要**在 Issue 或日志中上传 APK、Apple 固件/系统镜像、keystore、密码、令牌、设备序列号或含敏感信息的原始日志。

## 构建、文档与许可

- 构建说明：[BUILDING.md](BUILDING.md)、[BUILD.md](BUILD.md)
- 变更记录：[CHANGELOG.md](CHANGELOG.md)
- 已知问题：[KNOWN-ISSUES.md](KNOWN-ISSUES.md)
- 支持范围：[SUPPORT.md](SUPPORT.md)
- 贡献指南：[CONTRIBUTING.md](CONTRIBUTING.md)
- 许可证：GPL-3.0-or-later，见 [LICENSE](LICENSE)
- 上游署名与第三方组件：[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)、[MODIFICATIONS.md](MODIFICATIONS.md)
- 上游源码：https://github.com/tiann/iDroid

本项目保留上游版权声明、许可证与 Fork 关联；F18droid 名称、图标与启动图仅为项目标识，不主张上游 iDroid 的名称、标志或图片权利。
<div align="center">
  <img src="assets/f18droid-installer-logo.svg" width="96" alt="F18droid 标志">
  <h1>F18droid</h1>
  <p><strong>在 Android 上运行 iOS，基于 iDroid。</strong></p>
  <p>
    <a href="https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0"><img src="https://img.shields.io/badge/release-v0.4.0-blue" alt="版本 v0.4.0"></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-blue" alt="许可证 GPL-3.0"></a>
  </p>
  <p><a href="README.md">English</a> | <a href="README.zh-CN.md">简体中文</a></p>
</div>

## 项目简介

F18droid 是一个基于开源项目 [tiann/iDroid](https://github.com/tiann/iDroid) 的实验性项目，目标是在 ARM64 Android 设备上运行 iOS Guest 环境。项目仍在持续开发，目前并非所有设备和功能都已兼容。

当前 Guest 目标为 **iPhone 14（`iPhone14,7` / D27，默认）** 与 **iPhone 16 Pro（`iPhone17,1` / D93）**，固定使用 iOS 18.6.2（22G100）/ Darwin 24.6.0。F18droid 不包含 Apple 固件、IPSW 或系统镜像；固件由用户依据适用法律与 Apple 条款自行准备。

<p align="center">
  <img src="assets/screenshots/d93-home-0.4.0.png" width="290" alt="F18droid 0.4.0 在 D93 配置下的主屏幕与灵动岛">
  <br>
  <sub>F18droid 0.4.0 在 D93（iPhone 16 Pro）配置下的真实设备截图（已缩放）。</sub>
</p>

## 当前版本

**F18droid 0.4.0** 是当前正式公开版本，基于已审核的 R118.6 显示系统基线构建，继续沿用既有 Preview 签名身份，已有 Preview 版本可以原位升级。

| 项目 | 内容 |
| --- | --- |
| 版本 / versionCode | `0.4.0` / `1522` |
| Git Tag | [`v0.4.0`](https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0) |
| 发布提交 | `93ada4eb5a576da8913e787548cd2598c87be790` |
| APK | `F18droid-0.4.0.apk`（29,207,244 字节） |
| APK SHA-256 | `191cef45a8ba6281123a3bd5497cf54329f0e77d04d7cbb9df1453b3f8a17c18` |

- [下载 APK](https://github.com/FollowVocal/F18droid/releases/download/v0.4.0/F18droid-0.4.0.apk)
- [SHA256SUMS](https://github.com/FollowVocal/F18droid/releases/download/v0.4.0/SHA256SUMS)
- [发布说明](https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0)
- [安装指南](docs/INSTALL.md)
- [完整更新日志](CHANGELOG.md)

历史 Release 与 Tag 保留在 [GitHub Releases](https://github.com/FollowVocal/F18droid/releases)。归档的 1506、1507、1521 资产另行保留，不会因 0.4.0 发布而删除或覆盖。

## 主要功能

### 显示

- 在 Android 上显示 iOS Guest，包括 D93（iPhone 16 Pro）显示配置。
- 识别真实 Android `DisplayCutout` Region，对相机开孔进行分类，并在开孔数据非法时回退原厂几何。
- 优化灵动岛几何、状态栏避让，并在显示模式切换时刷新运行期开孔信息。
- 兼容原生 SystemAperture 的待机与紧凑态（不宣称完整 Live Activities 生命周期）。
- 更新 SpringBoard 锁屏偏好时保护原有配置。

### 相机与影像

- 相机拍照与视频录制链路，以及相机启用/禁用控制。
- D93 相机界面提供 0.5× 超广角、1×/2× 与 5× 长焦兼容入口。
- Live Photo 拍摄与测光链路集成。
- HEIF/HEIC 桥接、EXIF 注入，以及与 Android 媒体库的照片元数据同步。

> 验证范围：上述相机与影像能力在 0.3.0 至 0.4.0 之间完成开发，并在 D93 上做过部分验证。0.4.0 实机冒烟只验证了相机启动与顶部闪光灯控件，并不代表拍照、Live Photo、HEIF/HEIC 或视频已全部回归通过。详见 [docs/CAMERA.md](docs/CAMERA.md)。

### 图形

- GPU Host 链路采用 Reims VGPU 与 Metal2Vulkan。
- GPU Host 链路包含 GLES2/GLES3 兼容性适配。
- 默认 GPU 构建集成 Mesa Turnip/Freedreno 驱动，同时保留 Android 系统 Vulkan 驱动路径。

> Turnip 已打包，但 **Adreno 840 上的完整硬件兼容性尚未验证（NOT VERIFIED）**。GPU 兼容性仍取决于设备和驱动，不提供广泛兼容承诺。详见 [docs/GPU.md](docs/GPU.md)。

### 系统

- Wi-Fi 链路、SSID 与 IPv4 信息同 Android 宿主同步。
- 存储空间分析、清理预览、sparse 文件与重复文件检测，以及历史日志管理。
- SpringBoard 配置保护与 Preview 原位升级连续性。

> 蜂窝网络与蓝牙适配尚未完成，不作为已支持功能宣传。

## 设备兼容性

| 目标 | 状态 | 说明 |
| --- | --- | --- |
| D93 / iPhone 16 Pro（`iPhone17,1`） | **已验证 — 仅基础显示** | D93 竖屏显示、灵动岛、状态栏避让及 1521 → 1522 原位升级已实机验证；整体功能覆盖为**部分验证**。 |
| D27 / iPhone 14（`iPhone14,7`，默认） | **未验证** | 0.4.0 未完成 D27 独立实机验收，不能由 D93 结果推断 D27 通过。 |
| 其他 Android 设备与 GPU | **未验证** | 0.4.0 冒烟测试使用一台 OPPO PLJ110 / Android 17 设备，不代表其他设备兼容。 |

状态口径：**已验证（Verified）**、**部分验证（Partially verified）**、**实验性（Experimental）**、**未验证（Not verified）**。尚未验证的方向和功能列在 [docs/DEVICE-COMPATIBILITY.md](docs/DEVICE-COMPATIBILITY.md)，不与已确认故障混为一谈。

## 安装说明

1. 从 [v0.4.0 Release](https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0) 下载 `F18droid-0.4.0.apk` 与 `SHA256SUMS`，并校验 APK 的 SHA-256。
2. 在包名（`org.f18droid.panel.preview`）和签名一致的已有 Preview 版本上原位升级。**不要卸载旧版、清除应用数据或重建 Guest root。**
3. 首次启动可能需要数十秒完成 Guest 启动；出现锁屏后从屏幕底部上滑解锁。
4. 若遇到签名不一致或启动失败，请停止操作并反馈，不要通过清除数据绕过。

**签名说明：** 0.4.0 沿用既有 Preview 内部测试证书（`preview-test.jks`，SHA-256 `f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f`，证书 DN 含 `NOT FOR RELEASE`），**不是 Google Play 正式发行签名**。请仅从本仓库 Releases 获取 APK。

升级、回退与排障说明见 [docs/INSTALL.md](docs/INSTALL.md)。

## 已知问题

以下仅列出已确认的实际故障；未验证项单独归入 Verification Coverage。

- **开启 Persistent Navigation Bar 后没有实际显示。** 设置项能够持久化，但 D93 测试环境中导航栏未实际显示。
- **B 站官方 IJK 播放器详情页黑屏。** 0.4.0 中该问题仍未解决。

详细说明及验证覆盖范围见 [docs/KNOWN-ISSUES.md](docs/KNOWN-ISSUES.md)。

## 文档导航

| 文档 | 用途 |
| --- | --- |
| [安装指南](docs/INSTALL.md) | 安装、校验、升级与回退 |
| [架构说明](docs/ARCHITECTURE.md) | 宿主、Guest、内核、GPU 与固件边界 |
| [构建指南](docs/BUILD.md) | 本地构建依赖与命令 |
| [设备兼容性](docs/DEVICE-COMPATIBILITY.md) | 已验证、部分验证、实验性与未验证目标 |
| [GPU](docs/GPU.md) | 图形栈、驱动与证据边界 |
| [相机](docs/CAMERA.md) | 影像能力与验证边界 |
| [开发说明](docs/DEVELOPMENT.md) | 分支、测试与验证规范 |
| [贡献指南](CONTRIBUTING.md) | 贡献流程与审查要求 |
| [更新日志](CHANGELOG.md) | 按版本记录的历史变更 |
| [已知问题](docs/KNOWN-ISSUES.md) | 已确认问题与验证覆盖范围 |
| [许可证](LICENSE) | 项目许可证与第三方声明 |
| [安全策略](SECURITY.md) | 漏洞反馈与敏感信息处理 |
| [行为准则](CODE_OF_CONDUCT.md) | 协作规范 |

项目历史与基线登记仍可查阅 [VERSION-BASELINE.md](VERSION-BASELINE.md)、[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) 与 [docs/README.md](docs/README.md)。

## 免责声明

F18droid 是独立、非官方的实验性项目，**与 Apple、Google、OPPO、MediaTek 及上游 tiann/iDroid 作者无隶属、认可、赞助或背书关系**，也未获得 Apple 官方授权。

F18droid 基于开源项目 [tiann/iDroid](https://github.com/tiann/iDroid) 开发，并保留上游版权、许可证与署名声明。F18droid 不包含 Apple 专有固件、IPSW 或系统镜像，也不提供绕过授权、签名或认证的方法。项目与第三方许可条款见 [LICENSE](LICENSE)、[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)、[TRADEMARKS.md](TRADEMARKS.md) 与 [licenses/](licenses/)。

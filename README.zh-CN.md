<div align="center">
  <img src="assets/f18droid-installer-logo.svg" width="96" alt="F18droid 标志">
  <h1>F18droid</h1>
  <p><strong>在 Android 上运行 iOS，基于 iDroid。</strong></p>
  <p>
    <a href="https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0"><img src="https://img.shields.io/badge/release-v0.4.0-blue" alt="Release v0.4.0"></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-blue" alt="License GPL-3.0"></a>
    · <a href="README.md">English</a> | <a href="README.zh-CN.md">简体中文</a>
  </p>
</div>

## 项目简介

F18droid 是一个基于 [tiann/iDroid](https://github.com/tiann/iDroid) 的实验性项目，目标是在 ARM64 Android 设备上运行 iOS Guest 环境。项目仍在持续开发中，并非所有设备和功能都已兼容。

当前 Guest 目标为 **iPhone 14（`iPhone14,7` / D27，默认）** 与 **iPhone 16 Pro（`iPhone17,1` / D93）**，对应系统版本为 iOS 18.6.2 (22G100) / Darwin 24.6.0。仓库不包含 Apple 固件、IPSW 或系统镜像；固件需由用户依据自身适用的法律与 Apple 条款另行准备。

<p align="center">
  <img src="assets/screenshots/d93-home-0.4.0.png" width="250" alt="F18droid 0.4.0 D93 主屏幕与灵动岛">
  <br><sub>F18droid 0.4.0 运行在 D93（iPhone 16 Pro）配置上 —— 真实设备截图，已缩放。</sub>
</p>

## 当前版本

**F18droid 0.4.0** 是当前正式公开版本，基于通过审计的 R118.6 显示基线构建，沿用既有 Preview 签名身份，支持原位升级。

| 版本 / versionCode | Git Tag | 发布提交 | APK | APK SHA-256 |
| --- | --- | --- | --- | --- |
| `0.4.0` / `1522` | [`v0.4.0`](https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0) | `93ada4eb5a576da8913e787548cd2598c87be790` | `F18droid-0.4.0.apk`（29,207,244 字节） | `191cef45a8ba6281123a3bd5497cf54329f0e77d04d7cbb9df1453b3f8a17c18` |

[下载 APK](https://github.com/FollowVocal/F18droid/releases/download/v0.4.0/F18droid-0.4.0.apk) · [SHA256SUMS](https://github.com/FollowVocal/F18droid/releases/download/v0.4.0/SHA256SUMS) · [发布说明](https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0) · [安装指南](docs/INSTALL.md) · [更新日志](CHANGELOG.md)

历史 Release 与 Tag 继续保留在 [GitHub Releases](https://github.com/FollowVocal/F18droid/releases)。归档的 1506、1507、1521 资产另行保留，不因 0.4.0 发布而删除或覆盖。

## 核心功能

- **显示（Display）：** iOS Guest 显示与 D93（iPhone 16 Pro）显示配置；真实 Android `DisplayCutout` 识别、相机开孔分类与非法数据回退；灵动岛几何优化、状态栏避让与运行期开孔刷新；原生 SystemAperture 待机/紧凑态（不宣称完整 Live Activities 生命周期）；SpringBoard 锁屏配置保护。
- **相机与影像（Camera and Imaging）：** 拍照与录像、相机启用/禁用控制；D93 的 0.5× 超广角、1×/2× 与 5× 长焦兼容入口；Live Photo 拍摄与测光集成；HEIF/HEIC 桥接、EXIF 注入及与 Android 媒体库的元数据同步。*这些能力已在 D93 上部分验证；0.4.0 实机冒烟仅覆盖相机启动与顶部闪光灯控制，详见 [docs/CAMERA.md](docs/CAMERA.md)。*
- **图形（Graphics）：** Reims VGPU 与 Metal2Vulkan；GLES2/GLES3 兼容；默认 GPU 构建集成 Mesa Turnip/Freedreno 驱动，同时保留 Android 系统 Vulkan 驱动。**Turnip 已打包，但 Adreno 840 完整硬件兼容性尚未验证（NOT VERIFIED）**，详见 [docs/GPU.md](docs/GPU.md)。
- **系统（System）：** 与 Android 宿主同步 Wi-Fi 链路/SSID/IPv4；存储分析、清理预览、稀疏文件/重复文件检测及历史日志管理；SpringBoard 配置保护与 Preview 原位升级连续性。蜂窝网络与蓝牙适配尚未完成，不作为已支持功能宣传。

## 设备兼容性

| 目标 | 状态 | 说明 |
| --- | --- | --- |
| D93 / iPhone 16 Pro（`iPhone17,1`） | **已验证（Verified）— 仅基础显示**；整体为**部分验证（Partially verified）** | D93 实机竖屏显示、灵动岛、状态栏避让及 1521 → 1522 原位升级已验证。 |
| D27 / iPhone 14（`iPhone14,7`，默认） | **未验证（Not verified）** | 0.4.0 尚未完成 D27 独立实机验收；不将 D93 结果推断到 D27。 |
| 其他 Android 设备与 GPU | **未验证（Not verified）** | 0.4.0 实机冒烟仅使用一台 OPPO PLJ110 / Android 17，不构成兼容列表。 |

未验证的功能与屏幕方向统一记录在 [docs/DEVICE-COMPATIBILITY.md](docs/DEVICE-COMPATIBILITY.md)，不当作已确认故障。

## 安装

1. 从 [v0.4.0 Release](https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0) 下载 `F18droid-0.4.0.apk` 与 `SHA256SUMS`，校验 APK 的 SHA-256。
2. 在已有 Preview 版本上原位升级（`org.f18droid.panel.preview`，签名一致）。**不要卸载旧版本、不要清除应用数据、不要重建 Guest root。**
3. 首次启动可能需要等待数十秒；在锁屏界面从底部上滑解锁。若遇到签名不匹配或启动失败，请停止操作并反馈，不要清除数据。

**签名说明：** 0.4.0 沿用既有 Preview 内部测试证书（`preview-test.jks`；证书 SHA-256 `f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f`；DN 含 `NOT FOR RELEASE`），**不是 Google Play 正式发行签名**。升级、回退与故障排查见 [docs/INSTALL.md](docs/INSTALL.md)。

## 已知问题

此处仅列已确认故障；未验证项目另见 [docs/KNOWN-ISSUES.md](docs/KNOWN-ISSUES.md) 的 Verification Coverage。

- **Persistent Navigation Bar** 开启后没有实际可见效果（设置会被保存，但导航栏未显示；D93 判定 FAIL）。
- **B 站官方 IJK 播放器**详情页黑屏，0.4.0 尚未解决。

## 文档

[安装指南](docs/INSTALL.md) · [架构](docs/ARCHITECTURE.md) · [构建](docs/BUILD.md) · [设备兼容性](docs/DEVICE-COMPATIBILITY.md) · [GPU](docs/GPU.md) · [相机](docs/CAMERA.md) · [开发](docs/DEVELOPMENT.md) · [贡献指南](CONTRIBUTING.md) · [更新日志](CHANGELOG.md) · [已知问题](docs/KNOWN-ISSUES.md) · [许可证](LICENSE) · [安全](SECURITY.md) · [行为准则](CODE_OF_CONDUCT.md) · [文档索引](docs/README.md) · [版本基线](VERSION-BASELINE.md) · [第三方声明](THIRD-PARTY-NOTICES.md) · [商标说明](TRADEMARKS.md)

## 免责声明

F18droid 是独立、非官方的实验性项目，**与 Apple、Google、OPPO、MediaTek 及上游 tiann/iDroid 作者均无关联、认可或赞助关系**，也不声称获得 Apple 任何授权。项目基于开源 [tiann/iDroid](https://github.com/tiann/iDroid)，保留上游版权、许可证与归属声明。仓库不包含 Apple 专有固件、IPSW 或系统镜像，不得用于绕过授权、签名或认证。许可证与第三方条款见 [LICENSE](LICENSE)、[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)、[TRADEMARKS.md](TRADEMARKS.md) 与 [licenses/](licenses/)。

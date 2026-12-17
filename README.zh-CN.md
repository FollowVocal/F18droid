# F18droid

**面向 ARM64 Android 设备运行 iOS 环境的实验性兼容层。**

F18droid 是基于开源项目 [tiann/iDroid](https://github.com/tiann/iDroid)（GPL-3.0-or-later）的非官方早期 Alpha 研究分支，与 Apple、Google 或上游 iDroid 作者没有隶属、赞助或背书关系。

本仓库是 `v0.1.0-alpha.1` 源码候选的公开**源码**仓库，对应所有者验收通过的 **R114 / 378** 稳定基线。本仓库仅公开源码，**不提供公开 APK 下载**，不包含 APK 产物。

## 当前状态

- **阶段：** 早期封闭 Alpha / 源码预览，存在不稳定、兼容性不完整和后续变更。
- **固定基线：** R114 / 378（F18droid v0.1.0 Alpha 1 源码候选），包含主应用、内核、GPU 补丁及 GPU 第三方源码快照。
- **已验证范围：** 在一台所有者测试设备（OPPO PMX110，Android 17）上，R114/378 在启用 GPU 渲染路径时可进入 iOS 主屏幕、设置和 Safari 起始页；所有者已确认核心渲染表现正常并接受 R114 作为稳定基线。
- **尚未完整验证：** 全新安装、干净设备冷启动耗时、其他 Android 版本 / GPU 型号、广泛应用兼容性尚未完整验收；请勿将未列出的设备或功能视为已支持。
- **不含 Apple 专有固件：** 本仓库不包含 Apple 专有固件、IPSW、系统镜像或 Apple 二进制；任何运行时下载均受 Apple 自身条款约束。
- **源码准备一致性验证（R115.1）：** 已从公开仓库全新克隆静态验证 `scripts/gpu-sources.sh reims-vgpu metal2vulkan` 可复现 R114 GPU 源码快照（含 reims-vgpu 精确补丁子集与诊断差异、metal2vulkan 固定 `Cargo.lock`）；本轮未验证完整干净环境 APK 构建或逐位可复现构建。

## 仓库内容

| 路径 | 内容 |
| --- | --- |
| `app/` | Android 应用（Java/JNI、资源、Manifest、F18droid 身份配置） |
| `kernel/` | `ikernel` 用户态 Darwin 兼容内核 |
| `tools/fwprep/` | Go 固件准备与面板工具 |
| `gpu/` | GPU Host、`gpu/patches/` 补丁系列、bundle 支持与 GPU 文档 |
| `guest/` | Guest 侧组件（音频、相机、DNS、安装器、剪贴板） |
| `third_party/metal2vulkan/` | R114 metal2vulkan 源码快照（`9eefd45`，含 lockfile） |
| `third_party/reims-vgpu/` | R114 reims-vgpu 源码快照（`abc5591f` + 已应用 F18droid 补丁系列） |
| `scripts/` | 构建、测试、部署和开发脚本 |
| `licenses/` | GPL/LGPL 全文、第三方声明、Rust/Go 许可清单与商标声明 |
| `docs/` | 架构、构建、源码映射、第三方权利及上游参考文档 |
| `site/` | 为署名保留的上游 iDroid 网站源码；本仓库**不自动部署** |

实际 GPU 修改同时以两种形式保留：`third_party/` 下已应用修改的源码快照，以及 `gpu/patches/metal2vulkan/`（48 个补丁）与 `gpu/patches/reims-vgpu/`（预处理步骤与编号补丁；R114 实际应用子集见 `SOURCE-MAPPING.md`）的补丁系列；默认 R114 源码准备配置见 `gpu/r114-series.conf`。精确提交和补丁对应关系见 [`SOURCE-MAPPING.md`](SOURCE-MAPPING.md)。

## 构建与开发

- 构建说明：[`BUILDING.md`](BUILDING.md)
- 架构说明：[`docs/F18DROID-ARCHITECTURE.md`](docs/F18DROID-ARCHITECTURE.md)
- 源码/提交映射：[`SOURCE-MAPPING.md`](SOURCE-MAPPING.md)
- 相对 R114 基线的公开修改：[`MODIFICATIONS.md`](MODIFICATIONS.md)
- 已知问题与验证限制：[`KNOWN-ISSUES.md`](KNOWN-ISSUES.md)
- 第三方权利与许可：[`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md)、[`docs/THIRD-PARTY-RIGHTS.md`](docs/THIRD-PARTY-RIGHTS.md)、[`licenses/`](licenses/)
- 贡献与分支约定：[`CONTRIBUTING.md`](CONTRIBUTING.md)
- Bug 反馈：[`.github/ISSUE_TEMPLATE/bug_report.yml`](.github/ISSUE_TEMPLATE/bug_report.yml)

后续开发使用 `dev` 或独立功能分支；实验补丁使用 `experiment/*` 分支；`main` 保持与已验收基线对应。禁止提交签名密钥、keystore、本地路径、设备标识和个人日志。

## 许可证与商标

F18droid 是自由软件，采用 **GNU GPL v3.0 或更高版本**（`GPL-3.0-or-later`），保留上游版权声明和许可证全文。`metal2vulkan` 与 `reims-vgpu` 按 **GPL-2.0-or-later OR LGPL-3.0-or-later**（接收方可二选一）提供。详见 [`LICENSE`](LICENSE)、[`TRADEMARKS.md`](TRADEMARKS.md)、[`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md) 与 [`licenses/`](licenses/)。本仓库不对 GPL/LGPL 接收者依法享有的权利施加额外限制。

F18droid 使用独立名称及 AI 生成的动漫风格应用图标与启动图。上游 iDroid 名称、Logo 与保留图形仍属上游项目标记，详见 [`TRADEMARKS.md`](TRADEMARKS.md) 与 [`docs/THIRD-PARTY-RIGHTS.md`](docs/THIRD-PARTY-RIGHTS.md)。

## 不公开 APK

本仓库不提供 APK 下载，也不创建包含 APK 的 Release。封闭 Alpha 测试包仅在所有者明确授权下另行分发；如未来分发 APK，仍须遵守 GPL/LGPL 对应源码与许可义务。

---

- [English README](README.md)
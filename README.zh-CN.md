# F18droid

**面向 ARM64 Android 设备运行 iOS 环境的实验性兼容层。**

F18droid 是基于开源项目 [tiann/iDroid](https://github.com/tiann/iDroid)（GPL-3.0-or-later）的非官方早期 Alpha 研究分支，与 Apple、Google 或上游 iDroid 作者没有隶属、赞助或背书关系。

本仓库是 `v0.1.0-alpha.1` 源码候选的公开**源码**仓库；`main` 已同步至冻结的 **R116.5 / build 1171** 源码基线（公开源码标签 `r116.5`）。本仓库仅公开源码，**不提供公开 APK 下载**，不包含 APK 产物，也不创建 GitHub Release。

## 当前状态

- **阶段：** 早期封闭 Alpha / 源码预览，存在不稳定、兼容性不完整和后续变更。
- **固定基线：** R116.5 / build 1171（冻结源码基线，公开源码标签 `r116.5`），包含主应用、内核、GPU Host、GPU 补丁系列及 GPU 第三方源码快照。
- **相对 R114 / 378 公开源码的新增内容：** R116.2 的 FPS 浮窗与设置入口修复；GPU Host Surface Block 释放重试（#1989）；metal2vulkan Threadgroup Pointer PHI 处理（#2413）与 Command Waiter 里程碑（#2495）；reims-vgpu 缺少 `MDSZ` 时的 Metallib Wrapper 处理（#2768）与 Viewport Transform Selector 支持（#2840）；Shader Cache 语义版本 **2470**。
- **已验证范围：** 在一台所有者测试设备（OPPO PMX110，Android 17）上存在 F18droid 实测证据；R114 / 378 已被所有者接受为核心渲染基线。R116.5 / 1171 在从 R116.2-B / 386 覆盖升级后保留了原有 Guest 数据、加载了更新后的 GPU Bundle、写入 Shader Cache 版本 2470 并进入主屏幕；所有者手动确认了主屏幕、此前闪屏观察、FPS 浮窗、桌面设置入口和基础交互。
- **尚未完整验证：** 全新安装、干净设备冷启动耗时、其他 Android 版本 / GPU 型号、多个 GPU 修复的专用运行路径、广泛应用兼容性尚未完整验收；请勿将未列出的设备或功能视为已支持。详见 [`KNOWN-ISSUES.md`](KNOWN-ISSUES.md) 与 [`docs/GPU-SUPPORT-MATRIX.md`](docs/GPU-SUPPORT-MATRIX.md)。
- **不含 Apple 专有固件：** 本仓库不包含 Apple 专有固件、IPSW、系统镜像或 Apple 二进制；任何运行时下载均受 Apple 自身条款约束。
- **源码准备一致性验证：** `scripts/gpu-sources.sh reims-vgpu metal2vulkan` 可从固定上游提交与公开补丁系列逐文件复现 R116.5 GPU 源码快照；R116.5-F 同时记录了从公开源码树执行干净构建的一致性验证，但不等同于跨工具链逐位可复现构建。

## 仓库内容

| 路径 | 内容 |
| --- | --- |
| `app/` | Android 应用（Java/JNI、资源、Manifest、F18droid 身份配置） |
| `kernel/` | `ikernel` 用户态 Darwin 兼容内核 |
| `tools/fwprep/` | Go 固件准备与面板工具 |
| `gpu/` | GPU Host、`gpu/patches/` 补丁系列、bundle 支持与 GPU 文档 |
| `guest/` | Guest 侧组件（音频、相机、DNS、安装器、剪贴板） |
| `third_party/metal2vulkan/` | R116.5 metal2vulkan 源码快照（`a1ab39e5d`，含固定 lockfile） |
| `third_party/reims-vgpu/` | R116.5 reims-vgpu 源码快照（`f009ca7`；上游 `abc5591f` + 预处理 + 补丁 `0001`–`0030`；`vendor/qemu` 内容固定在子模块提交 `cb715e98`） |
| `scripts/` | 构建、测试、部署和开发脚本 |
| `licenses/` | GPL/LGPL 全文、第三方声明、Rust/Go 许可清单与商标声明 |
| `docs/` | 架构、构建、源码映射、GPU 支持矩阵、第三方权利及上游参考文档 |
| `site/` | 为署名保留的上游 iDroid 网站源码；本仓库**不自动部署** |

实际 GPU 修改同时以两种形式保留：`third_party/` 下已应用修改的源码快照，以及 `gpu/patches/metal2vulkan/`（52 个补丁）与 `gpu/patches/reims-vgpu/`（预处理步骤与 30 个编号补丁）的补丁系列；默认 R116.5 源码准备配置见 `gpu/r116.5-series.conf`。精确提交和补丁对应关系见 [`SOURCE-MAPPING.md`](SOURCE-MAPPING.md)。

## 构建与开发

- 构建说明：[`BUILDING.md`](BUILDING.md)
- 架构说明：[`docs/F18DROID-ARCHITECTURE.md`](docs/F18DROID-ARCHITECTURE.md)
- 源码/提交映射：[`SOURCE-MAPPING.md`](SOURCE-MAPPING.md)
- 公开修改说明：[`MODIFICATIONS.md`](MODIFICATIONS.md)
- 更新日志：[`CHANGELOG.md`](CHANGELOG.md)
- GPU 支持矩阵：[`docs/GPU-SUPPORT-MATRIX.md`](docs/GPU-SUPPORT-MATRIX.md)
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
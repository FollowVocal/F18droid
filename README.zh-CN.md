# F18droid

**面向 ARM64 Android 设备运行 iOS 环境的实验性兼容层。**

F18droid 是基于开源项目 [tiann/iDroid](https://github.com/tiann/iDroid)（GPL-3.0-or-later）的非官方早期 Alpha 研究分支，与 Apple、Google 或上游 iDroid 作者没有隶属、赞助或背书关系。

本仓库是 `v0.1.0-alpha.1` 源码候选的公开**源码**仓库；`main` 已同步至冻结的 **R116.8 / build 1196** 源码基线（公开源码标签 `v0.1.0-alpha.1-r116.8`）。本仓库仅公开源码，**不提供公开 APK 下载**，不包含 APK 产物，也不创建 GitHub Release；已保留的 `r116.5` 与 `v0.1.0-alpha.1` 标签保持不变。

## 当前状态

- **阶段：** 早期封闭 Alpha / 源码预览，存在不稳定、兼容性不完整和后续变更。
- **固定基线：** R116.8 / build 1196（冻结源码基线，公开源码标签 `v0.1.0-alpha.1-r116.8`），包含主应用、内核、GPU Host、GPU 补丁系列、libadrenotools/linkernsbypass 以及 GPU 第三方源码快照。
- **R116.8 GPU 兼容性更新（相对 R116.5 / 1171）：** GPU 初始化状态机与失败自动回退；Vulkan Adapter（`libidroid_vulkan.so`、`--adapt`，既支持显式优先启用，也位于普通初始化失败后的回退路径中）；PeerWatcher 对 Guest 断连的即时检测与资源回收；Shader Translator `SEMANTICS_VERSION` **2473**；16 位存储能力兼容（#3061）；CommandBuffer 回调生命周期修复（#3445）；GPU PCI ID 适配（#3658）；Pipeline 永久失败缓存（#3663）；#2772 A+B 采样器与顶点步长兼容性；内核构建配置一致性验证（固定 `SWAP_PACE_EXPERIMENT=1`、`SWAP_DIAG_DETAIL=0`）；并完整保留 R116.5 的 GPU 修复（#1989、#2413、#2495、#2768、#2840、缓存语义 2470）、FPS 浮窗和桌面设置入口修复。
- **已验证范围：** 在一台所有者测试设备系列（OPPO PMX110，Android 17）上存在 F18droid 实测证据。R116.8 候选 1193、1194、1195 由所有者确认正常；1196 通过 1195 → 1196 保留数据的覆盖安装完成测试，所有者在普通重启后未再发现明显闪屏。此前 1196 曾出现偶发闪屏反馈，**根因尚未确定，不能视为已彻底解决**。**缺少 1171 → 1196 直接实机升级记录**，该路径目前只有静态兼容性检查结论。
- **尚未完整验证：** 全新安装、干净设备冷启动耗时、1171 → 1196 直接覆盖升级、其他 Android 版本 / GPU 型号、低版本 Vulkan 转换路径、PeerWatcher 部分真实设备专项、存在工具链差异或未解决失败的 Metal2Vulkan 主机测试，以及广泛应用兼容性尚未完整验收；PanVK 尚未正式集成；壁纸及 Extended Range 修复仍暂缓。请勿将未列出的设备或功能视为已支持。详见 [`KNOWN-ISSUES.md`](KNOWN-ISSUES.md) 与 [`docs/GPU-SUPPORT-MATRIX.md`](docs/GPU-SUPPORT-MATRIX.md)。
- **不含 Apple 专有固件：** 本仓库不包含 Apple 专有固件、IPSW、系统镜像或 Apple 二进制；任何运行时下载均受 Apple 自身条款约束。
- **源码准备一致性验证：** `scripts/gpu-sources.sh reims-vgpu metal2vulkan` 可从固定上游提交与公开补丁系列逐文件复现 R116.8 GPU 源码快照；`libadrenotools` 及其 `linkernsbypass` 子模块源码已完整放入 `third_party/libadrenotools/`。该检查不等同于跨工具链逐位可复现构建。

## 仓库内容

| 路径 | 内容 |
| --- | --- |
| `app/` | Android 应用（Java/JNI、资源、Manifest、F18droid 身份配置） |
| `kernel/` | `ikernel` 用户态 Darwin 兼容内核及固定的 Swap 构建配置 |
| `tools/fwprep/` | Go 固件准备与面板工具 |
| `gpu/` | GPU Host、`gpu/patches/` 补丁系列、Vulkan Adapter、PeerWatcher、bundle 支持与 GPU 文档 |
| `guest/` | Guest 侧组件（音频、相机、DNS、安装器、剪贴板） |
| `third_party/metal2vulkan/` | R116.8 metal2vulkan 源码快照（`853d7dab1`，含固定 lockfile） |
| `third_party/reims-vgpu/` | R116.8 reims-vgpu 源码快照（`06040cfa5`；上游 `abc5591f` + 预处理 + 补丁 `0001`–`0042`；`vendor/qemu` 固定在子模块提交 `cb715e98`） |
| `third_party/libadrenotools/` | libadrenotools 快照（`8fae8ce25`）及其 `linkernsbypass` 子模块源码（`aa3975893`）与许可证文本 |
| `scripts/` | 构建、测试、部署和开发脚本 |
| `licenses/` | GPL/LGPL/BSD 全文、第三方声明、Rust/Go 许可清单与商标声明 |
| `docs/` | 架构、构建、源码映射、GPU 支持矩阵、第三方权利及上游参考文档 |
| `site/` | 为署名保留的上游 iDroid 网站源码；本仓库**不自动部署** |

实际 GPU 修改同时以两种形式保留：`third_party/` 下已应用修改的源码快照，以及 `gpu/patches/metal2vulkan/`（58 个补丁）与 `gpu/patches/reims-vgpu/`（预处理步骤与 42 个编号补丁）的补丁系列；默认 R116.8 源码准备配置见 `gpu/r116.8-series.conf`。精确提交和补丁对应关系见 [`SOURCE-MAPPING.md`](SOURCE-MAPPING.md)。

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

F18droid 是自由软件，采用 **GNU GPL v3.0 或更高版本**（`GPL-3.0-or-later`），保留上游版权声明和许可证全文。`metal2vulkan` 与 `reims-vgpu` 按 **GPL-2.0-or-later OR LGPL-3.0-or-later**（接收方可二选一）提供；`libadrenotools` 与 `linkernsbypass` 按 **BSD-2-Clause** 提供。详见 [`LICENSE`](LICENSE)、[`TRADEMARKS.md`](TRADEMARKS.md)、[`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md) 与 [`licenses/`](licenses/)。本仓库不对 GPL/LGPL/BSD 接收者依法享有的权利施加额外限制。

F18droid 使用独立名称及 AI 生成的动漫风格应用图标与启动图。上游 iDroid 名称、Logo 与保留图形仍属上游项目标记，详见 [`TRADEMARKS.md`](TRADEMARKS.md) 与 [`docs/THIRD-PARTY-RIGHTS.md`](docs/THIRD-PARTY-RIGHTS.md)。

## 不公开 APK

本仓库不提供 APK 下载，也不创建包含 APK 的 Release。封闭 Alpha 测试包仅在所有者明确授权下另行分发；R116.8 / 1196 候选 APK 不会因本次源码同步而公开或上传。如未来分发 APK，仍须遵守 GPL/LGPL/BSD 对应源码与许可义务。

---

- [English README](README.md)

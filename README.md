# F18droid

F18droid 是基于开源项目 [tiann/iDroid](https://github.com/tiann/iDroid)（GPL-3.0-or-later）的**非官方、非商业性 Darwin 用户态兼容性研究分支**。项目面向 ARM64 Android 设备，当前固定研究目标为 **iPhone14,7 / iOS 18.6.2 (22G100) / Darwin 24.6.0**。

F18droid 与 Apple、Google、OPPO、MediaTek 及上游 iDroid 作者均无关联，未获得其认可或赞助。仓库只包含源码、构建脚本和文档，**不包含 Apple 专有固件、IPSW、系统镜像、APK 下载或 GitHub Release 二进制**。闭源群测 APK 仅由项目所有者按授权单独分发。

## 当前状态

- **阶段：** 早期闭门 Alpha / 兼容性研究；存在未解决缺陷与未验证组合，不能视为日常可用或广泛兼容。
- **固定源码基线：** `r116.10.6-development`，包含 R116.10.6 显示恢复默认、Persistent Navigation Bar insets 兼容候选与官方反馈入口提交；维护整理分支为 `r116.10.7-repository-maintenance`。
- **公开 `main` 状态：** 截至 R116.10.7 审计，`FollowVocal/F18droid` 的 `main` 仍停留在 R116.8 / build 1196 公开源码基线；本维护分支的同步 PR 尚待项目所有者审核和授权，**未推送 `main`、未创建公开 Release**。
- **最近实机证据：** DEV-A（OPPO PMX110，Android 17 / ColorOS，1272×2772）在 1207 实验 APK 上完成显示与输入核心回归；显示模式与 Spotlight/软键盘输入大部分通过，**Persistent Navigation Bar 仍异常**，完整稳定性与多指触摸未完成。详见 [KNOWN-ISSUES.md](KNOWN-ISSUES.md)。
- **版本策略：** 本轮不分配正式 versionCode、不更换 Preview 签名、不构建或覆盖历史 APK；`app/standalone.properties` 仍为内部研究编号，不代表正式发布版本。

## 已实现功能

### 显示

- 上游 `#1860` 物理比例高度算法与 `#1896` Pixel-perfect / 406 pt 宽度整合。
- **Auto / Fit / Fill / Native** 四种显示模式；Auto 为默认，Fill 等比例放大裁切、不拉伸画面，Native 为 1:1（过大时回落 Fit）。
- **Pixel-perfect** 独立开关：Guest 面板放得下时 1:1 居中，过大时按当前显示模式回落。
- 320 / 346 / 390 / 406 / 460 / 520 pt 宽度与 2× / 3× / AUTO 倍率；AUTO 保留省电模式自动倍率逻辑。
- **Restore Display Defaults / 恢复默认显示设置**：一次事务恢复 `display_mode=auto`、390 pt、`scale=auto`、`pixel-perfect=false`；不删除 Guest 数据，不清理 Shader Cache，不改导航栏、输入法、GPU 或壁纸偏好。界面大小与渲染质量在下次 Guest 启动时生效。
- Persistent Navigation Bar insets 解析、有效区域 `usablePanel()`、缓存过期回退与触摸坐标归一化候选修复（离线验证；真机复验待完成）。

### 输入、设置与日志

- F1/F2/F3 输入桥接修复：最终 UP/CANCEL 清理触摸 slot、生命周期边界取消活动触摸、触摸 slot 与连接代次同步。
- Settings 分类页、统一 Material 风格对话框；简体中文、繁体中文完整资源，日文已有资源保留（日文仍有既有缺项，不宣称全量翻译完成）。
- 官方反馈入口统一指向 [FollowVocal/F18droid Issues](https://github.com/FollowVocal/F18droid/issues)；关于页仍保留上游 [tiann/iDroid](https://github.com/tiann/iDroid) 源码链接与原作者署名。
- 日志归档统一为 `F18droid-logs-YYYYMMDD-HHMMSS.zip` / `F18droid-logs/`；`scripts/f18droid-logs.py` 兼容读取旧 `idroid-logs-*.zip`。

> “已实现”仅表示源码存在；主机测试通过不等于真机兼容。实机验证范围见 [KNOWN-ISSUES.md](KNOWN-ISSUES.md) 和 [CHANGELOG.md](CHANGELOG.md)。

## 已知问题

完整列表见 [KNOWN-ISSUES.md](KNOWN-ISSUES.md)。当前重点：

- Persistent Navigation Bar 在 OPPO PMX110 / Android 17 / ColorOS 上仍出现“inset 上报 56 但根布局与 `PanelView` 仍为完整 1272×2772”的异常，R116.10.6 候选修复待新 APK 真机复验。
- 显示恢复默认、导航栏修复和 R116.10.6 反馈入口只完成离线验证；R116.10.6 未构建新 APK。
- 双指/三指触摸、Pixel-perfect 406pt/2× 触摸映射、完整 10–15 分钟稳定性、GPU 逐格式 Feature 矩阵与广泛应用兼容性均未完成验证（NOT TESTED / PENDING）。
- GPU 低版本 Vulkan 转换路径、PeerWatcher 实机场景、Metal2Vulkan 全量运行及 PanVK 不在已验证范围；PanVK 未正式集成。
- 动态壁纸、锁屏自定义、Extended Range / AegirPoster 与 Photos 压缩链路存在未解决或未验证项，不得视为完成。
- 构建签名口令曾出现在历史提交中；当前树已移除，但公开推送前仍须由所有者轮换凭据并处理历史（见 `BUILD.md` 与维护报告）。

## 支持的平台范围

| 项目 | 范围 |
|---|---|
| Android | ARM64（`arm64-v8a`），minSdk 26，targetSdk 33；仅对 Android 17 / ColorOS 的 OPPO PMX110 有实机证据 |
| Guest profile | `iPhone14,7-ios18`，iOS 18.6.2 (22G100) / Darwin 24.6.0 |
| 不正式支持 | iPadOS 18、tvOS 18、iOS 27、其他 iPhone/iPad profile、非 ARM64 设备、未列出的 Android/GPU 厂商 |
| 验证边界 | 其他 Android 版本、GPU、色彩/显示管线、低版本 Vulkan 与长时间运行均未充分验证 |

## 安装说明

1. 仓库不提供公开 APK。仅安装项目所有者明确授权、与当前设备签名和包名匹配的闭门测试构建。
2. 升级时优先使用保留数据的覆盖安装：`adb install -r <apk>`；必须确认包名一致、签名证书一致且 `versionCode` 递增。若出现签名冲突，**停止并联系所有者，不要卸载旧版或清理 Guest 数据**，除非所有者明确指示。
3. 安装前记录版本、签名证书 SHA-256 与当前偏好；不要清理 Shader Cache、Guest 数据或系统配置作为“修复”手段。
4. 固件不在仓库中；任何固件准备均由用户按适用法律与 Apple 条款自行完成。项目不提供固件、系统镜像或绕过授权/签名/认证的方法。

## GPU Checker 说明

F18droid GPU Checker 是**独立诊断 APK**（包名 `org.f18droid.gpuchecker`，独立签名，不申请 Android 权限），不随 F18droid 应用分发，也不是 F18droid 的一个构建变体。

- 用途：在不依赖电脑/ADB/Root 的情况下检测 GPU 型号、Vulkan API/Driver、扩展与 `VK_KHR_maintenance8` 能力，输出 `F18droid-GPU-Report.txt` 并通过系统分享面板导出。
- 限制：报告只代表该独立 APK 进程的 Vulkan 查询结果，**不等于 F18droid GPU Host 已启用 Maintenance8**；独立 APK 的 Vulkan 环境可能与 F18droid 实际运行环境不同。
- 获取：仅由项目所有者按授权提供；仓库不托管该 APK 下载。报告不要包含设备序列号、账号或其他个人数据。

## 日志导出方法

1. 复现问题后、**再次启动 F18droid 之前**导出日志（每次 Guest 启动会覆盖部分日志）。
2. 打开 F18droid → **Settings → Input & Logs → Export input-related logs**，或 **Settings → Advanced → Share logs**；选择系统分享目标保存 ZIP。
3. 当前归档为 `F18droid-logs-YYYYMMDD-HHMMSS.zip`，内部目录为 `F18droid-logs/`；旧版 `idroid-logs-*.zip` 仍可由仓库脚本读取。
4. 提交 Issue 时附上 ZIP，并说明设备型号、Android/ColorOS 版本、F18droid 版本/versionCode、是否覆盖安装、复现步骤与预期结果。附日志前请自行检查并移除不希望公开的个人信息。

## 测试参与说明

- F18droid 采用**所有者邀请的闭门 Alpha**；没有公开 APK 下载、没有公开 Release、没有自动加入测试的入口。
- 实机测试遵循“短而聚焦”原则：单次默认控制在约 15–20 分钟、5–8 个核心项目；覆盖安装前先记录版本与数据状态，不卸载应用、不清 Guest 数据、不清 Shader Cache、不改系统配置。
- 如需报告问题，请先阅读 [KNOWN-ISSUES.md](KNOWN-ISSUES.md)、搜索已有 Issues，再按 [Bug report 模板](.github/ISSUE_TEMPLATE/bug.yml) 提交；缺少日志或版本信息的报告可能无法处理。
- 不要在 Issue 中上传 APK、固件、Apple 系统镜像、签名密钥、密码、设备序列号或含敏感信息的原始日志。

## 官方反馈入口

所有 F18droid 用户问题、缺陷与日志统一提交到：

**https://github.com/FollowVocal/F18droid/issues**

- 应用内：**Settings → About → Report an issue / 反馈问题** 指向同一地址。
- 上游 [tiann/iDroid](https://github.com/tiann/iDroid) 仓库及其 Issues/Discussions 用于上游 iDroid，不是 F18droid 构建的支持入口。
- 不要通过非公开渠道公开未授权 APK、Guest 数据或签名材料。

## 构建、文档与许可

- 构建说明：[BUILDING.md](BUILDING.md)、[BUILD.md](BUILD.md)
- 变更记录：[CHANGELOG.md](CHANGELOG.md)
- 支持范围：[SUPPORT.md](SUPPORT.md)
- 已知问题：[KNOWN-ISSUES.md](KNOWN-ISSUES.md)
- 贡献与翻译：[CONTRIBUTING.md](CONTRIBUTING.md)、[docs/settings-and-translations.md](docs/settings-and-translations.md)
- 许可证：GPL-3.0-or-later，见 [LICENSE](LICENSE)；上游署名与第三方组件见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)；上游源码：https://github.com/tiann/iDroid

本项目保留上游版权声明、许可证与 Fork 关联；F18droid 名称、图标与启动图仅为研究分支标识，不主张上游 iDroid 的名称、标志或图片权利。

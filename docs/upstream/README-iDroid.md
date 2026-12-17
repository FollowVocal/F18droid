# F18droid

F18droid 是基于 [tiann/iDroid](https://github.com/tiann/iDroid)（GPL-3.0-or-later）的**非官方、非商业性 Darwin 用户态兼容性研究分支**，目前专注于 **iPhone14,7 / iOS 18.6.2 (22G100) / Darwin 24.6.0**。项目与 Apple、Google 及上游 iDroid 作者均无关联，未获得其官方认可。

## 当前状态

- Android 应用名与项目名：**F18droid**；applicationId：`org.f18droid.panel`（候选）。
- 保留内部 Java/JNI namespace `dev.idroid.panel`、native 库名和 guest daemon 名以避免无必要兼容风险。
- 移除上游更新检查、iOS27 产品入口；仅支持 `iPhone14,7-ios18` profile。
- 应用图标暂沿用现有资源，不设计永久 Logo；集中替换入口为 `app/standalone.properties` 的 `APP_ICON` 与对应资源。
- 架构保留通用 Device Profile、可配置分辨率/方向、输入抽象、通用 fwprep 与共用 Mach/BSD/IOKit/GPU 兼容层，便于未来扩展 iPadOS18/tvOS18（本轮未移植）。

## 构建与运行

见 `BUILD.md`。当前 367 为内部研究候选，Debug 构建（debuggable）保留；不创建公开 Release。仓库不包含 Apple 专有固件、提取系统二进制、签名密钥或受限实验补丁。

## 许可证与来源

GPL-3.0-or-later，见 `LICENSE`；上游署名与第三方组件见 `THIRD-PARTY-NOTICES.md`。

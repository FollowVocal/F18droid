# Known Issues

> 状态说明：本列表记录 F18droid 0.4.0（versionCode 1522）的真实软件问题、兼容性限制和验证边界。状态口径：`PASS / PARTIAL / FAIL / NOT VERIFIED / NOT STARTED / BLOCKED`。**已实现**仅表示源码存在；离线测试不等于真机兼容；未完成验证不等同于功能失败。

## 当前已知问题（0.4.0 / 1522）

1. **Persistent Navigation Bar 开启后没有实际显示 — FAIL。** D93（1521）开启后设置持久化为 true，但 Android 导航栏 InsetsSource frame 为 0，PanelView 尺寸/padding 与开孔文件不变；已恢复 `navigation-bar=false`。1522 仅版本元数据变化，未修复此项。
2. **横屏及其他三个方向未验证 — NOT VERIFIED。** D93 仅验证 Portrait；Landscape、Reverse Portrait、Reverse Landscape 未实机验证。
3. **D27 实机验收未完成 — BLOCKED。** D27 设备未接入/未授权；未安装候选，未采集 Region/刘海/状态栏/方向/触摸/锁屏证据。不能用 D93 结果推断 D27 通过。
4. **Live Activities 完整生命周期未验证 — NOT VERIFIED。** 仅验证 Clock 计时器真实活动的创建、原生紧凑态、结束与返回待机；长按展开、展开卡片、收起、活动期间锁屏、横屏与触摸命中区域未验证。0.4.0 不宣称完整生命周期。
5. **Surface 尺寸变化未实机验证 — NOT VERIFIED。** 离线测试覆盖不等于实机通过。
6. **真实非法开孔文件回退未实机注入 — NOT VERIFIED。** 未向真实 Guest 开孔文件写入非法内容；离线测试通过，不等同于实机验证。
7. **锁屏 plist 写入失败注入未实机验证 — NOT VERIFIED。** 仅代码审查与离线测试，不冒充实机通过。
8. **相机仅部分验证。** 仅验证相机启动与顶部闪光灯控件触摸，不代表拍照、HEIF、Live Photo 或视频全部通过。
9. **Fit 模式 PARTIAL。** 选择生效，但 D93 面板尺寸使 hairlineSnap 将 Fit 与 Auto 几何吸附为同一结果；未单独做 Fit 触摸全量。
10. **多页横滑 / Metal API 专项 / 全触摸穷举未验证。**
11. **GPU 多平台兼容仍在研究。** 不同 Android 设备、SoC 与 Vulkan 驱动上的兼容性未全面适配或验证。Turnip/Vulkan driver 与 1521 使用相同哈希资产，但**已打包不代表在 Adreno 840 上完成完整硬件兼容性验证（NOT VERIFIED）**。
12. **蓝牙尚未完成全面适配；蜂窝网络适配尚未完成。** 不列为稳定支持功能。
13. **签名说明。** 0.4.0 沿用项目 Preview 内部测试证书（SHA-256 `f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f`，DN 含 `NOT FOR RELEASE`），**不是 Google Play 正式发行签名**；仅用于 Preview 体系内的原位升级与连续签名交付。
14. **1506 真实 Region 对照缺失 — NOT VERIFIED / 历史缺失。** 未取得 1506 环境真实 Region，不使用离线夹具冒充真实结果。

## 验收口径说明

- Native、Pixel-perfect 等铺不满屏幕或带黑边的模式：按确认口径，不追求灵动岛与物理开孔对齐；只要求 `none` 正确回退、状态栏与触摸正常、无异常刷新。
- 1522 实机冒烟验证了 1521→1522 原位升级、Guest 启动/锁屏解锁/Home、待机灵动岛、状态栏避让、开孔文件与核心解锁触摸；1521 的 D93 其余结果作为历史证据保留，整体为 PARTIAL。
- 0.4.0 不包含：Apple Photographic Styles、原生 Tone/Color 调色盘、完整 Live Activities 生命周期、B 站官方 IJK/XPC 修复、蜂窝网络、蓝牙新适配。

## 问题反馈与日志脱敏

- 请先阅读本文件并搜索已有 [Issues](https://github.com/FollowVocal/F18droid/issues)，再使用 Bug report 模板反馈。
- 日志导出：打开 F18droid → **Settings → Input & Logs → Export input-related logs**，或 **Settings → Advanced → Share logs**；请在再次启动 F18droid 前保存 `F18droid-logs-*.zip`。
- 请提供设备型号、Android 版本、F18droid 版本/versionCode（1522）、升级路径、复现步骤与预期结果。
- **禁止上传** APK、Apple 固件/系统镜像、keystore、密码、令牌、设备序列号、个人账号信息或未脱敏的原始日志。

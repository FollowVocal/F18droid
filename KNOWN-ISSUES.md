# Known Issues

> 状态说明：本列表记录 0.3.0 Preview / Build 1239 的真实软件问题与兼容性限制。**已实现** 仅表示源码存在；离线测试不等于真机兼容；未完成验证不等同于功能失败。

## 当前已知问题（0.3.0 Preview / Build 1239）

1. **GPU 多平台兼容仍在研究。** 不同 Android 设备、SoC 与 Vulkan 驱动上的 GPU 渲染兼容性尚未完成全面适配与验证，不作为稳定支持范围。
2. **蓝牙尚未完成全面适配。** 当前版本不将蓝牙列为稳定可用功能，未完成全面验证。
3. **蜂窝网络适配尚未完成。** 当前版本不将蜂窝网络列为稳定可用功能。
4. **不同 Android SoC 可能存在兼容差异。** 设备厂商、驱动版本与系统实现差异可能导致行为不同；未验证设备与功能不视为正式支持。
5. **Preview 不代表正式 Stable。** 当前 0.3.0 Preview 使用项目既有的内部测试签名（证书 DN 含 `NOT FOR RELEASE`），不是正式生产签名，也不构成稳定版承诺。

## 验证边界说明

- 相机在 0.3.0 Preview Build 1239 中已确认 UI 可以正常启动；完整拍照与录像功能尚未在恢复版本上重新执行专项验证，**未重新验证不等同于失败**。
- 不同设备上的完整 GPU、相机、音频与长时间稳定性仍需按实际测试范围单独评估；较少验证覆盖的环境不视为已通过。

## 问题反馈与日志脱敏

- 请先阅读本文件并搜索已有 [Issues](https://github.com/FollowVocal/F18droid/issues)，再使用 [Bug report 模板](.github/ISSUE_TEMPLATE/bug.yml) 反馈。
- 日志导出：打开 F18droid → **Settings → Input & Logs → Export input-related logs**，或 **Settings → Advanced → Share logs**，在再次启动 F18droid 前保存 `F18droid-logs-*.zip`。
- 请在反馈中提供设备型号、Android 版本、F18droid 版本/versionCode、升级路径、复现步骤与预期结果。
- **禁止上传** APK、Apple 固件/系统镜像、keystore、密码、令牌、设备序列号、个人账号信息或包含不希望公开内容的原始日志；提交前请自行脱敏。
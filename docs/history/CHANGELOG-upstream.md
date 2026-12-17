# Changelog

## 0.367-research (versionCode 367, 内部候选 F18droid)

- 项目与 Android 应用统一更名为 F18droid，applicationId `org.f18droid.panel`；集中配置 `PROJECT_NAME/APP_NAME/APPLICATION_ID/VERSION_CODE/VERSION_NAME/APK_NAME/APP_ICON`。
- 更新主界面、首次引导、关于页面、错误提示及中/日/英本地化中的 F18droid 品牌文案；保留 tiann/iDroid 上游署名与 GPL 许可。
- 内部 Intent action 改为基于运行时 packageName 生成，避免新旧应用标识冲突。
- 自有 guest 组件（iDroidAudio、idroid-installd、idroid-dns）重新以 iOS 18.0 最低部署目标构建；reims-graphics 仍为 27.0 待审计。
- 修复 R61 失败的主机脚本测试与 BootGuardTest，保留单 iOS18 profile、旧 iOS27 profile 拒绝及异常 profile 覆盖。
- 文档更新为 F18droid 研究分支定位，保留 App 图标集中替换入口。

## 0.366-research (versionCode 366, 内部候选)

- 移除上游更新检查与 iOS27 产品支持；实现独立 applicationId、应用名、独立签名与集中配置。

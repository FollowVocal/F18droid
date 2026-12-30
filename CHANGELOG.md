# Changelog

> 状态标签：**已实现** = 源码存在；**已离线验证** = 主机测试/静态检查通过；**已实机验证** = 有 DEV-A 或所有者真机记录；**尚未验证 / NOT TESTED / PENDING** = 没有完成对应验证。离线测试不构成真机兼容性通过，未列出的设备/功能不视为支持。

## F18droid 0.4.0 — Public Release (`0.4.0`, 1522)

**状态：PUBLIC RELEASE / CURRENT STABLE BASELINE。** 基于 R118.6 已审核生产源码，沿用既有 Preview 内部测试签名（DN 含 `NOT FOR RELEASE`，不是 Google Play 正式发行签名），包名 `org.f18droid.panel.preview`。

### 主要更新
- **灵动岛几何优化（B1）**：约束原生灵动岛高度、顶部安全间距与侧边内容缩放；状态栏避让与 D93 实测待机几何。
- **真实 DisplayCutout 识别（B2）**：读取真实 Region、开孔形状分类、深矩形安全判断、无效 Region 拒绝与原厂几何回退。
- **运行期开孔刷新**：Auto/Fill/Native/Pixel-perfect 切换发布/回退开孔信息，`none` 回退原厂 SystemAperture；空闲无重复刷新。
- **SpringBoard 锁屏配置保护（C）**：原子更新保留 Managed/mobile plist 键、owner/group/mode 与 SELinux xattr。
- **自动化测试完善（D）**：PhoneDisplay、DisplayCutoutPath、ApertureGeometry、显示模式/默认值/设置与 fwprep SpringBoard 偏好测试。
- **原生 SystemAperture（E，限定范围）**：待机/紧凑态兼容；完整 Live Activities 展开/收起/锁屏/横屏生命周期不宣称完成。
- **Preview 原位升级连续性**：1521→1522 `adb install -r` 在 DEV-B 验证成功，UID 10501、包名、签名与数据保持。

### 版本与发布信息
- **Git 分支 / Tag：** `release/v0.4.0` / `v0.4.0`
- **Git Commit / Tree：** `93ada4eb5a576da8913e787548cd2598c87be790` / `3c6a1db7785f547e6764005594a158ad00da62ee`
- **versionName / versionCode：** `0.4.0` / `1522`
- **Package ID：** `org.f18droid.panel.preview`
- **APK：** `F18droid-0.4.0.apk`（29,207,244 B）
- **APK SHA-256：** `191cef45a8ba6281123a3bd5497cf54329f0e77d04d7cbb9df1453b3f8a17c18`
- **Preview 证书 SHA-256：** `f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f`
- **Release：** https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0
- **历史资产：** 1506 为 HISTORICAL STABLE BASELINE / ROLLBACK；1507 为 GPU EXPERIMENTAL ASSET；1521 为 HISTORICAL CANDIDATE；R118.5.3.2 为 SUSPENDED / ARCHIVED。
- **0.4.0 不包含：** Apple Photographic Styles、Tone/Color 调色盘、完整 Live Activities 生命周期、B 站 IJK/XPC 修复、蜂窝网络、蓝牙新适配；Turnip 仅按实际集成状态提供，不宣称 Adreno 840 完整硬件兼容性已验证。
- **已知问题：** Persistent Navigation Bar 开启无实际显示；横屏及其他方向、Live Activities 完整生命周期、Surface 尺寸变化、非法开孔文件实机回退、D27 验收未完成/未验证；详见 `KNOWN-ISSUES.md`。

## F18droid 0.3.0 Preview — Recovery Build 1239

**状态：实验性 Preview（Pre-release），不是正式稳定版。** 基于 R117.8 已验证功能基线恢复，仅调整版本元数据以支持原位升级；沿用原 Preview 内部测试证书，不更改 Package ID。

### 恢复说明
- 恢复 R117.8 已验证功能基线。
- 保留原 Preview 签名身份。
- 修复版本升级路径兼容问题。
- 恢复原有 Wallpaper cache 配置。
- 恢复原有 CoreBrightness Registry 生成逻辑。
- 恢复原有 launchd 裁剪策略。
- 保持现有 Guest 数据与应用容器。
- 保留 R117.9 实验研发成果，不纳入当前版本。

### 0.3.0 / R117.8 功能更新（沿用已验证基线）
- 完善相机拍照与视频录制。
- 改进视频录制音频链路。
- 增加相机禁用与恢复设置。
- 优化 StorageActivity 物理占用统计。
- 增强历史日志管理。
- 优化重复文件识别。
- 简化 F18 设置页面。

### 版本与发布信息
- **功能基线：** `977b54969a42580ed7a2b21c7ce728e37efac8fa`（R117.8）
- **恢复构建提交：** `103b7b6fd1366b160781b501182e16637ac0b99d`（仅版本元数据）
- **versionName / versionCode：** `0.3.0-preview` / `1239`
- **Package ID：** `org.f18droid.panel.preview`
- **APK：** `F18droid-0.3.0-preview-recovery-1239.apk`（25,573,452 B）
- **APK SHA-256：** `fe1c8f9c0884dc58f39fd9541b897742d6245fec17eaed248b39c404a6c578a8`
- **Preview 证书 SHA-256：** `f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f`
- **Tag：** `v0.3.0-preview-build1239`；Release 标题：`F18droid 0.3.0 Preview`；类型：Pre-release。
- 1237 原始 0.3.0-preview 构建、历史 Tag 与 Pre-release 资产继续保留；不发布 0.3.1 或 R117.9 实验功能。

## F18droid 0.3.0 Preview — Version Naming Cleanup (`0.3.0-preview`, 1237, Pre-release)

**状态：实验性 Preview 构建，不是正式稳定版。** 本版本仅简化用户可见版本命名，不包含功能代码变更；既有的 1234/1235/1236 APK、旧 Tag `v0.3.0-preview-r117.8-s1.1` 与旧 GitHub Pre-release 均保留。内部研发编号 `R117.8-S1.1` 继续保留在 CHANGELOG、Git 提交历史和内部报告中。

- 用户可见版本显示：`0.3.0 Preview`；`versionName`：`0.3.0-preview`；`versionCode`：`1237`；包名仍为 `org.f18droid.panel.preview`。
- 基于 R117.8-S1.1（旧 `0.3.0-preview-r117.8-s1.1` / 1236）集成源码；除版本元数据、版本显示适配与 CHANGELOG 外未修改 Camera、Audio、StorageManager、StorageActivity、GPU、Wi-Fi、DeviceIdentity、Kernel 或 Guest 文件。
- 沿用原 Preview keystore 与 Preview 证书（SHA-256 `f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f`，DN 含 `NOT FOR RELEASE`）；仅以 Preview / Pre-release 形式发布，不标记为 Latest Stable。
- 新 Tag：`v0.3.0-preview`；Release 标题：`F18droid 0.3.0 Preview`；上传新 APK 与 `SHA256SUMS.txt`。
- 本轮不连接 DEV-A/DEV-B、不安装新 APK、不清除数据、不执行存储清理；是否升级设备由项目所有者决定。
- 功能与已知限制沿用下方 1236 版本记录：未完成全部 GPU、蓝牙、蜂窝适配；自动日志轮转尚未实现；三档可回收空间为只读分析估算。

## F18droid 0.3.0 Preview — `0.3.0-preview-r117.8-s1.1` (1236, Pre-release)

**状态：实验性 Preview 构建，不是正式稳定版。** 基于 `r117-8-integration`；Preview 签名证书 DN 含 `NOT FOR RELEASE`，仅以 Preview / Pre-release 形式发布。DEV-A（OPPO PMX110 / Android 17）已安装并完成 Storage 缓存专项实机验证；未进行全项目回归、Camera/Audio/GPU/Wi-Fi 全套重测。

### 主要更新
- Camera Disable / Enable：运行期相机关闭/启用门控，关闭时拒绝新预览、拍照、录像与变焦连接并释放 Android 相机；重新启用后重开预览。
- Camera 视频录制音频适配：Video AAC 音轨收音与 Camera 麦克风设备注册修复。
- LogCenter 日志管理：只读日志分类、清理预览与确认、清理审计、保留/轮转上限与受保护路径校验；**自动日志轮转尚未实现**。
- StorageActivity 实际物理空间统计：按文件系统分配块统计物理占用，逻辑大小单独显示。
- Sparse 文件识别：显示逻辑大小与物理分配差异，避免把 128 GiB sparse 逻辑大小误报为实际占用。
- 完整 SHA-256 重复文件检测：同大小候选流式完整哈希分组，不跟随 symlink，硬链接只计一次。
- 三档可回收空间展示：理论、安全、待所有者批准三档均为**估算/待确认空间，不是已经释放的空间**。
- Storage 扫描缓存优化：60 秒 TTL、首尾指纹校验、扫描结束重算指纹；忽略 `files/ios18` 高频 mtime 及 `cellular-state`、`.ikernel-shm` 等运行时噪声；cancelled/incomplete/UNKNOWN 不写入可复用缓存。
- F18 Settings 文字简化：简化相机、麦克风、帧率、图标、主题、日志等设置文案，并增加存储与日志管理入口。
- DeviceIdentity 与照片元数据相关功能保持：沿用 R117.5/R117-CAMERA 的每安装设备身份与 MediaStore 照片同步/EXIF 处理。

### 修复
- CMCapture `CaptureSourceInfo` 缓存未在准备配置时失效的问题。
- Camera 麦克风设备注册问题。
- 视频 AAC 音轨收音问题。
- Storage 将 128 GiB sparse 逻辑大小误报为实际物理占用的问题。
- Storage 60 秒缓存复用问题：补齐扫描完成后的指纹重算、缓存写入门禁与运行时噪声过滤。**已知限制：DEV-A 实测缓存可命中，但 `files/ios18/network-v4` 等未过滤的运行期网络状态文件若在扫描期间更新，仍可能导致首尾指纹不一致而拒绝本次缓存写入，使首次重进回退为完整扫描。**

### 已知限制
- 本构建是实验性 Preview，不是生产稳定版；Preview 证书 DN 为 `CN=F18droid R108 Preview Internal Test (NOT FOR RELEASE)`，不能作为正式生产签名版本发布。
- 未完成全部 GPU、蓝牙、蜂窝网络适配；不能视为这些模块已全面通过。
- 自动日志轮转尚未实现；LogCenter 当前提供手动分类清理与安全校验，不承诺自动轮转。
- 三档可回收空间是只读分析结果，不代表已删除或已释放任何文件。
- Storage 缓存首次重进仍受运行期网络状态文件 `network-v4` 更新影响，后续版本需继续收敛运行时噪声识别。
- 实机验收环境仅覆盖 DEV-A（OPPO PMX110 / Android 17 / API 37）；其他设备未验证。

### 版本与安装
- 包名：`org.f18droid.panel.preview`
- versionCode：`1236`
- versionName：`0.3.0-preview-r117.8-s1.1`
- APK：`F18droid-0.3.0-preview-r117.8-s1.1-1236-preview-candidate.apk`
- SHA-256：`281c3828b14cc7b7c620513e84465d2d814a3ee2d6f2da91b5e4c037b8af4ce3`
- 文件大小：25,573,452 B
- Preview 证书 SHA-256：`f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f`

## R117.8-S1 / 0.3.0-preview-r117.8-s1 — Storage Physical Accounting (1235)

**状态：源码已在 `r117-8-storage-accounting` 开发并合并到 `r117-8-integration`；15 个 Storage 主机测试与翻译检查通过；离线构建/签名/内容校验通过；DEV-A 安装 NOT TESTED（等待所有者为批准后原位升级）。**

- 版本：`versionName=0.3.0-preview-r117.8-s1`、`versionCode=1235`；保留已安装的 1234 / `0.3.0`，沿用原 Preview keystore 与证书 `f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f`。
- StorageManager：默认实际物理占用改为 `st_blocks * 512`（`Os.lstat`），逻辑大小单独保留；识别 sparse（逻辑减实际）、硬链接（按 `(dev, inode)` 只计一次并列出组）、symlink（不跟随）；同大小候选完整流式 SHA-256 分组（无 80 文件上限，1 MiB buffer）；输出理论/安全/待所有者批准三档可回收空间；保护正式 Guest root、Media/DCIM/PhotoData、release APK/keystore/bundle、reports/evidence/Git；取消已删除 experimental-test-root 误保护条目。
- StorageActivity：后台扫描、可取消、进度、60 秒缓存/指纹失效、LogCenter 返回强制重扫；UI 显示实际物理、逻辑/sparse、Guest root/磁盘镜像、重复/硬链接/可回收/受保护、采样时间与只读重新扫描；保留 LogCenter 入口，不提供直接删除。
- 离线验证：15 个真实文件系统测试类（含 sparse、hardlink、symlink、独立重复、受保护目录、权限 UNKNOWN、取消、性能）通过；`check-translations.py --require-complete values-zh values-b+zh+Hant` 617/617；新 1235 APK 离线构建签名及 ZIP/版本/证书/payload/现有入口校验通过（详见 `R117.8-S1-*.md` 报告）。
- DEV-A：不自动安装、不卸载 F18、不清除 Guest 数据；待项目所有者批准后按 `R117.8-S1-DEVICE-INSTALL-PLAN.md` 原位升级。

## R117.8 / 0.3.0 — Camera Control & Storage Management (1234)

**状态：源码已实现；Host 单元/静态测试通过；候选构建与 DEV-A 实机验证 NOT TESTED；未发布。**

- 版本：`versionName=0.3.0`、`versionCode=1234`；历史版本 1231/1232/1233 APK 均保留，Preview 证书保持 `f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f`。
- Camera Control：原设置开关仅写 SharedPreferences，且只在下次启动决定 `prepareCamera`/GPU camera 分配；R117.8 增加 `CameraControl` 与 `CameraLink` 运行期门控：关闭时拒绝新预览/拍照/录像/变焦连接与抓拍请求、释放 Android 相机并断开编码器；重新开启后重开当前预览连接。若 Guest 在相机禁用状态下启动，provider 未注册，需重启 Guest 一次完成启用。
- Log Management：新增只读日志分类清单、按类别/保留期清理预览、确认对话框、实际释放空间、清理审计历史、保留/轮转上限与路径/受保护证据安全校验；只清理 F18 白名单日志目录中的单个文件，不递归、不碰 Guest root/媒体/唯一证据。
- Storage：新增设置内存储页（后台只读统计、一级目录、最大文件、重复抽样），DEV-A 只读审计确认 40GB 主因是 `files/ios18/root`（23.34GB）与 `files/ios18/experimental-test-root`（23.30GB）两份独立 Guest root；未执行大规模清理。
- Settings UI：简化相机/麦克风/帧率/图标/主题/日志等文案，增加存储和日志管理入口，统一对话框使用 `Dialogs.builder`，保留全部有效功能与现有视觉风格。
- 测试：Host 单元 `CameraControlHostTest` 13 项、`LogCenterHostTest` 26 项通过；静态 `test_camera_control.py` 8 项、`test_r1178_settings_ui.py` 7 项通过；`test_settings_ui.py` 15/17 通过，剩余 2 项为基线已有的 `Gpu.java` 冻结哈希失配。DEV-A 真机、Guest 静态/运行、安装升级均 NOT TESTED（按门禁未安装候选 APK）。

## 0.2.0-alpha.1 — Wi-Fi Consolidation Public Test Release (1222)

**状态：已实现；离线测试通过；DEV-A 实机安装与 Wi-Fi/GPU/Home Ready 回归通过；公开测试 Pre-release（不含 Bluetooth H4）。**

- 版本：`versionName=0.2.0-alpha.1`、`versionCode=1222`、包名 `org.f18droid.panel.preview`；APK `F18droid-0.2.0-alpha.1-preview.apk`；继续使用原 Preview 证书（SHA-256 `f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f`）。
- Wi-Fi 源码整理与最小修复：修正 `kernel/hostlink.cpp` 中 Wi-Fi 控制命令写入失败时游标仍提前推进、导致 `kCmdScan` 丢失的问题；写成功后才推进游标；后台会话改为可传入游标的 `serve_wifi_client_from()` 以便重连重放；新增 `tests/host/wifitest.cpp` 写失败重试回归测试。未改变 `IDWF`/`IDWS`/`IDWC` 协议、未改 `WifiLink.java` 生产行为。
- 离线测试：19 项命名 Wi-Fi 发布矩阵（`tests/host/test_r0200_wifi_matrix.py`）通过；`test_wifi_link`、R117.1.2.4 Wi-Fi 扫描预算 17 项回归、NDK 交叉编译 `wifitest`（DEV-A 运行 `wifitest: ok`）通过。
- 构建基线：APK 内置 `libikernel.so` 保持 Production Kernel SHA-256 `744c82ebc5fcab058f051c8af8e76c733afd8458d8b9c639a4f49849ffa6d54b`；不打包 `libikernel_exp22g100.so`；默认 Production，不默认启动 Experimental H4；`OWNER_KEY_CONFIGURED=false`、`TEST_KEY_BUILD=false`、`PRODUCTION_H4_GATE=false`、`EXPERIMENTAL_H4_DEFAULT=false`。
- 保留 R117.1.4G 的 GPU 五项 Core Animation 环境变量与 `approved_gpu_system_env` 白名单；保留 FPS 浮窗、Settings、Auto/Fit/Fill/Native 与显示比例功能；蓝牙模块代码保持冻结（本轮未修改、未启动 H4、未发送 HCI）。
- DEV-A（OPPO PMX110 / Android 17 / API 37）`adb install -r` 覆盖安装成功，Guest Home Ready marker 为 `1`，Guest `wifid` 正常启动，Guest `en0` IPv4 `192.168.3.147/24`、网关 `192.168.3.1`、DNS `192.168.3.1`/`114.114.114.114` 与 Android 侧一致；无 `libikernel_exp22g100.so` 进程。
- 已知限制：`wifi` 控制桥只同步 Android 的 link/关联/SSID/BSSID/RSSI/频段/IPv4/mask/网关，DNS 由 Guest 自行管理；Android 拥有 Wi-Fi 射频，本轮未关闭 Host Wi-Fi，未做真实 AP 断连/重连测试；蓝牙、蜂窝网络、相机不在本轮完成范围；Production Kernel 按基线未重建，因此 `hostlink.cpp` 游标修复位于源码分支，1222 APK 使用既定 Production Kernel 二进制。

## R116.10.6 — Display Defaults Reset, Navigation Bar Insets & Feedback Repository Fix

**状态：已实现；主机离线验证通过；尚未构建新 APK；真机验证待进行。**

- 新增 **Restore Display Defaults / 恢复默认显示设置**（Settings → Display）：确认对话框后以单个 SharedPreferences 事务恢复 `display_mode=auto`、`pixel-perfect=false`、390 pt 默认宽度与 `scale=auto`；保留省电模式 AUTO 倍率逻辑，不删除 Guest 数据、不清理 Shader Cache、不改导航栏/输入法/GPU/壁纸偏好；恢复后刷新 Settings 并通知 `PanelView` 重算布局、清理旧触摸状态；界面大小与渲染质量提示需重启 Guest。
- 新增 `DisplayDefaults.java`、`NavigationInsets.java`；调整 `MainActivity.applyPanelInsets()`、`Device.phoneDisplay()` / `rememberNavigationInsets()`、`PhoneDisplay.usablePanel()`、`PanelView.layoutScreen()`，尝试兼容 ColorOS Android 17 手势导航 insets，避免重复扣除并保留旧行为回退。
- 反馈入口修正：`AppInfo.OFFICIAL_REPO = FollowVocal/F18droid`、`FEEDBACK_URL = https://github.com/FollowVocal/F18droid/issues`；`AppInfo.UPSTREAM_REPO = tiann/iDroid` 与上游源码链接保持不变；补齐日文反馈资源，新增静态 URL 测试 `test_17_feedback_repository_url`。
- 离线验证：PhoneDisplayTest 105、DisplayModeTest 1310、DisplaySettingTest 7、DisplayDefaultsTest 52、NavigationInsetsTest 32、NavigationLayoutTest 62、Settings UI 17/17、identitytest 8/8、翻译检查、完整 javac 170 class 均通过。
- 尚未验证：R116.10.6 修复未进入正式 APK；Persistent Navigation Bar 在 ColorOS 上的实际有效区域、显示恢复默认真机点击与重启行为均需新候选 APK 复验。上游 `#4302` 提供不同 insets 处理思路，尚未移植。

## R116.10.4 — Final Device Regression Preparation (1207)

**状态：已实现（测试准备与构建）；离线验收通过；1207 随后在 DEV-A 实机回归；未公开发布。**

- 修正 1206 独立签名实验包的签名不连续问题：使用原 Preview 签名 `preview-test.jks` 重建 1207 实验 APK（`F18droid-v0.1.116.10.3-display-experimental.apk`），包名 `org.f18droid.panel.preview`，证书 SHA-256 与 R116.10-RC1 一致。
- 保留 1196–1206、R116.10-RC1、1204 INPUTTRACE/HID_DRAIN、1206 独立签名实验 APK、GPU Checker 与 `preview-test.jks`；未覆盖历史 APK。
- 完成显示/输入/GPU 测试矩阵、设备分配、日志命名（`F18droid-logs-`，兼容 `idroid-logs-`）、回滚方案与隐私验收文档；未修改 GPU/输入/显示生产源码。
- 已离线验证：PhoneDisplayTest 105、DisplayModeTest 1310、DisplaySettingTest 7、Settings UI 15/15、identitytest 8/8、翻译检查、完整 javac 168 class；1207 APK 签名、zipalign、ABI、组件与隐私扫描通过。
- 实机记录（R116.10.5 DEV-A，1207）：安装/启动/显示模式/Pixel-perfect/生命周期与 Spotlight 输入大部分通过；**Persistent Navigation Bar DM-06 异常**；多指、Pixel-perfect 406pt/2× 触摸、完整稳定性、逐 Format GPU 矩阵 = **NOT TESTED**。

## R116.10.3 — Display Experimental Build (1206)

**状态：已实现并构建独立实验 APK；离线验收通过；未实机验证（NOT TESTED）。**

- 基于 `r116.10.2-upstream-display` 构建 1206 独立签名实验 APK（`org.f18droid.panel.preview`，`versionName=0.1.116.10.3-display-experimental`），使用独立实验证书，不改 Preview 签名。
- 验收 Auto/Fit/Fill/Native、Pixel-perfect、406 pt、`usablePanel`、`hairlineSnap`、`snapToHostRim`、F1/F2/F3 与隐私组件；APK 64 条目、ARM64 库、kernel PACE=1/DIAG=0、GPU Bundle 与 RC1 逐字节一致。
- 明确未修改 GPU Feature 白名单、Maintenance8、Metal2Vulkan、`#1587`、AegirPoster、F1/F2/F3、Guest kbd/UIKit、HID、固定 Swap；未推送/未公开发布。
- 后续 R116.10.4 因签名连续性重建为 1207；1206 文件原样保留。

## R116.10.2 — Upstream Display Integration (#1860 / #1896)

**状态：已实现；离线验证通过；随后在 1207 DEV-A 实机覆盖主要显示路径；导航栏 insets 真机仍有异常。**

- 整合上游 `#1860` 物理比例高度与 `#1896` Pixel-perfect / 406 pt：`PhoneDisplay` 支持 320/346/390/406/460/520 pt、物理比例高度与偶数 Points 高度；新增 `pixel-perfect` 偏好，默认关闭。
- `Device.phoneDisplay()` 统一 Settings 预览、Kernel `--phone-display` 与 GPU 几何；`PhoneDisplay.usablePanel()` 扣除 Persistent Navigation Bar insets；`MainActivity.applyPanelInsets()` 缓存 insets 供后台启动线程使用。
- `DisplayMode.hairlineSnap()` 对应上游 hairline 补偿；`PanelView` 使用同一显示矩形绘制与触摸归一化；保留 Auto/Fit/Fill/Native；手动 `--panel` 兼容，非法 `--panel` 继续拒绝。
- 修复 `#1860` review 提出的显式 `--panel` 与导航栏有效区域两个边界问题（离线）。
- 离线验证：PhoneDisplayTest 105、DisplayModeTest 1310、DisplaySettingTest 7、Settings UI 15/15、identitytest 8/8、翻译、完整 javac 168 class。
- 尚未验证/后续：不同 DPI、SurfaceControl 裁切、系统边缘手势、insets 时序需真机；未移植上游 360 pt、Auto 宽度、旋转/`surfaceScale`、顶部手势条与 `RimTouch`。

## R116.10.1 — Display Mode + Shader Fallback Research

**状态：显示模式已实现并离线验证；Shader 降级仅研究/离线验证，未合入生产配置；尚未真机验证。**

- 新显示模式 Auto / Fit / Fill / Native 与 Settings → Display 持久化（`display_mode`）；Auto 沿用历史 Fit 算术；Fill 等比例放大裁切、不拉伸；Native 1:1 居中（大于视图时回落 Fit）。
- 不修改 Guest 原生分辨率、GPU Viewport 或固定 Swap 参数；黑边根因在源码层定位为旧 `PanelView` 固定 Guest 比例 Fit 居中。
- Shader `#1587` 隔离研究与离线验证：证明 nearest pixel-coordinate sampler + 动态常量整数偏移子集的数学等价、SPIR-V 编译/验证与线性反例；目标 Spotlight `cnnConvWinograd` Kernel 适用性 **UNKNOWN**，未修改正式 GPU Feature 白名单、Maintenance8 或 Metal2Vulkan。
- 未构建 APK、未分配 versionCode、未修改历史 APK。

## R116.10 — UI Refresh, F1/F2/F3 Input Fixes, Log Naming & Privacy Build Prep

**状态：已实现；主机离线验证通过；F1/F2/F3 与输入链路随后在 1207 DEV-A 实机验证（多指 NOT TESTED）；隐私构建仅预审。**

- 合并 Settings 分类页与本地化 `#2780`、统一 Material AlertDialog `#2048`，新增无设备 Settings UI 兼容性测试。
- 合并 F1/F2/F3（保留原始提交，`--no-ff`）：F1 final UP/CANCEL 清理剩余真实触摸 slot；F2 生命周期边界取消活动触摸；F3 同步触摸 slot 与连接代次（`PanelLink.connectionGeneration` / `PanelView.linkGeneration`）。
- 日志归档统一为 `F18droid-logs-YYYYMMDD-HHMMSS.zip` / `F18droid-logs/`，新增 `scripts/f18droid-logs.py` 与旧 `idroid-logs-*.zip` 读取兼容；LogShare 命名与旧日志兼容测试通过。
- 可选 `IDROID_PRIVACY_BUILD=1` 路径映射预审（默认关闭）及 5 项预检测试；未修改 GPU 白名单、Maintenance8、Metal2Vulkan、AegirPoster、HID 线格式与固定 Swap。
- 离线验证：Settings UI 13/13、PanelOutbox/Stress、hidpacktest、inputlifetest、翻译、LogShare 56 项、旧日志兼容 7 项、Privacy 5 项、完整 javac 161 class；未分配正式 versionCode、未发布 APK。
- 实机补充（DEV-A 1207）：普通触摸、CANCEL、Spotlight、软键盘中英文、删除、前后台/重启恢复通过；多指 = **NOT TESTED**；Persistent Navigation Bar 异常。

## R116.9 — GPU Compatibility Development

**状态：已实现并移植；主机/离线验证通过；实机验证待定（PENDING）。**

- 从 R116.8 / 1196 基线移植 8 项 A 类 GPU 修复并保留独立提交/补丁：GPU 客户端握手不持全局锁（#2610）、host 控制连接关闭等待（#3065）、signal backtrace 行计数 clamp（#2966）、Metal2Vulkan scalar fragment color 直接使用已知成员值、1D texture array 单层视图按 1D 处理、reims-vgpu pipeline identity、`setAlphaTestReferenceValue:` 转发、接受 `setPrimitiveRestartEnabled:`。
- 构建 1197 候选（`F18droid-v0.1.0-alpha.1-preview-r116.9.apk`）；`verify-kernel-build`、reims bundle、GPU host/shim、签名与逐条目差异验收通过；GpuInitPolicyTest、gpulocktest、test_gpu_control_wait、vulkanadapttest、Metal2Vulkan 定向测试通过。
- 已知限制：Metal2Vulkan 全量运行仍有历史/工具链校验失败（2586 passed / 38 failed / 18 ignored），未宣称全量通过；PanVK 未集成；隐私构建实验未进入 1197；8 项修复的设备场景、1196 继承 GPU 初始化/Adapter/PeerWatcher 交互与闪屏回归 = **PENDING**；GPU 低版本路径与广泛兼容性未验证。

## 早期内部基线归档

- **0.367-research（versionCode 367）：** 项目/应用统一更名 F18droid、集中身份配置、本地化品牌文案、独立 Intent action、host 脚本与 BootGuardTest 修复；未完成实机验收。
- **0.366-research：** 移除上游更新检查与 iOS27 产品入口，建立独立 applicationId/应用名/签名集中配置。

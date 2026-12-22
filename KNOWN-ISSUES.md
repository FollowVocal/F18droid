# Known Issues

> 状态说明：**已实现** = 源码存在；**已离线验证** = 主机测试/静态检查通过；**已实机验证** = 有 DEV-A 或所有者真机记录；**尚未验证 / NOT TESTED** = 没有完成对应验证，不能视为通过。

## 当前已知问题（R116.10.7 维护基线）

- **Persistent Navigation Bar 在 OPPO PMX110 / Android 17 / ColorOS 上仍异常（已实机复现，修复待真机复验）。** 开关能改变 `NavigationBar_displayId_0` 可见性，系统上报 `navigationBars bottom=56`，但 1207 实机测试中 `MainActivity` 根布局与 `PanelView` 仍为完整 `1272×2772`，未见底部有效区域收缩。R116.10.6 已加入 insets 解析与布局候选修复并通过离线测试；**不得将离线测试当作真机通过**，仍需新候选 APK 在 ColorOS 上复验。
- **显示设置恢复默认已实现并通过离线验证，尚未在真机点击验收。** 仅恢复 `display_mode=auto`、`pixel-perfect=false`、390 pt 原始默认宽度和 `scale=auto`；不删除 Guest 数据、不清理 Shader Cache、不改导航栏、输入法、GPU 或壁纸偏好。界面大小与渲染质量在下次 Guest 启动时生效。
- **显示模式 Auto / Fit / Fill / Native 与 Pixel-perfect 已实机验证，但仍有未测组合。** 1207 上 Auto/Fit/Fill/Native、Pixel-perfect 390pt/3×、406pt/3×、406pt/2×、切换与生命周期通过；Pixel-perfect 406pt/2× 下的触摸映射 = **NOT TESTED**。
- **输入桥接 F1/F2/F3 已实机验证单指与文本链路，多指仍缺失证据。** 普通 DOWN/UP、CANCEL、连续点击、Spotlight、软键盘中英文输入、删除、前后台、Guest 重启通过；双指/三指触摸 = **NOT TESTED**（DEV-A 为 user build，无法注入多指）。
- **完整稳定性测试未完成。** DEV-A 只完成 35 个循环（约 7 分 23 秒）后按要求停止；完整 10–15 分钟稳定性、停止后收尾与 15 秒录屏 = **NOT TESTED**。
- **GPU 兼容性仍有大量设备侧未验证项。** 1207 仅采集 GPU 型号、Vulkan API/Driver、扩展与 Maintenance8 能力；逐 `VkFormat` Feature 矩阵、低版本 Vulkan 转换路径、PeerWatcher 设备场景、Metal2Vulkan 全量运行与广泛应用兼容性 = **PENDING / NOT TESTED**。GPU Checker 是独立诊断 APK，其结果不等于 F18droid GPU Host 已启用 Maintenance8。
- **当前仅正式支持 iPhone14,7 / iOS 18.6.2 (22G100) / Darwin 24.6.0 profile。** 不包含 Apple 固件、系统镜像或公开 APK；不正式支持 iPadOS 18、tvOS 18、iOS 27 或其他设备 profile。
- **公开同步前的仓库安全问题。** 当前树已移除真实签名口令并改为环境变量；但历史提交中仍可能包含研究签名口令，公开推送/发布前必须由项目所有者完成历史审查、凭据轮换或历史清理，**不得直接推送当前历史到公开仓库**。

## 早期轮次归档记录（R85–R92）

以下条目保留为历史调试记录，不代表当前 R116.10.6 基线的验收状态；当前平台范围仅限 iPhone14,7 / iOS 18.6.2。

- 367 候选尚未完成实机安装/宿主运行验收与完整 guest 系统启动验收；构建成功不等同于系统运行成功。
- reims-graphics guest bundle 的 LC_BUILD_VERSION 仍为 minos 27.0（SDK 27.2）；需进一步审计/重编到 iOS18 部署目标并验证运行时 API。
- Photos 的 `CMPhotoCompressionSessionAddImage`/CoreVideo HardwarePlatform/`AppleM2ScalerCSCDriver` 问题尚未通过独立媒体测试确认真实功能失败或根因。
- R60Probe v2 尚未完成。
- 应用图标暂沿用现有资源，最终图标由项目所有者确定。
- 结构上仍保留通用 Device Profile/输入/显示/fwprep 框架；当前仅正式支持 iPhone14,7 iOS18.6.2，不包含 iPadOS/tvOS 固件。

## R85 XR 555
- `BGR10_XR_sRGB` (MTLPixelFormat 555) texture creation was previously refused by `texture.rs::viewed()`; diagnostic build allows ExtendedRange. Texture view/sampling/attachment/X R decode and AegirPoster wallpaper acceptance are still unverified on device.

## R89 XR555 / 网络
- R89 已实现 raw ExtendedRange clear，M04/M05/M07 在实机通过独立像素核对（M05 raw 0xe92bdf41、M07 raw 0xc09ecaf7）；M03 采样仍返回全零（下一优先断点）；M06/AegirPoster `ExtendedRangeRead` 仍被管线拒绝，保持 BLOCKED/NotImplemented。
- R85 `viewed()` 修改的回归：含 R85/R89 GPU 的候选上 Safari 页面空白，WebKit GPU abort（color attachment 1 需要 FramebufferFetch/AttachmentFeedbackLoopLayout）；R88 网络 APK（376 基线 GPU）Safari 正常。B 设备已恢复 R88 网络 APK 作为日常可用构建。
- 网络策略：R89 修复 IPv4-mapped Apple IPv6 (`::ffff:17.x`) 绕过（仅 R89 合并候选内核，R88 冻结 APK 未改）；实际公网 QUIC 端点与后台长时资源 soak = NOT TESTED；IPv4 TEST-NET 文档段仍归类为公网地址类别，待下轮策略确认。
- 图片下载→相册导入→壁纸选择/预览/设置/重启持久化完整链路 = NOT TESTED，需 Safari 恢复后由所有者/自动化 UI 执行。

## R90 网络稳定候选 / XR555
- R90 分支N `F18droid-376-network-stable-r90.apk`（SHA `a9217b6e…8b71`）为受控互联网日常候选；内核修正 TEST-NET/保留段拒绝（`36c487a8…57c7`，95 checks/0 failures）。Apple 隔离为分层策略非绝对隔离；Guest Wi-Fi 重开后状态栏图标仍灰但实际联网恢复（NetProbe 重跑 PASS）；长时后台 CPU/内存 soak 与设备侧 IPv4-mapped IPv6 向量 = NOT TESTED。
- Safari 在分支N（376 基线 GPU / G0）访问 `baidu.com` 空白，WebKit GPU `fixed_frag_lph_cph` color attachment 1 因 FramebufferFetch/AttachmentFeedbackLoopLayout 被拒并 abort；`ent.sina.cn/sina.cn` 可加载。诊断候选 G2（`F18droid-376-xr555-diag-r90.apk`，R85 viewed + R89 clear GPU）实测 sina 与 baidu 均正常加载文字图片，日志无 fixed_frag 拒绝；G1（仅 R85 viewed）未测试（NOT TESTED），尚不能单独归因 viewed/clear。
- XRProbe 1.2 修正参考布局后：G2 上 M02/M04/M05/M11/M08 PASS；M03 仍 FAIL 且返回 raw word 位型作为 IEEE float（约 1.69e29，`0xD80BDF41`），证明 raw 上传/写回正确但 sampler XR 解码分支未进入；静态定位为运行时 `VariantKey.extended_range` 从未由绑定纹理填充（编译端 `LoweringInputs.extended_range` 为空，`lower/sampler/extended.rs` 未进入）。修复需要在 draw 时汇总绑定纹理 ExtendedRange 格式到 pipeline variant key，同时保留普通/XR sampler 键区分；尚未实现。
- XRProbe 1.2 其他未通过：M03R `texture2d<uint>` 在 BGR10_XR_sRGB 上管线拒绝；M10 alpha 四编码绘出全为 3（FAIL）；M12/M13 采样仍 0；M06 attachment fetch 因 ExtendedRangeRead 拒绝，M06 功能 BLOCKED；AegirPoster `calliope_star_fsh` 仍 pipeline refused。未获得失败时 attachment 1 精确格式及 Vulkan 运行期启用 feature/extension 清单。
- 图片→相册→壁纸选择/预览/设置/重启持久化完整链路 = NOT TESTED；Freeform 保持 BLOCKED；未修改激活/认证/签名/信任/MDM；377 保留。

## R91 已知问题更新
- XR555 采样：运行时 ExtendedRange 变体接入后，runtime sampler（`MTLSamplerState` 参数）路径触发 `IdentityDomains::TextureState` 拒绝（当前设备/配置不支持所需地址身份域能力）；M03 仍未解码。下一步：实现不依赖 IdentityDomains 的 ExtendedRange 绑定/采样路径，并用 constexpr sampler（M15）隔离验证解码数值。
- XRProbe 1.3：M15 与完整 M14 尚未在 Guest 内确认生效（NOT TESTED）；M10 BGRA10_XR_sRGB alpha 写入得到恒定 `0xbdc0bdc0`，布局/探针写入待核对。
- M06 ExtendedRangeRead：管线创建被 `Format NotImplemented (ExtendedRangeRead)` 拒绝；附件读取 F01–F08 NOT TESTED；不得删除拒绝检查伪装修复。
- Safari G1 未构建，G0/G2/G3 本轮 3 次重复对照及自有固定 HTML 页 NOT TESTED；Vulkan 实际启用 feature/extension NOT COLLECTED。
- AegirPoster 壁纸渲染/预览/设置/重启持久化 NOT TESTED；`calliope_star_fsh` 管线因 Format 拒绝。
- 网络：IPv4-mapped IPv6 设备侧补充测试、公网 QUIC、长时资源监测 NOT TESTED；R90 稳定网络候选继续日常使用。

## R92 — 上游源码分析与离线研发专项（2026-12-17）
- R92 为纯源码/离线轮次：未操作 A/B 设备、未 ADB、未安装 APK/IPA、未改 Guest 数据；设备侧结果全部 PENDING DEVICE。正式 377 保留；376 UI、371 后台卡片、R90 稳定网络候选、R85–R91 GPU 成果未变；Freeform BLOCKED。
- 上游基线：iDroid b8ea481、metal2vulkan 13d88d6、reims-vgpu 35ae0d8 已归档并解压到 r92/upstream；保护快照在 r92/snapshot。
- 关键结论：上游 runtime 新增 Aliases/AliasForm::Codes 存储别名接线但无取消 IdentityDomains 的替代机制；sampler lowering 的 constexpr 分支不读 sampler word（SOURCE VERIFIED）；ExtendedRangeRead 在 engine_fragment.rs 仍为 FormatCause。GPU revision 差异大（944 行+），近期推荐方案A（独立小补丁）+方案D（继续 R91 自主研发），B/C 整体升级暂缓。
- 视频：#1632 依赖 iOS cache fingerprint/VideoToolbox ABI，22G100 不可直接套用；需拆分通用协议（AvcProtocol/P010/NV12/IOSurface 两平面）与版本相关注册层；本轮未回移/未编译视频代码。
- #1556 改 kernel/gpu_link.h::run_swap + show_swaps event-swap + gpu-host kPresent；371 改 iokit.cpp::swap_end eventless pacing。函数不同但共享 g_swaps/present() 语义，合并需重新定义同步边界，不得覆盖 371；本轮未实施合入。
- XRProbe 1.4 源码（R/device-g/main14.m）与 IPA `r92/artifacts/XRProbe-1.4-r92.ipa` 构建成功（BUILD PASS，PENDING DEVICE）；修复 M11/M06 缓冲越界，新增 M04C 独立 clear、M04D clear+draw、非恒等 M06 校验、M15 constexpr sampler 等。独立 CPU 参考实现 `r92/tests/cpu_color_reference.py` 5 项 UNIT PASS。
- 未实施/待办：IdentityDomains 静态 sampler 变体、FramebufferFetch/own_inputs 补丁、视频通用协议回移、显示/性能补丁均 NOT IMPLEMENTED；未构建新 APK（无对应源码变化）。10 份报告与 SHA256SUMS-r92.txt 位于 `ios18-audit/round72/switcher/r90-network-xr555/r92/`。R93 九阶段设备测试计划见 `reports/ROUND93-DEVICE-TEST-PLAN.md`；设备返回前不得自行开始 R93。

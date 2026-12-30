# F18droid

F18droid 是基于开源 [iDroid](https://github.com/tiann/iDroid) 项目的 **Android 宿主环境实验性适配项目**，目标是在 Android 设备上运行 iOS Guest 环境。项目基于上游 `tiann/iDroid`（GPL-3.0-or-later）继续开发，面向 ARM64 Android 设备，当前固定 Guest 目标为 **iPhone14,7 / iOS 18.6.2 (22G100) / Darwin 24.6.0**。

F18droid 与 Apple、Google、OPPO、MediaTek 及上游 iDroid 作者均无关联，未获得其认可或赞助。仓库提供源码、构建脚本、文档与 Preview 构建发布信息；**不包含 Apple 专有固件、IPSW 或系统镜像**。固件准备由用户按适用法律与 Apple 条款自行完成；项目不提供固件、系统镜像或绕过授权、签名、认证的方法。

## 当前版本

- **Version:** F18droid **0.4.0**（Public Release / CURRENT STABLE BASELINE）
- **versionName / versionCode:** `0.4.0` / `1522`
- **Git Tag / Commit:** `v0.4.0` / `93ada4eb5a576da8913e787548cd2598c87be790`
- **Release branch:** `release/v0.4.0`
- **Package ID:** `org.f18droid.panel.preview`
- **Guest target:** `iPhone14,7`, iOS 18.6.2（22G100）
- **Signing:** Existing Preview internal test certificate (`preview-test.jks`; SHA-256 `f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f`; DN contains `NOT FOR RELEASE`). **This is not a Google Play production signing certificate.**
- **APK:** `F18droid-0.4.0.apk`（29,207,244 bytes）
- **APK SHA-256:** `191cef45a8ba6281123a3bd5497cf54329f0e77d04d7cbb9df1453b3f8a17c18`

> 0.4.0 is the R118.6 display-system stable baseline, released from audited source with the existing Preview signing identity for in-place upgrades. It is a public Preview-signed stable baseline, not a Google Play production build.

## 0.4.0 Highlights

- **Dynamic Island geometry:** bounded native aperture height, top safe gap and side content scale; status bar avoids the island.
- **Real DisplayCutout handling:** reads the real Android DisplayCutout Region, classifies camera windows, rejects invalid Regions and falls back to the original geometry.
- **Runtime cutout refresh:** Auto/Fill/Native/Pixel-perfect refresh `.idroid-camera-hole`; `none` falls back to the original SystemAperture. Non-fullscreen modes do not pursue physical cutout alignment.
- **SpringBoard preference protection:** atomic updates preserve Managed/mobile plist keys, ownership, mode and SELinux xattrs.
- **Automated tests:** PhoneDisplay/DisplayCutout/ApertureGeometry/display mode/display defaults/display settings/fwprep SpringBoard preference tests.
- **SystemAperture:** native standby and compact Live Activity compatibility only; full Live Activities lifecycle is not claimed.
- **In-place upgrade:** 1521 → 1522 `adb install -r` verified on DEV-B with UID `10501`, package, signature and data preserved.

### Not included in 0.4.0

Apple Photographic Styles, Tone/Color palettes, full Live Activities lifecycle, Bilibili IJK/XPC fixes, cellular network or Bluetooth adaptation. Turnip/Vulkan driver is packaged with the same driver/LICENSES hashes as 1521; being packaged does **not** mean full Adreno 840 hardware compatibility is verified.

## Downloads

GitHub Releases: **https://github.com/FollowVocal/F18droid/releases**

Current release **F18droid 0.4.0**:

- Release page: https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0
- APK: `F18droid-0.4.0.apk` (29,207,244 bytes)
- APK SHA-256: `191cef45a8ba6281123a3bd5497cf54329f0e77d04d7cbb9df1453b3f8a17c18`
- Checksums and docs: `SHA256SUMS`, `CHANGELOG-R118.6.md`, `RELEASE-NOTES.md`, `KNOWN-ISSUES.md`, `INSTALL-GUIDE.md`

Historical baseline 1506 remains the rollback asset; 1507 remains an experimental GPU asset; 1521 remains the historical R118.6 device-acceptance candidate. See `VERSION-BASELINE.md`.

### Install and upgrade

1. Download the APK and `SHA256SUMS` from the Release page and verify the SHA-256.
2. This build uses the existing Preview internal test certificate, **not a Google Play production signature**; only install APKs from this repository's Releases.
3. Existing `org.f18droid.panel.preview` 0.3.x Preview installs can upgrade in place with `adb install -r F18droid-0.4.0.apk` when the versionCode increases and the signing certificate is unchanged.
4. **Do not uninstall the old version, clear app data or rebuild the Guest root.** If a signature mismatch occurs, stop and report it instead of clearing data.
5. Firmware/Apple system images are not included in this repository; prepare the Guest environment according to project documentation.

## Known Issues

See [KNOWN-ISSUES.md](KNOWN-ISSUES.md). Current highlights:

- Persistent Navigation Bar has no actual visible effect when enabled (FAIL in D93).
- Landscape and the other three orientations were not verified (NOT VERIFIED).
- D27 device acceptance was not completed (BLOCKED).
- Full Live Activities expand/collapse/lock-screen/landscape lifecycle was not verified.
- Surface size changes and real invalid-cutout-file fallback were not verified on device.
- Camera verification covers launch and the top flash control only; it does not claim full photo/HEIF/Live Photo/video validation.

## 日志导出与问题反馈

1. 复现问题后、**再次启动 F18droid 之前**导出日志（每次 Guest 启动会覆盖部分日志）。
2. 打开 F18droid → **Settings → Input & Logs → Export input-related logs**，或 **Settings → Advanced → Share logs**；选择系统分享目标保存 ZIP。
3. 当前归档为 `F18droid-logs-YYYYMMDD-HHMMSS.zip`，内部目录为 `F18droid-logs/`；旧版 `idroid-logs-*.zip` 仍可由仓库脚本读取。
4. 通过 [Bug report 模板](.github/ISSUE_TEMPLATE/bug.yml) 提交到 https://github.com/FollowVocal/F18droid/issues 。请附上日志 ZIP，并说明设备型号、Android 版本、F18droid 版本/versionCode、是否覆盖安装、复现步骤与预期结果。
5. 提交前请检查并移除个人敏感信息；**不要**在 Issue 或日志中上传 APK、Apple 固件/系统镜像、keystore、密码、令牌、设备序列号或含敏感信息的原始日志。

## 构建、文档与许可

- 构建说明：[BUILDING.md](BUILDING.md)、[BUILD.md](BUILD.md)
- 变更记录：[CHANGELOG.md](CHANGELOG.md)
- 已知问题：[KNOWN-ISSUES.md](KNOWN-ISSUES.md)
- 支持范围：[SUPPORT.md](SUPPORT.md)
- 贡献指南：[CONTRIBUTING.md](CONTRIBUTING.md)
- 许可证：GPL-3.0-or-later，见 [LICENSE](LICENSE)
- 上游署名与第三方组件：[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)、[MODIFICATIONS.md](MODIFICATIONS.md)
- 上游源码：https://github.com/tiann/iDroid

本项目保留上游版权声明、许可证与 Fork 关联；F18droid 名称、图标与启动图仅为项目标识，不主张上游 iDroid 的名称、标志或图片权利。
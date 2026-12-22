# R117.1.4 Experimental Build Manifest

Build artifacts: `build/experimental/r117.1.4/`

Manifest JSON（`manifest/kernel-manifest-exp.json` 与 `manifest/host-manifest-exp.json`）
严格包含 9 个字段：

- `experimental: true`
- `target_machine: "iPhone14,7"`
- `target_os_build: "22G100"`
- `target_darwin: "24.6.0"`
- `kernel_sha256`: 实际编译的 `ikernel-22g100-exp` SHA-256
- `host_sha256`: **provisional** 编译 Host Java 源码集合摘要（不是 APK 哈希）
- `production_h4_gate: false`
- `experimental_h4_default: false`
- `token_required: true`

**状态说明：** Host APK 因 versionCode 1208–1212 全部已使用、1213 为受保护回滚包而被阻断。
在项目所有者决定版本号方案前，`host_sha256` 仅绑定 Host 源码 bundle；完整 Host APK
Manifest 绑定与签名检查保持 BLOCKED。详见 `build/experimental/r117.1.4/manifest/PROVISIONAL-NOTE.txt`。
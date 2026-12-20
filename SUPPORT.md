# Support and Scope

F18droid is an **experimental compatibility layer** for running iOS environments on
ARM64 Android devices. It targets early test hardware, not production devices.

- Supported public source baseline: **R116.8 / build 1196**
  (public source tag `v0.1.0-alpha.1-r116.8`; retained `r116.5` and `v0.1.0-alpha.1`).
- This repository provides **source only**. There is no public APK download and no
  GitHub Release binary. Closed-alpha APKs are handled separately under owner
  authorization.
- Before reporting an issue, read [`KNOWN-ISSUES.md`](KNOWN-ISSUES.md),
  [`docs/GPU-SUPPORT-MATRIX.md`](docs/GPU-SUPPORT-MATRIX.md) and
  [`docs/BUG-REPORT-TEMPLATE.md`](docs/BUG-REPORT-TEMPLATE.md).
- Use the GitHub issue forms under `.github/ISSUE_TEMPLATE/`. Redact serial numbers,
  local paths, account IDs, private logs and credentials.
- **Never attach** APK files, signing keys/keystores, passwords, tokens, Apple firmware,
  IPSW/system images or private logs.

Upstream iDroid links (reference only; do not expect upstream to support F18droid changes):

- https://github.com/tiann/iDroid
- https://github.com/tiann/iDroid/issues
- https://github.com/tiann/iDroid/discussions

F18droid does not provide a support SLA or guarantee that a particular GPU, Android
version, application or Apple firmware combination will work. R116.8 improves GPU
compatibility and initialization/fallback robustness, but does not claim universal GPU
support, fully solved flicker, or completed validation of low-version Vulkan conversion
paths.

# Bug Report Template (offline copy)

When opening a GitHub issue, use `.github/ISSUE_TEMPLATE/bug_report.yml`. If you need
to prepare a report offline, collect the following information and redact all personal
data before posting:

1. F18droid version/baseline (`R116.8 / build 1196`, public source tag
   `v0.1.0-alpha.1-r116.8`) and commit hash if known.
2. Device model, SoC/GPU, Android version, Vulkan driver version (if known).
3. Install/upgrade path: fresh install, in-place upgrade from a named build (for example
   R116.5 / 1171 or R116.8 candidate 1195), or a local source build.
4. Whether GPU rendering was enabled or CPU fallback occurred; if known, whether the
   report relates to #1989, #2413, #2495, #2768, #2840, #3061, #3445, #3658, #3663,
   #2772 A+B, Shader Translator 2473, the GPU initialization state machine / fallback,
   Vulkan Adapter, PeerWatcher, kernel build configuration consistency, the FPS overlay
   or the settings shortcut entry.
5. Exact build commands or reproduction steps; configuration files used (paths redacted).
6. Observed vs expected behaviour; whether observed on a real device or only statically.
7. Redacted logs only. Remove serial numbers, account IDs, local absolute paths, private
   logs and any Apple firmware/system binary.

Before reporting, check `KNOWN-ISSUES.md` and `docs/GPU-SUPPORT-MATRIX.md`; unverified
devices and features are not promised support.

**Never include:** keystores, signing passwords, tokens, API keys, personal logs, device
serials, Apple proprietary firmware/IPSWs, or APK binaries.

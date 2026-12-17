# Bug Report Template (offline copy)

When opening a GitHub issue, use `.github/ISSUE_TEMPLATE/bug_report.yml`. If you need
to prepare a report offline, collect the following information and redact all personal
data before posting:

1. F18droid version/baseline (`v0.1.0-alpha.1`, R114/378 source) and commit hash if known.
2. Device model, SoC/GPU, Android version, Vulkan driver version (if known).
3. Whether GPU rendering was enabled or CPU fallback occurred.
4. Exact build commands or reproduction steps; configuration files used (paths redacted).
5. Observed vs expected behaviour; whether observed on a real device or only statically.
6. Redacted logs only. Remove serial numbers, account IDs, local absolute paths, private
   logs and any Apple firmware/system binary.

**Never include:** keystores, signing passwords, tokens, API keys, personal logs, device
serials, Apple proprietary firmware/IPSWs, or APK binaries.
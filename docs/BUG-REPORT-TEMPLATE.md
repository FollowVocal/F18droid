# Bug Report Template (Offline Copy)

When opening a GitHub issue, use [`.github/ISSUE_TEMPLATE/bug_report.yml`](../.github/ISSUE_TEMPLATE/bug_report.yml). For an offline draft, collect the following information and redact all personal data before posting:

1. F18droid version and versionCode (for example `0.4.0` / `1522`), and commit hash if known.
2. Android host model and Android version; include SoC/GPU or Vulkan driver only if known (no serial numbers).
3. Guest model/profile: D93 (iPhone 16 Pro), D27 (iPhone 14), or other/source build.
4. Problem description and numbered reproduction steps.
5. Expected result and actual result.
6. Redacted screenshots or exported `F18droid-logs-*.zip`; write `N/A` if unavailable.
7. Whether the result was observed on a real device or only in static/host tests, plus any relevant display/camera mode or upgrade path.

Before reporting, read [KNOWN-ISSUES.md](KNOWN-ISSUES.md) and [DEVICE-COMPATIBILITY.md](DEVICE-COMPATIBILITY.md), and search existing [Issues](https://github.com/FollowVocal/F18droid/issues).

**Never include:** passwords, tokens, API keys, signing keys or keystores, device serial numbers, personal photos, local absolute paths, private/unredacted logs, Apple firmware/IPSW files, or APK binaries.

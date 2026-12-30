# Development Guide

This guide describes the day-to-day workflow for contributing to F18droid. See [CONTRIBUTING.md](../CONTRIBUTING.md) for contribution policy and [BUILD.md](BUILD.md) for build commands.

## Stable baseline and branches

- **Current public release:** `0.4.0` / versionCode `1522`, tag `v0.4.0`, commit `93ada4eb5a576da8913e787548cd2598c87be790`.
- The `v0.4.0` tag and official APK are frozen. Do not modify released tags, rewrite release commits, or overwrite Release assets.
- `main` is kept aligned with accepted release baselines through reviewed pull requests. Do not force-push or delete `main`.
- Start new work from the current stable tag or an explicitly designated development branch. Use one branch per topic or issue.
- Release branches preserve frozen baselines (for example `release/v0.4.0`); experimental work stays on independent branches and is merged only after review.

## Change scope

- Keep one primary problem per development round and one topic per commit.
- Prefer reusing upstream implementations, but do not merge unreviewed upstream code wholesale.
- Production changes must be independently revertible.
- Update [CHANGELOG.md](../CHANGELOG.md) only for version-level entries; use clear commit messages for individual changes.
- Do not include unrelated refactoring, generated build output, or private experiment reports in a pull request.

## Build and test loop

1. Follow [BUILD.md](BUILD.md) and [BUILDING.md](../BUILDING.md) for the components you touch.
2. Run the host/unit tests relevant to the change, for example:

   ```sh
   cd tools/fwprep && go test ./...
   cd ../..
   python3 -m unittest tests/host/test_device_profile.py tests/host/test_install_ipa_profiles.py
   ```

3. Run component-specific scripts under `scripts/test-*.sh` when applicable.
4. Record the exact commands and results in the pull request. If a test was not run, say so explicitly.

## Verification labels

Use the repository's evidence vocabulary consistently:

- **Verified:** reproduced on a real device for the stated scope.
- **Partially verified:** some real-device scenarios passed; remaining scope is explicitly unverified.
- **Experimental:** available for testing without a compatibility guarantee.
- **Not verified:** no real-device evidence; do not present static or host-only checks as device validation.
- **PASS / PARTIAL / FAIL:** outcome labels where a check was actually executed.

Never mark an unexecuted device test as PASS. Do not generalise a D93 result to D27 or to other Android devices.

## Pull requests and review

- Use the [Pull Request template](../.github/PULL_REQUEST_TEMPLATE.md) and describe purpose, scope, related issues, test results, Guest/CameraLink/GPU impact, device verification needs, and rollback.
- One substantive topic per pull request; keep documentation, license, governance, and source changes in separate commits or PRs where practical.
- Resolve all review conversations before merge.
- Do not commit APKs, build caches, signing keys, passwords, tokens, personal paths, device serials, private logs, or Apple firmware.
- Release APKs are built and published by maintainers only after the release checklist and SHA-256 verification.

## Repository layout

- `app/` — Android app and host integration.
- `kernel/`, `guest/`, `tools/` — user-space kernel, Guest components, and firmware preparation.
- `gpu/`, `third_party/` — GPU host, patches, and pinned third-party sources.
- `docs/` — current documentation and retained historical notes.
- `.github/` — issue and pull request templates, lightweight checks.

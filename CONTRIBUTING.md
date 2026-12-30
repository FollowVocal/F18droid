# Contributing to F18droid

F18droid is an early-stage experimental fork based on [tiann/iDroid](https://github.com/tiann/iDroid). Contributions are welcome when they are small, evidence-based, and respectful of the project's licenses and users.

## Before you start

- Current public release: **0.4.0** / versionCode `1522`, tag `v0.4.0`, commit `93ada4eb5a576da8913e787548cd2598c87be790`.
- Read [docs/KNOWN-ISSUES.md](docs/KNOWN-ISSUES.md), [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md), and [SECURITY.md](SECURITY.md).
- Check existing issues and pull requests before starting duplicate work.

## Branch and commit workflow

1. Start from the current stable tag or the development branch designated for the task.
2. Create one independent branch for one primary issue or development round.
3. Keep one topic per commit and avoid unrelated refactoring or generated output.
4. Prefer reusing upstream implementations, but do not merge unreviewed upstream code wholesale.
5. Do not modify stable tags, rewrite public release history, or force-push `main`.
6. Keep production changes independently revertible.
7. Resolve all review conversations before merge.

## Testing and verification

- Provide automated test commands and their actual results in the pull request.
- Label real-device, host-only, static, and untested scopes separately: **Verified**, **Partially verified**, **Experimental**, **Not verified**, or **PASS / PARTIAL / FAIL**.
- If a change was not verified on a real device, state that explicitly. Do not present offline or host tests as device validation.
- Do not generalise a D93 result to D27 or to other Android devices.

## Build and local checks

A short local build outline is in [docs/BUILD.md](docs/BUILD.md); detailed pinned-source instructions are in [BUILDING.md](BUILDING.md). Typical checks:

```sh
cd tools/fwprep && go test ./...
cd ../..
python3 -m unittest tests/host/test_device_profile.py tests/host/test_install_ipa_profiles.py
```

Run component-specific tests under `scripts/test-*.sh` when relevant. Do not commit build output or caches.

## What not to commit

Never commit:

- keystores, signing certificates, signing passwords, API keys, or tokens;
- APK/AAB binaries, `build/` or `work/` output, local properties, or generated caches;
- personal email addresses, local absolute paths, private workspace configuration;
- device serial numbers, account IDs, private logs, private screenshots, or local evidence directories;
- Apple firmware, IPSW files, system images, or proprietary Apple binaries;
- unlicensed third-party files or upstream images/logos without permission.

When adding third-party code or patches, include the upstream commit, license, NOTICE, and corresponding-source mapping in [SOURCE-MAPPING.md](SOURCE-MAPPING.md) and [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).

## Licensing

F18droid's project license and third-party license boundaries are documented in [LICENSE](LICENSE), [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md), [TRADEMARKS.md](TRADEMARKS.md), and [licenses/](licenses/). Preserve copyright, license, and NOTICE files. By contributing, you agree that your contribution is licensed under the applicable project and component licenses. Do not change the project license without maintainer and owner approval.

## Pull requests and releases

- Use the [Pull Request template](.github/PULL_REQUEST_TEMPLATE.md).
- Describe the purpose, scope, related issues, test results, Guest/CameraLink/GPU impact, device verification needs, and rollback.
- Release APKs must include a published SHA-256 and stay attached to GitHub Releases only.
- Do not build or upload a new Release APK from a documentation-only pull request.
- Use the Bug Report or Feature Request issue templates; redact sensitive information before posting.

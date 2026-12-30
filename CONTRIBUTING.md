# Contributing and Branch Policy

Thanks for considering a contribution. F18droid is an early-stage experimental fork
based on [tiann/iDroid](https://github.com/tiann/iDroid) (GPL-3.0-or-later).

## Scope

- Keep changes small, testable and tied to a documented issue or baseline item.
- Current public release / stable baseline: **F18droid 0.4.0 / versionCode 1522**
  (Git tag `v0.4.0`, commit `93ada4eb5a576da8913e787548cd2598c87be790`, release branch `release/v0.4.0`).
- Historical rollback baseline: **1506** (`2a5e3dc357e37019835e568fa4d31be259b2c5fc`). GPU experimental asset: **1507** (`b897b4b35e66db4522165aeee5f114790c9b2516`). Historical device-acceptance candidate: **1521** (`446fc41f69ce6919140a4cab031b41161a737369`).
- Keep 0.4.0 production source and APK frozen after public release; new work belongs on independent branches (for example `r119-photographic-styles`).
- Do not submit changes intended to restore deferred wallpaper/Extended Range work,
  enable PanVK, add upstream patches without review, or commit APKs/keys to Git.
  Release APKs are attached to GitHub Releases only, using the existing Preview signing identity.
- Respect the license boundaries: F18droid is GPL-3.0-or-later; `metal2vulkan` and
  `reims-vgpu` are GPL-2.0-or-later OR LGPL-3.0-or-later; `libadrenotools` and
  `linkernsbypass` are BSD-2-Clause. Preserve copyright/license/NOTICE files.

## Branches and history

- Current development: dedicated feature branches (for example `r119-photographic-styles`); `dev` only for integration.
- Experimental patches: `experiment/*` branches.
- Release branches: `release/v0.4.0` (0.4.0 / 1522). Public release tag `v0.4.0` points to `93ada4eb5a576da8913e787548cd2598c87be790`.
- Stable `main`: aligned with accepted public/frozen baselines only; merge release work through reviewed Pull Requests. History is not rewritten to hide private metadata that was never committed. Do not force-push `main`, rewrite `main`, or delete the R117.8/R117.9 recovery commits.
- Do not rewrite already-public commits to scrub private author metadata; public
  synchronization commits use the public GitHub noreply identity.
- Do not force-push `main` or remove existing tags/releases.

## Privacy and artifacts

Never commit:

- keystores, signing certificates, signing passwords, API keys or tokens;
- personal email addresses or private Git author metadata;
- local machine absolute paths, home directory names or private workspace configuration;
- device serial numbers, account IDs, private logs or internal evidence;
- unredacted screenshots, APK binaries, Guest data, Apple firmware/IPSW/system images;
- unrelated historical build output or unlicensed third-party files.

When adding a third-party source or patch, include its exact upstream commit/version,
license, NOTICE, and the corresponding-source instructions in `SOURCE-MAPPING.md` and
`THIRD-PARTY-NOTICES.md`.

## Release and verification policy

- Release notes must distinguish `PASS / PARTIAL / FAIL / NOT VERIFIED / NOT STARTED / BLOCKED`; never report unexecuted device tests as PASS.
- Keep the Preview signing certificate (`preview-test.jks`, SHA-256 `f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f`) unchanged for Preview-line releases; the certificate DN contains `NOT FOR RELEASE` and is not a Google Play production signature.
- Verify `apksigner verify --print-certs`, versionCode/versionName, package ID, APK SHA-256 and upgrade continuity before publishing.
- Publish GitHub Releases only after final review/authorization; never overwrite a published tag or delete historical Releases/Tags.

## GPU patches and source snapshots

- Patch files live under `gpu/patches/<component>/` and should be generated in
  `git format-patch` format with a sanitized public author identity. Do not embed
  private hostnames or email addresses.
- The default R116.8 recipe is `gpu/r116.8-series.conf`; keep patch count/order and
  pinned `Cargo.lock` in sync with the vendored snapshot under `third_party/`.
- Before proposing a change, run the relevant source/patch checks:
  `scripts/test-gpu-patches.sh series` and, where practical, the host tests described in
  `BUILDING.md`.
- Record only actual verification results. Never mark unexecuted device tests as PASS.

## Pull requests

- Describe what changed and why, cited files/issue references, and verification evidence.
- Note any known limitations, unverified GPUs/Vulkan paths, or follow-up work.
- `main` is intended to be protected: no force push, no deletion, PR review with at least one maintainer approval, and conversation resolution. Protection changes require maintainer/admin confirmation so they do not block normal release flow.
- By contributing, you agree your contribution is licensed under the project's and
  affected component's applicable open-source licenses.

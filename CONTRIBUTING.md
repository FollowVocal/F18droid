# Contributing and Branch Policy

Thanks for considering a contribution. F18droid is an early-stage experimental fork
based on [tiann/iDroid](https://github.com/tiann/iDroid) (GPL-3.0-or-later).

## Scope

- Keep changes small, testable and tied to a documented issue or baseline item.
- Current public source baseline: **R116.8 / build 1196**
  (public source tag `v0.1.0-alpha.1-r116.8`; retained `r116.5` and `v0.1.0-alpha.1`).
- Do not submit changes intended to restore deferred wallpaper/Extended Range work,
  enable PanVK, add upstream patches without review, or publish APKs/keys.
- Respect the license boundaries: F18droid is GPL-3.0-or-later; `metal2vulkan` and
  `reims-vgpu` are GPL-2.0-or-later OR LGPL-3.0-or-later; `libadrenotools` and
  `linkernsbypass` are BSD-2-Clause. Preserve copyright/license/NOTICE files.

## Branches and history

- Current development: `dev` or dedicated feature branches.
- Experimental patches: `experiment/*` branches.
- Stable `main`: aligned with accepted public/frozen baselines only; history is not
  rewritten to hide private metadata that was never committed.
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
- By contributing, you agree your contribution is licensed under the project's and
  affected component's applicable open-source licenses.

# Source Mapping and Update History

This document maps the public repository to its upstream sources and patches. It is
updated for the **R116.8 / build 1196** public source synchronization (public source tag
`v0.1.0-alpha.1-r116.8`; retained tags `r116.5` and `v0.1.0-alpha.1` are unchanged).

## 1. Repository relationship

- Fork target: [`FollowVocal/F18droid`](https://github.com/FollowVocal/F18droid).
- Upstream: [`tiann/iDroid`](https://github.com/tiann/iDroid), which this repository
  remains a GitHub fork of. The fork relationship, old branches and historical tags are
  not removed.
- Public `main` before this sync: `b41796b5` (R116.5 / build 1171 public source snapshot).
- New public sync commit: generated on branch `r116.8-public-source` and fast-forwarded
  to `main`; its exact commit SHA and tag target are recorded in the R116.8-G remote
  verification report. The commit uses the public GitHub noreply author identity and
  does not import private local Git history.
- Fixed private source baseline used to prepare this public snapshot (not published as
  private history): main repository `c1efcb69aae21eb9757e16f3c4f14cfa2e88161c`,
  versionCode **1196**, versionName `0.1.0-alpha.1-preview-r116.8e`.

## 2. Exact R116.8 component remotes and commits

| Component | Upstream base | Frozen component commit | Public source form |
| --- | --- | --- | --- |
| F18droid main tree | `tiann/iDroid` + F18droid changes | `c1efcb69aae21eb9757e16f3c4f14cfa2e88161c` (private frozen baseline) | public sanitized tree from that baseline; public sync commit on `main` |
| metal2vulkan | `ea3ae5c095719234b213ec521b67e16b5dffc6d5` | `853d7dab1b78bffba849ef90505c9a50302b5655` | `third_party/metal2vulkan/` + `gpu/patches/metal2vulkan/0001`–`0058` + pinned `Cargo.lock` (`fe49a80ce607c42d1c207be076f2a88dad622a4d0fc7e4edf21fe3b4dbd501fa`) |
| reims-vgpu | `abc5591f05303feed659d4236edfdef15c03aec7` | `06040cfa599aa34bf4e8966acaedb15969c3dcee` | `third_party/reims-vgpu/` + prepare + `gpu/patches/reims-vgpu/0001`–`0042` + pinned `Cargo.lock` (`e7894f16e379bf7d746cc7b3ce66ccee82789b8d4e87a8e0c2c45dffc146fdbd`) |
| libadrenotools | upstream repository (pinned) | `8fae8ce254dfc1344527e05301e43f37dea2df80` | `third_party/libadrenotools/` (vendored full source; BSD-2-Clause; `licenses/libadrenotools/LICENSE`) |
| linkernsbypass (libadrenotools submodule) | submodule of libadrenotools | `aa3975893d83ef1bc84c321ec60c65fbf1287887` | `third_party/libadrenotools/lib/linkernsbypass/` (materialized full source, no empty submodule; BSD-2-Clause; `licenses/linkernsbypass/LICENSE`) |
| reims-vgpu `vendor/qemu` | git submodule | `cb715e98d789477d58aaf8c825466f86ceaa88ab` | materialized under `third_party/reims-vgpu/vendor/qemu/` (retained unchanged from R116.5) |

Pinned upstream pins are also listed in `gpu/sources.lock` (`metal2vulkan`,
`reims-vgpu`, `libadrenotools`, and optional `mesa`). `mesa`/Turnip is **not** vendored
and PanVK is not integrated.

### Patch series counts

- `gpu/patches/metal2vulkan/`: **58 patches** (`0001`–`0058`), on upstream
  `ea3ae5c` → R116.8 snapshot `853d7dab1`.
  - R116.5 series: `0001`–`0052` (including #1989/#2413/#2495 etc. as recorded in
    `CHANGELOG.md` and old docs).
  - R116.6–R116.8 additions: `0053`–`0058` (#3061 16-bit storage capability; R116.7
    pipeline failure cache/logging; #2772 A+B sampler/vertex-stride combination and
    Lavapipe tests; 2473 Shader Translator semantics).
- `gpu/patches/reims-vgpu/`: `prepare.sh` + `android-as-linux.py` + **42 numbered
  patches** (`0001`–`0042`), on upstream `abc5591f` → R116.8 snapshot `06040cfa5`.
  - R116.5 series: `0001`–`0030` (including #2768, #2840).
  - R116.6–R116.8 additions: `0031`–`0042` (#3445 command-buffer handler block
    lifetime/reentrancy tests and follow-up test fixes).
- `gpu/r116.8-series.conf` is the default recipe read by `scripts/gpu-sources.sh`;
  `gpu/patches/*/README` and `gpu/README.md` describe authoring conventions.

The R116.8 patch files were generated from the frozen component commits using the same
format as the R116.5 series, with public sanitized author identity
(`F18droid <r116.8@local>`) and without private email addresses or hostnames. Patch
diff content matches the frozen component commits.

## 3. What changed since R116.5 / build 1171

Core F18droid tree changes (private `dc216dcd...` → `c1efcb69...`):

- `app/src/dev/idroid/panel/Gpu.java` and new `GpuInitPolicy.java`: GPU initialization
  state machine and automatic fallback policy.
- `gpu/host/gpu-host.cpp` and new files `gpu/host/vulkan_adapt.c`,
  `vulkan_adapt.h`, `vulkan_adapt_fns.inc`, `peer_watch.hpp`: Vulkan Adapter shim and
  PeerWatcher / disconnect cleanup integration.
- `gpu/host/vulkan_shim.c`: propagate adapter/interception; `--adapt` support.
- `kernel/gpu.cpp`, `kernel/gpu.h`, `kernel/iokit.cpp`: GPU PCI ID/IOKit bridge fixes
  (#3658/#1989 path changes).
- `kernel/swap-build-config.cmake`: fixed `SWAP_PACE_EXPERIMENT=1`,
  `SWAP_DIAG_DETAIL=0` compile definitions.
- `CMakeLists.txt` and `kernel/CMakeLists.txt`: wire fixed Swap config and build
  consistency.
- `scripts/build.sh`, `scripts/build-gpu.sh`, `scripts/build-apk.sh`,
  `scripts/verify-kernel-build.py`: verify kernel build manifest and build Adapter/
  shim/hook pieces; no compiled artifacts are committed.
- `tests/host/*` (kernel/gpu, gpu-host reply wakeup, Vulkan adapter, PeerWatcher,
  pipeline tests): host-side regression coverage (see exact file list in
  `gpu/patches/` and repository tree).
- `app/preview.properties` / `app/standalone.properties`: public-safe identity templates
  updated to R116.8 / versionCode 1196.
- `gpu/r116.8-series.conf` replaces `gpu/r116.5-series.conf`.

`third_party/` updated to the exact R116.8 snapshots and `libadrenotools` added with full
submodule source. All R116.5 GPU fixes/patches remain present; nothing was deleted.

## 4. Historical public tags / baselines

| Public tag/branch | Baseline | Notes |
| --- | --- | --- |
| `v0.1.0-alpha.1-r116.8` (new) | R116.8 / 1196 source snapshot | public source preview tag created by R116.8-G; no Release/APK |
| `r116.5` (retained) | R116.5 / 1171 | previous public source sync; tag unchanged |
| `v0.1.0-alpha.1` (retained) | R114 / 378 | initial public source candidate; unchanged |
| `main` (before sync) | `b41796b5...` | R116.5 public source sync commit |

Old tags and Releases are not deleted or rewritten. Other remote branches are preserved.
No APK is stored in tags or Releases.

## 5. How to verify source correspondence

From a fresh clone of the public repo:

```sh
scripts/test-gpu-patches.sh series
```

This clones the pinned upstream bases into `build/gpu-patches/<component>` and applies
the recipe-selected patches, then checks that the result matches what a `save` would
write. In R116.8 verification, the regenerated `metal2vulkan` tree matched
`third_party/metal2vulkan/` (excluding `.git`) byte-for-byte, and the regenerated
`reims-vgpu` tree matched `third_party/reims-vgpu/` outside the materialized
`vendor/qemu/` and `.git`; both `Cargo.lock` files matched the vendored snapshots.

Cross-toolchain bit-for-bit APK reproducibility is not claimed. Candidate 1196 APK has
historical local build path residues and is not uploaded publicly; source archive
privacy/license audit was performed separately (R116.8-G reports).

## 6. Before pushing a new GPU patch

Read `gpu/README.md` and keep `gpu/r116.8-series.conf`, `gpu/patches/*`, `third_party/*`
and this document in sync. Patches must use a public author identity and must never
contain local paths, personal emails, serial numbers or credentials.

## 7. R116.10 public source import (local import branch, not yet published)

- Public baseline: `263144ad0dd359bc0048fb0d504a78b6c87becbb` (R116.8 / build 1196).
- Local import branch: `r116.10-public-source` (prepared in R116.10.7.3; not pushed to any remote).
- Reviewed private source range: `c1efcb69aae21eb9757e16f3c4f14cfa2e88161c` → `26741bf72dbd11e0e0e1b636cb4a9fcfe46bedaf` (**99 paths: 47 added, 52 modified, 0 deleted** in the private range). The import covers all 99 reviewed paths on the public baseline without replacing the public tree or importing private Git history. Relative to the public R116.8 baseline, `.github/ISSUE_TEMPLATE/bug.yml` is a new file (the public baseline carries `bug_report.yml`), so the final public diff is **48 A / 51 M / 0 D (99 paths)**; no public file is deleted.
- Signing template: `app/standalone.properties` remains the unchanged public baseline template (versionCode 1196, `SIGNING_STORE=build/local-test.keystore`, `SIGNING_ALIAS=local-test`, placeholder `CHANGE_ME` passwords). The internal R61 research signing configuration is **not** imported.
- Public-only material retained unchanged from the baseline: `LICENSE`, `THIRD-PARTY-NOTICES.md`, `third_party/`, `licenses/`, upstream copyright notices, and the GitHub fork relationship (`FollowVocal/F18droid` fork of `tiann/iDroid`).
- Private feature commits referenced for audit only (not imported as Git objects or private history): F1 `aeef71588f3f4c2f40eecb9aa7cde5335bb6e042`, F2 `47131c74b76d481cfa2becfaae3644a3fc615067`, F3 `f3b0c99f225acf6fe060cf62bae333d07d16595f`, merge `c2ec886c96aa2da864edf9dce03f72d4748b75cf`.
- Licensing: all upstream and third-party license files remain exactly as in the public baseline; no third-party license terms or notices are removed or replaced by this import.
- Public lint normalization: CRLF line endings in `gpu/host/control_wait.hpp` converted to LF, and trailing spaces on blank lines removed in 8 added `app/res/values-b+zh+Hant/*.xml` files (no text or logic changes). `git diff --check` is clean.

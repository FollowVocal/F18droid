# Source and Commit Mapping

## GitHub repository relationship

- Public repository: `FollowVocal/F18droid` — an **official GitHub fork** of
  `tiann/iDroid` (forked-from relationship retained; parent/source `tiann/iDroid`).
- `origin`: `https://github.com/FollowVocal/F18droid.git`
- `upstream`: `https://github.com/tiann/iDroid.git`
- Default branch: `main`.
- Source candidate tag: `v0.1.0-alpha.1`.
- Upstream history and author attribution are retained because this is a real GitHub
  fork. F18droid's public `main` is a sanitized full-tree import commit made as a
  fast-forward child of `tiann/iDroid` `main` at import time
  (`2ab86195aef763ba3857a4fb9de28423821d7c7b`), not a rewrite of upstream history.

## R114 / 378 baseline components

| Component | Commit / snapshot | Where in this repo |
| --- | --- | --- |
| Main F18droid fork | `536f6a3973120edae64c3f062402a5b0a847abb9` (private R114 tag `r114-stable-baseline`), sanitized per `MODIFICATIONS.md` | Repository tree (excluding `third_party/` additions and public docs) |
| metal2vulkan | `9eefd455fcdc93f651edc6c07b11fa54c3a8e7d4` (parent/base `ea3ae5c095719234b213ec521b67e16b5dffc6d5`; 173 files changed) | `third_party/metal2vulkan/` + `gpu/patches/metal2vulkan/` (48 patches) |
| reims-vgpu | Upstream `abc5591f05303feed659d4236edfdef15c03aec7` + `prepare.sh`/`android-as-linux.py` + 28 patches | `third_party/reims-vgpu/` + `gpu/patches/reims-vgpu/` |
| R114 APK (not in repo) | `F18droid-v0.1.0-alpha.1-preview-r114.apk`, SHA-256 `a0db24ea20f8535a151746c27bdb39f744c1ae6304260073707ecfbdf576a065` | Private/closed-alpha archive only; no public APK |

### metal2vulkan patch reconstruction

`gpu/sources.lock` pins upstream metal2vulkan at `ea3ae5c095...`; applying all 48
patches in `gpu/patches/metal2vulkan/` in filename order (`git am`) produces the exact
R114 tree `9eefd455fc...` (verified by tree diff:
`git archive ea3ae5c` + 48 patches vs `git archive 9eefd45`, zero differences excluding
Git metadata and the separately recorded `Cargo.lock`). The actual R114 lockfile is
included at `third_party/metal2vulkan/Cargo.lock`
(SHA-256 `939650c583e0241e098f66cec9c48b0d9a6fc4574f85e2fa1028622937193eab`).

### reims-vgpu patch reconstruction

The snapshot in `third_party/reims-vgpu/` is the patched working tree used for R114
(including its `vendor/` directory and `Cargo.lock`
SHA-256 `e7894f16e379bf7d746cc7b3ce66ccee82789b8d4e87a8e0c2c45dffc146fdbd`). The
same transformation is preserved in `gpu/patches/reims-vgpu/`: run `prepare.sh`
(which runs `android-as-linux.py`) on the pinned upstream commit `abc5591f...`, then
apply the 28 numbered patches in order. `scripts/gpu-sources.sh` implements this
sequence.

## Patch and build-script relation

- `scripts/gpu-sources.sh` reads `gpu/sources.lock`, fetches pinned upstream commits into
  the ignored `work/src/`, runs the prepare step where present, and applies
  `gpu/patches/<name>/*.patch` with `git am -3`.
- For an offline/local build, copy `third_party/metal2vulkan` and
  `third_party/reims-vgpu` into `work/src/` as described in `BUILDING.md`. The patches
  are still included for inspection and reproduction.
- `gpu/sources.lock` also lists optional `libadrenotools` and `mesa` pins for the
  alternate Turnip driver target; neither is part of the R114 APK and neither is
  vendored here.
- `app/preview.properties` retains the R114 internal preview identity; public builds
  should use `app/standalone.properties` with the user's own test key.

## Public history statement

The public repository history contains upstream `tiann/iDroid` commits plus the F18droid
public import commit(s) and tag. It does **not** contain the private repository's six
`r114-recovery` commits (`72ec99d`, `edc5c9d`, `7a1ad4f`, `93b3be4`, `28d8d65`,
`536f6a3`), the private GPU repository's local history, or the legacy signing password
present in the private `app/standalone.properties` history. The public tree corresponds
to the fixed baseline above; it is not claimed that Git commit IDs match the private
baseline.
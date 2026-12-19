# Source and Commit Mapping

## GitHub repository relationship

- Public repository: `FollowVocal/F18droid` — an **official GitHub fork** of
  `tiann/iDroid` (forked-from relationship retained; parent/source `tiann/iDroid`).
- `origin`: `https://github.com/FollowVocal/F18droid.git`
- `upstream`: `https://github.com/tiann/iDroid.git`
- Default branch: `main`.
- Public source tags: `r116.5` (current R116.5 / build 1171 source), and the retained
  earlier `v0.1.0-alpha.1` tag. No `alpha.2` tag and no GitHub Release are created by
  the R116.5 source sync.
- Upstream history and author attribution are retained because this is a real GitHub
  fork. F18droid's public `main` is a sanitized full-tree import on top of
  `tiann/iDroid` history (`2ab86195aef763ba3857a4fb9de28423821d7c7b` at R114 import
  time), plus public source update commits. Private development history is not pushed.

## R116.5 / build 1171 baseline components

| Component | Commit / snapshot | Where in this repo |
| --- | --- | --- |
| Main F18droid fork | Frozen R116.5 baseline commit `dc216dcd974dbd735230870e2a123add5aa3533f` (private tag `r116.5-1171-frozen`), sanitized per `MODIFICATIONS.md` | Repository tree (excluding `third_party/` additions and public-only docs) |
| metal2vulkan | `a1ab39e5df7ee09e358e74072263b3d6b6746bd1` (parent/base upstream `ea3ae5c095719234b213ec521b67e16b5dffc6d5`; patches `0001`–`0052`) | `third_party/metal2vulkan/` + `gpu/patches/metal2vulkan/` (52 patches) |
| reims-vgpu | `f009ca7c57b6ef93f864195126a86a9e7fae84db` (upstream `abc5591f05303feed659d4236edfdef15c03aec7` + prepare + patches `0001`–`0030`; `vendor/qemu` content at submodule `cb715e98d789477d58aaf8c825466f86ceaa88ab`) | `third_party/reims-vgpu/` + `gpu/patches/reims-vgpu/` (prepare + 30 patches) |
| R116.5 APK (not in repo) | Closed-alpha group-test build, retained privately by the owner; no public APK, no Release, no APK in Git | Not included in the public repository |

### What changed since the R114 / 378 public source

- App/display: R116.2 FPS overlay and settings shortcut entry fix, including
  `shortcuts_classic.xml` substitution in `scripts/build-apk.sh`.
- GPU host: #1989 Surface Block release retry in `gpu/host/gpu-host.cpp`.
- metal2vulkan: #2413 threadgroup pointer PHI lowering, #2495 command waiter milestone
  handoff, expanded regression coverage, and shader cache `SEMANTICS_VERSION` 2470
  (new patches `0049`–`0052`).
- reims-vgpu: #2768 metallib wrapper handling without `MDSZ` and #2840 viewport
  transform selector support (new patches `0029`–`0030`).
- The R114 snapshot's worktree-local diagnostic delta is not part of the frozen R116.5
  snapshot and is not included in the R116.5 recipe.

### metal2vulkan patch reconstruction

`gpu/sources.lock` pins upstream metal2vulkan at `ea3ae5c095...`; applying patches
`0001`–`0052` in `gpu/patches/metal2vulkan/` in filename order produces the exact
R116.5 tree `a1ab39e5d...` (verified by source-preparation tree comparison). The
metal2vulkan lockfile is included at `third_party/metal2vulkan/Cargo.lock`
(SHA-256 `d828d97d91108e9599febe59c52b418c92d7fa136c994b7699dd0957e10c1be9`).

### reims-vgpu patch reconstruction

The snapshot in `third_party/reims-vgpu/` is the frozen R116.5 working tree. Its
composition is:

1. upstream commit `abc5591f...`;
2. `gpu/patches/reims-vgpu/prepare.sh` (`android-as-linux.py`);
3. patches `0001`–`0030` in filename order;
4. pinned `Cargo.lock` (SHA-256
   `e7894f16e379bf7d746cc7b3ce66ccee82789b8d4e87a8e0c2c45dffc146fdbd`);
5. vendored content of the `vendor/qemu` submodule at its pinned commit
   `cb715e98d789477d58aaf8c825466f86ceaa88ab` (the submodule gitlink in the upstream
   tree is materialised as files in this public snapshot).

`gpu/r116.5-series.conf` encodes the full patch selection and lockfile copy for
`scripts/gpu-sources.sh`; from a fresh clone it reproduces `third_party/metal2vulkan/`
and `third_party/reims-vgpu/` (excluding Git metadata and the separately materialised
`vendor/qemu` tree) file-for-file.

## Patch and build-script relation

- `scripts/gpu-sources.sh` reads `gpu/sources.lock`, fetches pinned upstream commits into
  the ignored `work/src/`, runs the prepare step where present, and applies the selected
  patches with `git am -3`. `gpu/r116.5-series.conf` selects all 52 metal2vulkan patches
  plus its pinned `Cargo.lock`, and all 30 reims-vgpu patches plus its pinned
  `Cargo.lock`. No worktree-local extra diff is configured for R116.5.
- For an offline/local build, copy `third_party/metal2vulkan` and
  `third_party/reims-vgpu` into `work/src/` as described in `BUILDING.md`. The patches
  are still included for inspection and reproduction.
- `gpu/sources.lock` also lists optional `libadrenotools` and `mesa` pins for the
  alternate Turnip driver target; neither is part of the R116.5 APK and neither is
  vendored here.
- `app/standalone.properties` is the public build identity template (placeholder
  signing values only; versionCode 1171). `app/preview.properties` records the R116.5
  internal preview identity (`org.f18droid.panel.preview`,
  `0.1.0-alpha.1-preview-r116.5b-candidate`) for correspondence with the closed-alpha
  build. Public builds should use `app/standalone.properties` with the user's own test
  key.

## Public history statement

The public repository history contains upstream `tiann/iDroid` commits plus F18droid
public import/update commits and the `v0.1.0-alpha.1` and `r116.5` tags. It does **not**
contain the private R114/R116 development history, private GPU working branches, internal
reports, private signing configuration or the legacy signing password found in private
history. The public tree corresponds to the fixed R116.5 / build 1171 baseline above; it
is not claimed that public Git commit IDs match the private baseline.
# Public Source Modifications Relative to the Private R116.5 Baseline

This public repository is derived from the accepted public R114 / 378 source tree and
synchronised to the frozen **R116.5 / build 1171** source baseline. It is an independent
public source tree; it is **not** a push of the private R114/R116 Git history.

## Fixed baseline correspondence

| Component | R116.5 baseline | Public repository |
| --- | --- | --- |
| F18droid main fork | `dc216dcd974dbd735230870e2a123add5aa3533f` (private tag `r116.5-1171-frozen`) | Sanitized tree committed on top of the public R114 import and earlier upstream `tiann/iDroid` history; public source tag `r116.5` |
| metal2vulkan | `a1ab39e5df7ee09e358e74072263b3d6b6746bd1`, based on upstream `ea3ae5c095719234b213ec521b67e16b5dffc6d5` | `third_party/metal2vulkan/` snapshot; 52-patch series `gpu/patches/metal2vulkan/` that reconstructs the same tree; pinned `Cargo.lock` included |
| reims-vgpu | `f009ca7c57b6ef93f864195126a86a9e7fae84db`, upstream `abc5591f05303feed659d4236edfdef15c03aec7` + prepare + patches `0001`–`0030` | `third_party/reims-vgpu/` snapshot; patch series preserved in `gpu/patches/reims-vgpu/`; vendored `vendor/qemu` content at submodule commit `cb715e98` |
| R90/376, R113/377, R114/378, R116.5 APK archives | Retained locally by the owner | Not included in the public repository; no APK or release asset is published |

## Public source changes preserved from the R114 import

1. **History and privacy sanitization**
   - The private development history is **not** pushed. Private commits that contained
     legacy signing password values in `app/standalone.properties` are not part of the
     public history.
   - `app/standalone.properties` contains `CHANGE_ME` placeholders only, no real
     keystore password, and uses `@mipmap/ic_launcher_anime` for `APP_ICON`. Its public
     identity defaults are `org.f18droid.panel`, `VERSION_CODE=1171`,
     `VERSION_NAME=0.1.0-alpha.1` with a local-test signing placeholder.
     `app/preview.properties` documents the R116.5 internal preview identity
     (`org.f18droid.panel.preview`, `0.1.0-alpha.1-preview-r116.5b-candidate`) for
     correspondence only and contains no signing secret.
   - No keystore, `.jks`, `.p12`, token, device serial, personal absolute path or private
     log is included.
   - `BUILD.md` points to `BUILDING.md`; the old internal signing instructions remain
     under `docs/history/BUILD-pre-r114.md` for historical context only.

2. **Third-party graphics minimization (iDroid logo)**
   - Added `assets/f18droid-installer-logo.svg` (F18droid-owned vector).
   - `scripts/build-installer.sh` copies this vector instead of reading
     `site/idroid-logo.svg` for `Install.app` icon layers.
   - `guest/share/icon.json` layer names use `F18droid` / `F18droid details`.
   - Upstream `site/` website source, `assets/idroid-logo.svg`, `assets/idroid-boot.svg`
     and `tools/gen_logo.py` remain as upstream reference/attribution only; automatic
     Pages deployment and all root GitHub Actions workflows are absent.

3. **Repository/Actions hygiene**
   - Root `.github/workflows/` remains removed. No automatic APK build, release, Pages
     deploy or credential-using workflow can be triggered by pushing `main` or a tag.
   - Upstream `.github/prompts`, `.github/scripts`, `.github/FUNDING.yml` remain removed.
   - `.github/ISSUE_TEMPLATE/` contains F18droid-specific bug/feature templates and PR
     template, updated for R116.5.

4. **Public documentation and license materials**
   - Updated `README.md`, `README.zh-CN.md`, `BUILDING.md`, `CHANGELOG.md`,
     `SOURCE-MAPPING.md`, `KNOWN-ISSUES.md`, `CONTRIBUTING.md`, `SUPPORT.md`,
     `MODIFICATIONS.md`, `docs/F18DROID-ARCHITECTURE.md`,
     `docs/GPU-SUPPORT-MATRIX.md`, `docs/BUG-REPORT-TEMPLATE.md`,
     `docs/THIRD-PARTY-RIGHTS.md`, `THIRD-PARTY-NOTICES.md` and license inventories for
     R116.5 / build 1171.
   - Preserved upstream copies under `docs/upstream/` and pre-R114 F18droid history
     notes under `docs/history/`.

5. **R116.5 source synchronization**
   - Synchronised the app/kernel/GPU host tree to the frozen R116.5 commit
     `dc216dcd`: FPS overlay, settings shortcut entry fix, #1989 Surface Block release
     retry, #2413 threadgroup pointer PHI, #2495 command waiter, #2768 metallib wrapper,
     #2840 viewport transform selector and shader cache semantics 2470 (through the GPU
     source snapshots and patch series below).
   - Updated `third_party/metal2vulkan/` and added patches `0049`–`0052`; updated
     `third_party/reims-vgpu/` and added patches `0029`–`0030`.
   - The R116.5 reims-vgpu snapshot applies the complete series `0001`–`0030`; the
     R114-only worktree-local diagnostic delta was removed from the public tree.
   - Replaced `gpu/r114-series.conf` with `gpu/r116.5-series.conf` and updated
     `scripts/gpu-sources.sh` to select the exact R116.5 patch lists and pinned lockfiles.

6. **Unchanged boundaries**
   - No public APK, GitHub Release or `alpha.2` tag is created. The group-test APK is
     retained privately and is not an asset of this repository.
   - Historical R116.1 wallpaper/splash experiments, historical Swap Pace / Deferred
     Release experiments, the 1169 First-Alpha experimental implementation and unmerged
     GPU experimental patches are not included.
   - Upstream copyright, attribution, GPL/LGPL license texts and trademark notices are
     retained; no third-party proprietary firmware, Apple system image or Guest user data
     is included.
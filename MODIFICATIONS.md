# Public Source Modifications Relative to R114 / 378

This public repository is derived from the accepted R114 / 378 stable baseline and the
R115-FINAL sanitized corresponding-source snapshot. It is an independent public source
import; it is **not** a push of the private R114 Git history.

## Fixed baseline correspondence

| Component | R114 baseline | Public repository |
| --- | --- | --- |
| F18droid main fork | `536f6a3973120edae64c3f062402a5b0a847abb9` (tag `r114-stable-baseline`) | Sanitized full tree committed on top of `tiann/iDroid` `main` (`2ab86195aef763ba3857a4fb9de28423821d7c7b` at import time) as the public import commit; tag `v0.1.0-alpha.1` |
| metal2vulkan | `9eefd455fcdc93f651edc6c07b11fa54c3a8e7d4`, based on upstream `ea3ae5c095719234b213ec521b67e16b5dffc6d5` | `third_party/metal2vulkan/` snapshot; 48-patch series `gpu/patches/metal2vulkan/` that reconstructs the same tree; `Cargo.lock` included |
| reims-vgpu | upstream `abc5591f05303feed659d4236edfdef15c03aec7` + `gpu/patches/reims-vgpu/` (snapshot = prepare + 0001–0023 + 0028 + 5-file diag delta; 0024–0027 retained but not applied) | `third_party/reims-vgpu/` exact R114 snapshot; patch series preserved in `gpu/patches/reims-vgpu/`; diagnostic delta in `gpu/patches/reims-vgpu-r114-diag.diff` |
| R90/376, R113/377, R114/378 private archives | Retained locally by the owner | Not included in the public repository; R90/R113/R114 binaries and private archives remain unchanged locally |

## Changes made for the public source import

1. **History and privacy sanitization**
   - The private R114 history is **not** pushed. In particular, commits `93b3be4`,
     `28d8d65` and `536f6a3` in the private repository contained legacy values for
     `SIGNING_STORE_PASS` / `SIGNING_KEY_PASS` in `app/standalone.properties`; those
     objects are not part of the public history.
   - `app/standalone.properties` contains `CHANGE_ME` placeholders only, no real
     keystore password, and uses `@mipmap/ic_launcher_anime` for `APP_ICON`.
   - `app/standalone.properties` identity defaults were updated to the public alpha
     identity (`VERSION_CODE=378`, `VERSION_NAME=0.1.0-alpha.1`, local-test signing
     placeholder path). `app/preview.properties` is unchanged from R114 and documents the
     internal preview identity for correspondence only.
   - No keystore, `.jks`, `.p12`, token, device serial, personal absolute path or private
     log is included.
   - `BUILD.md` was rewritten to point to `BUILDING.md`; its old internal R61 signing
     instructions were moved to `docs/history/BUILD-pre-r114.md`.

2. **Third-party graphics minimization (iDroid logo)**
   - Added `assets/f18droid-installer-logo.svg` (F18droid-owned vector).
   - `scripts/build-installer.sh` now copies this vector instead of reading
     `site/idroid-logo.svg` for `Install.app` icon layers.
   - `guest/share/icon.json` layer names changed from upstream names to `F18droid` /
     `F18droid details`. Guest installer runtime behaviour is unchanged.
   - Upstream `site/` website source, `assets/idroid-logo.svg`, `assets/idroid-boot.svg`
     and `tools/gen_logo.py` remain as upstream reference/attribution only; automatic
     Pages deployment and all root GitHub Actions workflows were removed so they are not
     published or used for F18droid branding.

3. **Repository/Actions hygiene**
   - Removed root `.github/workflows/` (APK build/release, GHCR Docker publish, issue/pr
     OpenAI triage, Pages deploy, upstream test workflows). No automatic APK build or
     release can be triggered by pushing `main` or tag `v0.1.0-alpha.1`.
   - Removed upstream `.github/prompts`, `.github/scripts`, `.github/FUNDING.yml`.
   - Replaced `.github/ISSUE_TEMPLATE/` with F18droid-specific bug/feature templates and
     safe contact links; added PR template.

4. **Public documentation and license materials added/updated**
   - Added `README.md`, `README.zh-CN.md`, `BUILDING.md`, `SOURCE-MAPPING.md`,
     `MODIFICATIONS.md`, `.env.example`, `docs/F18DROID-ARCHITECTURE.md`,
     `docs/THIRD-PARTY-RIGHTS.md`, `docs/BUG-REPORT-TEMPLATE.md`,
     `licenses/README.md`, `licenses/RUST-CRATES.md`, `licenses/GO-NOTICES.txt`.
   - Rewrote root `KNOWN-ISSUES.md`, `CONTRIBUTING.md`, `SUPPORT.md`,
     `THIRD-PARTY-NOTICES.md`, `CHANGELOG.md` for the public alpha.
   - Preserved upstream copies under `docs/upstream/` and pre-R114 F18droid history
     notes under `docs/history/`.

5. **GPU source completeness**
   - Added complete `third_party/metal2vulkan/` and `third_party/reims-vgpu/` source
     snapshots, and `third_party/metal2vulkan/Cargo.lock` (ignored by upstream
     `.gitignore`, recorded here for the R114 dependency resolution).
   - Existing `gpu/patches/metal2vulkan/` (48 patches), `gpu/patches/reims-vgpu/`
     (prepare helper + 28 numbered patches), `gpu/sources.lock`, and build scripts
     retained. Added `gpu/patches/reims-vgpu-r114-diag.diff` to capture the five-file
     worktree-local diagnostic delta found in the exact R114 reims snapshot; verification
     showed R114 applied 0001–0023 + 0028 + that delta, while 0024–0027 were not applied
     in the snapshot (see `SOURCE-MAPPING.md`).
   - R115.1 build-consistency fix: added `gpu/r114-series.conf` and updated
     `scripts/gpu-sources.sh` so the default R114 preparation path selects the exact
     R114 patch lists, applies `gpu/patches/reims-vgpu-r114-diag.diff`, and copies the
     pinned `third_party/metal2vulkan/Cargo.lock`; historical experiment patches
     `0024`–`0027` remain in `gpu/patches/reims-vgpu/` but are not applied by default.
     Updated related documentation only; no GPU runtime logic was changed.

6. **Unchanged runtime baseline**
   - No changes were made to GPU translator/host logic, kernel code, swap synchronization,
     initialization, authentication/security/network policy, or the R114 APK.
   - All 6 AI anime-style PNG assets, F18droid name, UI theme and app identity are
     retained.
   - No APK was rebuilt, modified, published or attached; no Release was created.
# Third-Party Rights Review — F18droid v0.1.0 Alpha 1 Public Source

> Historical file-level review for the R116.8 public-source snapshot. For F18droid 0.4.0
> packaging, the default GPU build includes Mesa Turnip (MIT); build-time Turnip notices
> are generated into the APK. See [THIRD-PARTY-NOTICES.md](../THIRD-PARTY-NOTICES.md).

This document records the file-level review for the public source release, reusing the
R115-FINAL and R116.5 public-source audits and applying the owner's clarifications for
R116.8. It distinguishes **copyright
licensing**, **trademark/graphics rights**, and **line items requiring legal review**. It
does not provide a legal opinion and does not invent authorization conclusions.

## Summary decisions

| Item | Source publication blockers? | Binary (APK) distribution blockers? | Disposition |
| --- | --- | --- | --- |
| AI anime icons/boot artwork (6 PNG) | No blocking third-party artist license identified; owner states AI-generated; tool/terms documentation open | Owner should retain/confirm generation tool terms and input provenance before external binary release | Retain assets; document; ask owner for tool/terms if needed |
| Upstream iDroid logo/picture | No, after minimal installer-path replacement and non-use as F18droid branding | Rebuild any distributed APK from public source and verify the F18droid installer icon path | Applied installer vector replacement; upstream web assets retained only as reference, not deployed |
| Historical activation/compatibility code | No direct GPL copyright blocker identified; source is upstream-public GPL code | Yes / unresolved: separate Apple terms and anti-circumvention/legal review required | Retain unchanged; no deletion or security/auth changes; owner/legal review before binary release |
| Apple firmware/system images | No — none included | N/A | Excluded |
| Rust/Go third-party components | No — pinning and notices provided | No — include required notices/source offer for distributed binaries | Notices and lockfiles included |

---

## 1. AI-generated anime assets

**Files (6 PNGs):**

- `app/res/mipmap-mdpi/ic_launcher_anime.png`
- `app/res/mipmap-hdpi/ic_launcher_anime.png`
- `app/res/mipmap-xhdpi/ic_launcher_anime.png`
- `app/res/mipmap-xxhdpi/ic_launcher_anime.png`
- `app/res/mipmap-xxxhdpi/ic_launcher_anime.png`
- `app/res/drawable-nodpi/boot_anime.png`

**Origin / evidence:** The owner stated these anime-style icons and boot image are
AI-generated F18droid assets; they are referenced by `app/AndroidManifest.xml`
(`@mipmap/ic_launcher_anime`) and the F18droid boot path. Upstream iDroid's
`TRADEMARKS.md` reserves the upstream robot/apple picture, not these anime assets. No
third-party artist license file or third-party input artwork is present in the repository.

**Open documentation item (not a deletion trigger):** the repository does not record the
generation tool name, tool terms, prompts/process, or confirmation that no third-party
reference image was supplied. The owner should provide/retain: (a) tool/provider name and
terms link, (b) confirmation no third-party input artwork was used, (c) generation date or
project record if available. Until then, do not claim a legal "no copyright" conclusion;
retain the assets as instructed and avoid asserting exclusivity.

**Minimal handling:** keep the 6 assets unchanged (required by owner instruction); record
the above confirmation in internal release records. No source-publication block.

---

## 2. Upstream iDroid Logo / reserved picture

**Upstream terms evidence — `TRADEMARKS.md` (retained in this repo):**

- The GPL is a copyright license and grants no rights under trademark law to the name
  "iDroid" or the project's picture (GPL §7(e) additional term).
- The reserved picture is the Android robot with an apple on its belly: app launcher icon,
  boot picture/animation, and website logo (`tools/gen_logo.py` and what it writes,
  `app/src/dev/idroid/panel/BootAnimation.java`).
- "What you may not do": put the name or picture on a changed version/fork/repackaged app;
  publish a changed version under `dev.idroid.panel`.
- The robot on its own is Google's under CC BY 3.0; the combined picture as project sign
  is reserved.

**File inventory:**

| File/path | Role | Evidence/status |
| --- | --- | --- |
| `TRADEMARKS.md` | Upstream terms | Retained verbatim |
| `site/idroid-logo.svg` | Upstream website logo (same source as `assets/idroid-logo.svg`) | **No longer used by installer**; retained in upstream `site/` reference only |
| `assets/idroid-logo.svg`, `assets/idroid-boot.svg` | Generated upstream web assets (`tools/gen_logo.py`) | Retained as upstream reference; not used by Android app build or F18droid branding |
| `site/index.html`, `site/phone.js` | Upstream website pages referencing those SVGs | Retained unmodified; no Pages workflow/deployment in this repo |
| `tools/gen_logo.py` | Upstream generator for reserved picture | Retained as upstream code reference; not invoked by F18droid build |
| `scripts/build-installer.sh` | Previously read `site/idroid-logo.svg` for guest `Install.app` icon | **Changed** to `cp assets/f18droid-installer-logo.svg "$O/Logo.svg"` |
| `guest/share/icon.json` | Icon layers for `Install.app` | **Changed** layer names to `F18droid details` / `F18droid` |
| `assets/f18droid-installer-logo.svg` | New F18droid-owned installer vector | Created from scratch (F18droid "F18" mark, teal circle); no upstream robot/apple paths |
| `app/res/drawable/ic_launcher_foreground.xml` + `mipmap-anydpi-v26/ic_launcher.xml` | Classic F18 vector launcher icon | F18 "F18" mark, not upstream iDroid robot; verified no iDroid/Apple art |
| `app/res/mipmap-*/ic_launcher_anime.png` | Default app icon | AI anime assets per owner statement (section 1), not upstream picture |

**Blocking assessment:** Upstream iDroid graphics do contain a separate trademark/picture
restriction. The minimal public-source fix is applied: the guest installer build path no
longer consumes the reserved picture and produces a F18droid-specific icon; the app uses
the F18droid icon assets; the upstream website source/assets are not deployed or presented
as F18droid branding. No Guest installer functionality or runtime mechanism was removed.

**Binary note:** the closed-alpha R116.5 APK was built for private group testing and is
not published in this repository. Before distributing any public APK, rebuild the guest
installer from the public source (with owner approval) or otherwise verify that the
installer icon path uses the F18droid-owned vector; do not treat a private test APK as
cleared for public distribution.

---

## 3. Historical activation / compatibility code

**Files identified in the inherited tree (present in R116.8):**

- `tools/fwprep/registry.go` lines ~218–233: device-tree fuse/MobileGestalt values
  including `certificate-production-status`, `effective-production-status-*`; comment says
  firmware skips activation (`mobileactivationd "hactivates"`).
- `tools/fwprep/registry_test.go` lines ~211+: test named
  `TestFuseStateIsThePhonesAlone` covering the fuse state.
- `tools/fwprep/launchd.go` lines ~20–31: note that `mobileactivationd` etc. are
  intentionally not in the disabled launchd list.
- `kernel/net_policy.h` lines ~18–25 and ~60+: network policy boundary text stating Apple
  activation/authentication/cloud domains remain prohibited and no security/trust
  semantics are changed.
- `app/res/raw/service_registry_r95.json`: service registry data referencing system
  daemons; and docs/tests with related notes (`docs/upstream/architecture-iDroid.md`, `CONTRIBUTING.md`).

No standalone `hacktivation`/`activation` patch file or secret credential was found.

**Source and license evidence:**

- These files are part of the main F18droid tree (GPL-3.0-or-later), originating from the
  upstream `tiann/iDroid` repository; the GitHub fork's upstream history retains that
  provenance. Upstream current `tiann/iDroid` `main` `tools/fwprep/registry.go` also
  contains the `mobileactivationd "hactivates"` comment and
  `effective-production-status-ap` values, confirming the code is not a hidden private
  activation patch introduced by this fork.
- GPL-3.0-or-later grants copyright (and patent) permissions in the inherited code and
  requires corresponding source/notices; it does **not** grant rights under trademark law,
  Apple's software license/EULA, anti-circumvention law, or third-party service terms.
- The repository's `kernel/net_policy.h` itself documents that Apple activation/
  authentication/cloud endpoints remain prohibited by the compatibility boundary.

**Assessment (requires professional legal judgment for binary distribution):**

- **Source publication:** no separate copyright or license term was found that would block
  distributing this GPL source in the public source repository; it is upstream-public GPL
  code and no signature/credential/private bypass patch is included. This is a source
  licensing assessment, not legal clearance of the behaviour.
- **APK/binary distribution:** whether shipping a build that relies on these device-tree
  fuse settings touches Apple activation/anti-circumvention or other legal restrictions
  requires qualified legal review; an open-source license and the owner's risk acceptance
  do not resolve it. Do not claim legal clearance.
- **Minimal handling:** retain the code unchanged as required by the owner (do not delete
  features or alter authentication/security/trust/network boundaries without separate
  approval). For binary distribution, obtain owner/legal sign-off; if counsel identifies
  a concrete restriction, the minimal technical option would be a build-time/profile
  configuration review rather than silent code deletion, subject to owner approval and
  compatibility testing. Keep source and binary release decisions separate.

---

## 4. Other components and notices

- **metal2vulkan**: GPL-2.0-or-later OR LGPL-3.0-or-later; full R116.8 source snapshot
  `third_party/metal2vulkan/` (`853d7dab1`), patch series
  `gpu/patches/metal2vulkan/` (58 patches on upstream `ea3ae5c`), pinned
  `Cargo.lock`; license texts `licenses/metal2vulkan/` and upstream LICENSE files.
- **reims-vgpu**: GPL-2.0-or-later OR LGPL-3.0-or-later; exact R116.8 source snapshot
  `third_party/reims-vgpu/` (`06040cfa5`), prepare/patches
  `gpu/patches/reims-vgpu/` (prepare + 42 patches on upstream `abc5591f`), pinned
  `Cargo.lock`; license texts `licenses/reims-vgpu/` and
  `third_party/reims-vgpu/LICENSES/`; `vendor/qemu` remains at pinned submodule content
  `cb715e98`.
- **libadrenotools**: BSD-2-Clause; full source snapshot `third_party/libadrenotools/`
  (`8fae8ce25`), license `licenses/libadrenotools/LICENSE` (BSD-2-Clause text; copyright
  and license retained). Used by the R116.8 Vulkan Adapter loader/hook components.
- **linkernsbypass**: BSD-2-Clause; source is the materialized submodule under
  `third_party/libadrenotools/lib/linkernsbypass/` (`aa3975893`), license
  `licenses/linkernsbypass/LICENSE` (BSD-2-Clause text; copyright and license retained).
  No empty submodule is left in the public source tree.
- **Go standard library/modules**: license notices in `licenses/GO-NOTICES.txt`
  (captured from a prior R116.5 build; Go module pins unchanged since R114; R116.8
  source sync did not change Go modules); versions pinned in `tools/fwprep/go.mod` /
  `go.sum`.
- **Rust crates**: versions pinned in the two R116.8 `Cargo.lock` files; SPDX inventory
  updated in `licenses/RUST-CRATES.md` (metal2vulkan lock refresh: `cc` 1.15.0,
  `libc` 0.2.192, `smallvec` 1.16.7; reims-vgpu lock unchanged); crate license texts
  accompany the unmodified crates fetched by `cargo fetch`. No vendored Rust crate
  source is claimed; only lockfiles and the project's own Rust workspace sources are
  included.
- **Mesa / Turnip / PanVK**: for 0.4.0, Mesa Turnip (MIT) is included in the default GPU
  build and its notices are generated at build time. Mesa source is not vendored in
  `third_party/`; an optional `mesa` pin and patches live under `gpu/patches/mesa/`.
  PanVK is not officially integrated. This replaces the R116.8 note that no Turnip library
  was packaged.
- **Apple/Google/upstream trademarks**: no affiliation/endorsement; `LICENSE`,
  `TRADEMARKS.md` and `licenses/TRADEMARKS.md` retained. No Apple firmware, IPSW or
  system image is included.

## 5. GO / NO-GO for each distribution

- **Public source repository (R116.8 sync):** GO — privacy/sanitization check passes
  for the public source copy; GPL/LGPL/BSD license notices and complete corresponding
  source snapshots/patches (including materialized libadrenotools/linkernsbypass) are
  included; iDroid installer graphic path is minimized; no firmware, secrets, device
  serials, private emails or local absolute paths are included.
- **Public APK/release:** NO-GO at this time — no public APK is released or uploaded;
  activation-code legal review and the AI-tool terms record remain open; owner
  authorization is required for any future binary distribution. The internally built
  1196 APK is not part of this source sync and must not be uploaded to GitHub.
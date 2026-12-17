# Third-Party Rights Review — F18droid v0.1.0 Alpha 1 Public Source

This document records the file-level review for the public source release, reusing the
R115-FINAL audit and applying the owner's clarifications. It distinguishes **copyright
licensing**, **trademark/graphics rights**, and **line items requiring legal review**. It
does not provide a legal opinion and does not invent authorization conclusions.

## Summary decisions

| Item | Source publication blockers? | Binary (APK) distribution blockers? | Disposition |
| --- | --- | --- | --- |
| AI anime icons/boot artwork (6 PNG) | No blocking third-party artist license identified; owner states AI-generated; tool/terms documentation open | Owner should retain/confirm generation tool terms and input provenance before external binary release | Retain assets; document; ask owner for tool/terms if needed |
| Upstream iDroid logo/picture | No, after minimal installer-path replacement and non-use as F18droid branding | Existing R114 APK still embeds old installer icon; rebuild required before APK distribution | Applied installer vector replacement; upstream web assets retained only as reference, not deployed |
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

**Binary note:** the already-built R114 preview APK was built before this resource change
and may still contain the earlier installer icon; since this repository publishes no APK,
this does not block source publication. Before distributing any APK, rebuild the guest
installer from the public source (with owner approval) or otherwise replace that icon;
do not treat the old R114 APK as cleared for public distribution.

---

## 3. Historical activation / compatibility code

**Files identified in the R114 tree (inherited from upstream):**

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
  daemons; and docs/tests with related notes (`docs/architecture.md`, `CONTRIBUTING.md`).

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

- **metal2vulkan**: GPL-2.0-or-later OR LGPL-3.0-or-later; full source snapshot
  `third_party/metal2vulkan/`, patch series `gpu/patches/metal2vulkan/`, license texts
  `licenses/metal2vulkan/`.
- **reims-vgpu**: GPL-2.0-or-later OR LGPL-3.0-or-later; exact R114 source snapshot
  `third_party/reims-vgpu/`, prepare/patches `gpu/patches/reims-vgpu/` and diagnostic delta `gpu/patches/reims-vgpu-r114-diag.diff`, license texts
  `licenses/reims-vgpu/` and `third_party/reims-vgpu/LICENSES/`.
- **Go standard library/modules**: license notices from the R114 APK build are in
  `licenses/GO-NOTICES.txt`; versions pinned in `tools/fwprep/go.mod` / `go.sum`.
- **Rust crates**: versions pinned in the two `Cargo.lock` files; SPDX inventory in
  `licenses/RUST-CRATES.md`; crate license texts accompany the unmodified crates fetched
  by `cargo fetch`. No vendored Rust crate source is claimed; only lockfiles and the
  project's own Rust workspace sources are included.
- **libadrenotools / Mesa**: optional pins in `gpu/sources.lock`; not included in R114
  APK and not vendored; if distributed later, include their source/license texts.
- **Apple/Google/upstream trademarks**: no affiliation/endorsement; `LICENSE` and
  `TRADEMARKS.md` retained.

## 5. GO / NO-GO for each distribution

- **Public source repository:** GO — privacy/sanitization check passes for the public
  copy; license notices and corresponding source snapshots/patches are included; iDroid
  installer graphic path is minimized; no firmware/secrets included.
- **Public APK/release:** NO-GO at this time — no APK is released, the R114 binary was not
  rebuilt with the installer icon fix, and activation-code legal review plus AI-tool
  terms record remain open; owner authorization is required for any future binary
  distribution.
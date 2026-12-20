# Third-Party Notices and License Boundaries

F18droid is licensed under **GPL-3.0-or-later**. This file summarizes third-party
components included in or used by the public F18droid source repository. Full texts are
in [`licenses/`](licenses/) and within each vendored component directory under
[`third_party/`](third_party/). For the file-level rights review, see
[`docs/THIRD-PARTY-RIGHTS.md`](docs/THIRD-PARTY-RIGHTS.md).

## Vendored / corresponding-source components in this repository

| Component | Pinned version / commit | License | Source location / license texts |
| --- | --- | --- | --- |
| metal2vulkan | `853d7dab1b78bffba849ef90505c9a50302b5655` (upstream `ea3ae5c` + patches `0001`–`0058`) | GPL-2.0-or-later OR LGPL-3.0-or-later | `third_party/metal2vulkan/`; `licenses/metal2vulkan/`; `gpu/patches/metal2vulkan/` |
| reims-vgpu | `06040cfa599aa34bf4e8966acaedb15969c3dcee` (upstream `abc5591f` + prepare + patches `0001`–`0042`) | GPL-2.0-or-later OR LGPL-3.0-or-later (with bundled-component license texts) | `third_party/reims-vgpu/`; `licenses/reims-vgpu/`; `gpu/patches/reims-vgpu/` |
| libadrenotools | `8fae8ce254dfc1344527e05301e43f37dea2df80` | BSD-2-Clause | `third_party/libadrenotools/`; `licenses/libadrenotools/LICENSE` |
| linkernsbypass | `aa3975893d83ef1bc84c321ec60c65fbf1287887` (libadrenotools submodule) | BSD-2-Clause | `third_party/libadrenotools/lib/linkernsbypass/`; `licenses/linkernsbypass/LICENSE` |
| reims-vgpu `vendor/qemu` | `cb715e98d789477d58aaf8c825466f86ceaa88ab` | Upstream notices retained under `vendor/qemu/` | `third_party/reims-vgpu/vendor/qemu/` |

Notes:

- `libadrenotools` and `linkernsbypass` are BSD-2-Clause components; their copyright
  notices and license conditions are preserved in the vendored source and `licenses/`.
  They are used by the R116.8 Vulkan Adapter loader/hooks (`libidroid_vulkan.so` and
  related hook libraries).
- `metal2vulkan` and `reims-vgpu` are dual-licensed GPL-2.0-or-later OR LGPL-3.0-or-later
  at the recipient's choice. Their original copyright/license files remain in place.
- Rust crate dependencies are not vendored; versions are pinned by the two `Cargo.lock`
  files and license expressions are recorded in `licenses/RUST-CRATES.md`. Full crate
  sources/texts are obtained from crates.io via `cargo fetch`.
- Go standard library/module notices are captured in `licenses/GO-NOTICES.txt` and
  `licenses/GO-NOTICES-from-APK.txt`; Go module pins are unchanged from R114.
- `licenses/TRADEMARKS.md` and root `TRADEMARKS.md` describe upstream iDroid trademark
  and picture terms retained for attribution.

## Not bundled / external components

- **Mesa Turnip / PanVK:** Mesa Turnip is MIT-licensed; Mesa is not vendored in
  `third_party/` (an optional `mesa` pin and `gpu/patches/mesa/` recipe exist for
  experiments). PanVK is not officially integrated in the R116.8 candidate, and no
  Turnip/PanVK library is packaged in the R116.8 candidate APK.
- **Android NDK / SDK, JDK, Rust toolchain, Go toolchain:** supplied by the builder under
  their own licenses; not redistributed by this repository.
- **Apple firmware, IPSW, iOS system images and Apple binaries:** not included and not
  redistributed. `tools/fwprep` operates on user-supplied firmware.

## Release / APK notice boundary

The R116.8 candidate APK is not uploaded to this repository or GitHub Releases. Any APK
built from this source must retain the GPL/LGPL/BSD notices and corresponding-source
availability required by the applicable licenses. Historical local absolute paths found
in an internally built APK are not present in this public source snapshot; do not upload
APK binaries or signing assets to GitHub.

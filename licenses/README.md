# License Materials

This directory preserves the license texts and notices for the public F18droid source
repository.

| File/directory | Contents |
| --- | --- |
| `LICENSE` | GPL-3.0-or-later text for F18droid (copy of root `LICENSE`) |
| `TRADEMARKS.md` | Upstream iDroid trademark/picture terms (retained) |
| `THIRD-PARTY-NOTICES.md` | Summary of third-party components and rights notes |
| `GO-NOTICES.txt` (and `GO-NOTICES-from-APK.txt`) | Go standard library/module notices captured from the APK build (`assets/NOTICES.txt`); Go module pins are unchanged since R114 |
| `RUST-CRATES.md` | SPDX license inventory for crates pinned in the two `Cargo.lock` files |
| `metal2vulkan/` | License texts for metal2vulkan (GPL-2.0-or-later OR LGPL-3.0-or-later) |
| `reims-vgpu/` | License texts for reims-vgpu (including GPL/LGPL texts) |
| `libadrenotools/` | BSD-2-Clause license text for libadrenotools |
| `linkernsbypass/` | BSD-2-Clause license text for linkernsbypass (bundled submodule of libadrenotools) |
| Mesa / Turnip | MIT-licensed; not vendored here. The default 0.4.0 GPU build compiles Turnip and embeds generated Mesa/Turnip notices into the APK; build recipe in `scripts/build-gpu.sh` |

Upstream component license files are also kept inside `third_party/metal2vulkan/`,
`third_party/reims-vgpu/`, `third_party/libadrenotools/` and
`third_party/libadrenotools/lib/linkernsbypass/`. Full texts for Rust crate dependencies
are supplied by the unmodified crate sources fetched with `cargo fetch` under their own
licenses; the lockfiles pin versions and `RUST-CRATES.md` records the SPDX expressions.

See `../docs/THIRD-PARTY-RIGHTS.md` for the file-level rights review and open
legal/documentation items.

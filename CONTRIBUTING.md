# Contributing to F18droid

F18droid is an early alpha fork based on `tiann/iDroid`. Contributions are welcome, but
please respect the license, upstream attribution and the security/privacy rules below.

## Ground rules

1. **License:** F18droid is GPL-3.0-or-later; `metal2vulkan` and `reims-vgpu` are
   GPL-2.0-or-later OR LGPL-3.0-or-later at the recipient's choice. Keep upstream
   copyright, license and attribution notices intact. Do not add restrictions that
   conflict with GPL/LGPL rights.
2. **No secrets:** never commit keystores, signing passwords, tokens, API keys, local
   absolute paths, device serials, private logs, or Apple proprietary firmware/system
   images. `app/standalone.properties` must keep placeholder values (`CHANGE_ME`).
3. **No automatic upstream overwrite:** `origin` is the F18droid fork and `upstream` is
   `tiann/iDroid`. Do not merge or force-push upstream over accepted F18droid changes.
4. **No APK releases here:** this repository is source-only for the public alpha. Do not
   add APK files, release workflows that publish APKs, or automatic deployment workflows.
5. **Scope changes carefully:** GPU, kernel, swap synchronization, initialization and
   authentication/security/network boundaries require explicit owner review. Do not
   silently delete compatibility features or change signing/security behaviour in a
   documentation or packaging pull request.
6. **Respect trademarks:** do not present F18droid as official iDroid or use upstream
   iDroid reserved pictures as F18droid branding. See `TRADEMARKS.md`.

## Branch policy

- `main`: aligned with an owner-accepted source baseline (currently R116.5 / build 1171,
  public source tag `r116.5`). No direct unreviewed force-pushes.
- `dev` or feature branches (`feature/<short-name>`): normal development.
- `experiment/<short-name>`: experimental patches, including GPU experiments that are not
  part of the stable baseline.
- Do not enable GitHub Actions that require private credentials or automatically publish
  binaries/releases. Keep any future CI read-only and manually authorised.

## Development workflow

1. Fork or branch from `dev` (or `main` for a small documentation fix).
2. Keep changes focused; include a clear description, affected components and test
   evidence (device, Android version, GPU/driver, steps, logs if safe to share).
3. If you change GPU sources, update the corresponding patch series under `gpu/patches/`
   and keep `third_party/` snapshots and `SOURCE-MAPPING.md` consistent.
4. If you change dependency versions, update the lockfiles and license inventories
   (`licenses/RUST-CRATES.md`, `licenses/GO-NOTICES.txt`) as appropriate.
5. Run host tests or static checks relevant to your change; report what could not be run.
6. Sign off that you have the right to contribute the change under the project licenses
   and that no confidential material is included.

## Reporting bugs

Use the GitHub issue templates under `.github/ISSUE_TEMPLATE/`. Include:

- F18droid version / baseline (for this source, R116.5 / build 1171, `v0.1.0-alpha.1`, tag `r116.5`);
- device model, SoC/GPU, Android version and Vulkan driver version if known;
- exact reproduction steps and observed/expected behaviour;
- install/upgrade path (fresh or in-place from a named build), whether GPU rendering was
  enabled or CPU fallback occurred, and any relevant R116.5 GPU change if known;
- redacted logs only — remove personal paths, serial numbers, account identifiers and
  private data before posting.

Security-sensitive issues should be reported privately through GitHub's repository
security advisory feature where available; do not attach signing keys or personal data.

## Upstream

F18droid development follows the upstream `tiann/iDroid` architecture and retains its
license and notices. Upstream documentation copies under `docs/upstream/` are kept for
attribution and historical reference; if they conflict with this file or
`docs/THIRD-PARTY-RIGHTS.md`, the F18droid public-release rules and the applicable
licenses prevail.
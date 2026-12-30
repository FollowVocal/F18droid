# F18droid Version & Stable Baseline Registry

Updated: 2026-12-31 (after public 0.4.0 release)

## Current public stable baseline

| Field | Value |
|---|---|
| Product | `F18droid` |
| Version | `0.4.0` |
| versionCode | `1522` |
| versionName | `0.4.0` |
| Status | **PUBLIC RELEASE / CURRENT STABLE BASELINE** |
| Git Tag | `v0.4.0` |
| Git Branch | `release/v0.4.0` |
| Git Commit | `93ada4eb5a576da8913e787548cd2598c87be790` |
| Git Tree | `3c6a1db7785f547e6764005594a158ad00da62ee` |
| Package ID | `org.f18droid.panel.preview` |
| APK | `F18droid-0.4.0.apk` |
| APK size | `29,207,244` bytes |
| APK SHA-256 | `191cef45a8ba6281123a3bd5497cf54329f0e77d04d7cbb9df1453b3f8a17c18` |
| Kernel SHA-256 | `94cbe5a631a5897fbf65c46b234d676e32a9a0f6e750054aa95ccea5d3097b0c` |
| Signing certificate | `preview-test.jks` (Preview internal test signing; DN contains `NOT FOR RELEASE`; not Google Play production signing) |
| Certificate SHA-256 | `f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f` |
| GitHub Release | https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0 (Release ID `504339223`) |
| Scope | R118.6 display system (B1/B2/C/D/E limited scope) |

## Historical and parallel assets

| Asset | Status | Commit | APK SHA-256 | Location |
|---|---|---|---|---|
| 1506 | **HISTORICAL STABLE BASELINE / ROLLBACK** | `2a5e3dc357e37019835e568fa4d31be259b2c5fc` | `70fd79dc154f9bb450931320e8f640734e74e408897f0de73cdc3df253b9064d` | `evidence-r118.8.2/deliver/F18droid-1506-r118.8.2-offline.apk`; `archive/1506/` |
| 1507 | **GPU EXPERIMENTAL ASSET** | `b897b4b35e66db4522165aeee5f114790c9b2516` | `332d08125f112e32adacf7e45f1458b19fadc8457960bef4d80655e350068c19` | `evidence-r118.5.2.2-gles-host/deliver/F18droid-1507-r118.5.2.2-host-synced.apk`; `archive/1507/` |
| 1521 | **HISTORICAL CANDIDATE** | `446fc41f69ce6919140a4cab031b51161a737369` | `4a647c8eb3ff94e2fa4d2d27eae742bd3a70bb53c175c45152001d8bed31f168` | `evidence-r118.6-takeover/deliver/F18droid-R118.6-Preview-candidate.apk`; `archive/1521/` |
| R118.5.3.2 | **SUSPENDED / ARCHIVED** | archive tags `archive/r118.5.3.2-20261231`, `archive/r118.5.3.2-diag-20261231` | — | `R118.5.3.2-ARCHIVE-20261231/`, `.zip`; `archive/r118.5.3.2/` |

## Freeze rules

- Do not modify 0.4.0 production source, `v0.4.0` tag, or overwrite the 1522 APK after public release.
- 1506 remains the rollback baseline and must not be deleted or history-rewritten.
- 1507 remains an independent GPU experimental asset.
- R118.5.3.2 remains suspended/archived.
- New feature work (including R119 Photographic Styles) uses independent branches based on 0.4.0 / 1522.

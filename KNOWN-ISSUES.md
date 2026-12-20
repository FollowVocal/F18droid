# Known Issues and Verified Limits — R116.8 / build 1196

This public source baseline is synchronized from the frozen R116.8 / build 1196 candidate.
It is **not** a claim that every GPU, Android version, Vulkan driver or app works.
Unverified features and devices are listed as such, not as PASS.

## Verification level

### Actually observed on a real device

- Device family: owner-operated **OPPO PMX110**, Android 17, MediaTek MT6995,
  Mali-G2-Ultra-NX MC12, Vulkan 1.4.349. Do not re-label it as another GPU.
- R116.8-E device candidates **1193, 1194 and 1195** were manually reported normal by
  the project owner.
- **1196** had a data-preserving **1195 → 1196** `adb install -r` record; later candidate
  validation covered normal GPU Host startup, Guest startup, Adapter actual load,
  initialization-failure fallback, PeerWatcher concurrency/disconnect/reconnect checks,
  and fixed Swap build parameters.
- After the intermittent flicker report, the owner performed an ordinary app exit/restart
  (no data or cache clearing) in the R116.8-E-II audit, and subsequently reported that
  **no obvious flicker was seen after the restart**. Earlier 1196 testing had an
  intermittent flicker report.
- A normal app-exit/restart run was audited in R116.8-E-II for the default
  `gpu-driver=system` path: no stale `gpu-host.args`, `gpu-adapt` marker or prior GPU Host
  process remained; the `peer-watch` thread and `gpu-service` were present.

### Static or source-level checks (not device PASS)

- **Static 1171 → 1196 upgrade compatibility:** identical `applicationId`/package,
  signing certificate and v2/v3 scheme, SDK requirements, permissions and components;
  only `versionCode` and `versionName` in the Manifest differ. Guest data path, settings,
  driver record and Shader Cache `2470 → 2473` migration are compatible in source.
- **No direct 1171 → 1196 real-device upgrade record exists.** The only device-side
  in-place upgrade evidence is 1195 → 1196. Do not present static compatibility as a real
  upgrade test.
- `scripts/gpu-sources.sh reims-vgpu metal2vulkan` reproduces the frozen R116.8
  snapshots file-for-file from the pinned upstream commits and the public patch series.
- Host tests and source audits are not substitutes for device validation.

## Unresolved / unverified issues

- **Occasional display flicker (root cause not confirmed):** An intermittent flicker
  occurred during earlier R116.8-E testing of 1196. An ordinary restart / normal
  relaunch was not followed by an obvious recurrence for the owner, and the R116.8-E-II
  investigation found no stale Adapter or GPU Host state. The root cause has **not** been
  determined and the issue is **not** declared fully fixed. If it recurs, report device,
  GPU, driver, exact build, steps and logs (redacted); do not clear app/Guest data or
  Shader Cache unless explicitly instructed.
- **Low-version Vulkan conversion paths not fully verified:** the Vulkan Adapter targets
  Vulkan 1.1/1.2 drivers by exposing a 1.3 view to metal2vulkan, but complete real-device
  validation of those paths is not complete. Do not claim Vulkan 1.1/1.2 translation is
  fully validated.
- **Vulkan Adapter availability:** visible as explicit opt-in (`--adapt` /
  `app/gpu-adapt` marker) and also part of the normal GPU initialization failure fallback
  path. It is **not** "completely manual / never auto-enabled".
- **Other GPU vendors/models not verified:** Adreno, Maleoon and other Mali families have
  not been validated in full on this baseline. No "all GPU" compatibility is claimed.
- **PeerWatcher real-device coverage is partial:** host-side concurrency, disconnect and
  reconnect checks passed, but some real-device Android scenarios remain unverified.
- **Metal2Vulkan tests:** some host tests have toolchain differences or unresolved
  failures. They are not marked PASS. Toolchain differences are not treated as proof of
  product correctness or correctness failure by themselves.
- **PanVK is not officially integrated** and no PanVK/Turnip runtime is bundled in the
  R116.8 candidate APK. Mesa Turnip/PanVK source is not vendored in `third_party/`.
- **Wallpaper and Extended Range work remain deferred.** The intermittent desktop
  wallpaper flicker investigation is not reopened in R116.8; no wallpaper fix is restored.
- **Fresh install / clean-device validation** is not recorded for 1196. 1196 testing was
  on top of existing data.
- **Broad app compatibility** is not established; many Metal/Vulkan features and
  applications remain untested.

## Shader cache and data

- Shader cache semantics version is **2473** (R116.5 was 2470). On first launch after
  upgrading, some shaders may be recompiled. This is expected; it can take longer than
  subsequent launches.
- Do not manually clear Shader Cache, application data, or Guest data as a workaround
  unless explicitly instructed by the project owner. Preserve `gpu-driver`, `gpu-adapt`
  and diagnostic markers when reporting issues.
- Candidate 1196 keeps original versionCode 1196 and Preview signing; no APK is published
  in this public source repository.

## Security and release boundaries

- No APK, signing keystore, private key, internal logs/screenshots, device serial or
  personal data is included in this repository.
- Historical build absolute paths in a previously built APK (if any is distributed) are
  not part of this public source tree; do not upload APK files to GitHub Releases or
  public channels.
- Upstream Apple firmware, IPSW, system images and Apple binaries are not included.

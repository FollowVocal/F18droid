# Building F18droid

See **[BUILDING.md](BUILDING.md)** for the full public build guide, environment template
(`.env.example`), source/patch layout, dependency pins and component-to-source map.

Quick start (after loading `.env.local` based on `.env.example`):

```sh
scripts/build.sh
scripts/build-gpu.sh
scripts/build-camera.sh
scripts/build-audio.sh
scripts/build-dns.sh
scripts/build-installer.sh
scripts/build-fwprep.sh android
CONF=app/standalone.properties scripts/build-apk.sh
```

Use your own local test signing key. Do not commit keystores, passwords or local paths.
No public APK or GitHub Release is produced from this repository.
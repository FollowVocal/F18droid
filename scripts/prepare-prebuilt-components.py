#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Extract the verified prebuilt component set declared in manifests/r118.2-prebuilt-components.json.

Only unchanged third-party/guest binaries come from the recorded baseline APK. Every file's
SHA-256 and size must match the checked-in manifest; the source APK itself must match the
recorded baseline hash. No personal or historical experiment-directory path is built in.
"""

import argparse
import hashlib
import json
import os
import shutil
import sys
import zipfile
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
DEFAULT_MANIFEST = REPO / "manifests" / "r118.2-prebuilt-components.json"


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--from-apk", required=True, type=Path, help="verified baseline APK to extract from")
    ap.add_argument("--manifest", default=DEFAULT_MANIFEST, type=Path)
    ap.add_argument("--out", required=True, type=Path, help="output cache directory (mirrors stage_path)")
    ap.add_argument("--stage", action="store_true", help="also copy verified files into the repository build/ paths")
    args = ap.parse_args()

    manifest = json.loads(args.manifest.read_text(encoding="utf-8"))
    if manifest.get("schema") != "f18droid-prebuilt-components-v1":
        print(f"prepare-prebuilt: unsupported manifest schema {manifest.get('schema')!r}", file=sys.stderr)
        return 1
    src = manifest["source_apk"]
    apk_sha = sha256_file(args.from_apk)
    if apk_sha != src["sha256"]:
        print(f"prepare-prebuilt: source APK SHA-256 mismatch: got {apk_sha}, expected {src['sha256']}", file=sys.stderr)
        return 1

    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    ok = 0
    with zipfile.ZipFile(args.from_apk) as z:
        names = set(z.namelist())
        for comp in manifest["components"]:
            apk_path = comp["apk_path"]
            stage_path = comp["stage_path"]
            if apk_path not in names:
                print(f"prepare-prebuilt: missing APK entry {apk_path}", file=sys.stderr)
                return 1
            data = z.read(apk_path)
            digest = sha256_bytes(data)
            if len(data) != comp["size"] or digest != comp["sha256"]:
                print(f"prepare-prebuilt: mismatch for {apk_path}: size={len(data)} sha={digest}", file=sys.stderr)
                return 1
            dst = out / stage_path
            dst.parent.mkdir(parents=True, exist_ok=True)
            dst.write_bytes(data)
            os.chmod(dst, int(comp["mode"], 8))
            if args.stage:
                target = REPO / stage_path
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(dst, target)
                os.chmod(target, int(comp["mode"], 8))
            ok += 1
    print(f"prepare-prebuilt: OK {ok} files verified (source {src['name']} sha256={apk_sha[:12]}…)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
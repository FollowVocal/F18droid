#!/usr/bin/env python3
"""Fail if tracked files contain build artifacts, local signing material, or private paths."""
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FORBIDDEN_SUFFIXES = (
    ".apk", ".aab", ".jks", ".keystore", ".p12", ".ipsw",
)
FORBIDDEN_NAMES = {
    "keystore.properties", "signing.properties", "local.properties",
    "pass.txt", ".env",
}


def tracked_files() -> list[str]:
    out = subprocess.check_output(["git", "-C", str(ROOT), "ls-files", "-z"])
    return [p for p in out.decode("utf-8").split("\0") if p]


def main() -> int:
    errors: list[str] = []
    files = tracked_files()
    for f in files:
        name = Path(f).name
        lower = f.lower()
        if lower.endswith(FORBIDDEN_SUFFIXES):
            errors.append(f"forbidden tracked artifact: {f}")
        elif name in FORBIDDEN_NAMES:
            errors.append(f"forbidden tracked local config: {f}")
        elif "/local-evidence/" in f"/{f}" or f.startswith("evidence-") or f.startswith("F18droid-logs-"):
            errors.append(f"forbidden tracked private evidence/log: {f}")
    ignore = ROOT / ".gitignore"
    if not ignore.exists():
        errors.append(".gitignore is missing")
    else:
        text = ignore.read_text(encoding="utf-8")
        for required in ("*.apk", "*.jks", "*.keystore", "local.properties", "/build/", "/work/"):
            if required not in text:
                errors.append(f".gitignore missing required pattern: {required}")
    props = ROOT / "app/standalone.properties"
    if props.exists():
        text = props.read_text(encoding="utf-8")
        if "preview-test" in text or "/Users/" in text:
            errors.append("app/standalone.properties contains a real signing identity or local path")
        if "SIGNING_STORE_PASS=CHANGE_ME" not in text:
            errors.append("app/standalone.properties must keep placeholder signing passwords")
    if not (ROOT / "LICENSE").exists():
        errors.append("LICENSE is missing")
    if errors:
        print("\n".join(errors))
        print(f"Repository hygiene check failed: {len(errors)} issue(s)")
        return 1
    print(f"Repository hygiene check passed: {len(files)} tracked files checked")
    return 0


if __name__ == "__main__":
    sys.exit(main())

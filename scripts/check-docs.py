#!/usr/bin/env python3
"""Check local Markdown links and image paths in public project docs."""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FILES = [
    "README.md",
    "README.zh-CN.md",
    "CHANGELOG.md",
    "CONTRIBUTING.md",
    "CODE_OF_CONDUCT.md",
    "SECURITY.md",
    "SUPPORT.md",
    "KNOWN-ISSUES.md",
    "docs/README.md",
    "docs/INSTALL.md",
    "docs/ARCHITECTURE.md",
    "docs/BUILD.md",
    "docs/DEVICE-COMPATIBILITY.md",
    "docs/KNOWN-ISSUES.md",
    "docs/GPU.md",
    "docs/CAMERA.md",
    "docs/DEVELOPMENT.md",
    "docs/F18DROID-ARCHITECTURE.md",
    "docs/GPU-SUPPORT-MATRIX.md",
    "docs/BUG-REPORT-TEMPLATE.md",
    "docs/THIRD-PARTY-RIGHTS.md",
    ".github/PULL_REQUEST_TEMPLATE.md",
]
LINK_RE = re.compile(r"\[[^\]]*\]\(([^)\s]+)(?:\s+\"[^\"]*\")?\)")
HTML_RE = re.compile(r"(?:src|href)=\"([^\"]+)\"")
SKIP_PREFIXES = ("http://", "https://", "mailto:", "#", "data:")


def check_file(rel: str) -> list[str]:
    path = ROOT / rel
    if not path.exists():
        return [f"{rel}: file listed for checking is missing"]
    text = path.read_text(encoding="utf-8")
    errors: list[str] = []
    for match in list(LINK_RE.finditer(text)) + list(HTML_RE.finditer(text)):
        target = match.group(1).strip()
        if not target or target.startswith(SKIP_PREFIXES):
            continue
        target = target.split("#", 1)[0].strip()
        if not target:
            continue
        resolved = (path.parent / target).resolve()
        try:
            resolved.relative_to(ROOT)
        except ValueError:
            errors.append(f"{rel}: link escapes repository: {target}")
            continue
        if not resolved.exists():
            errors.append(f"{rel}: missing local link target: {target}")
    return errors


def main() -> int:
    errors: list[str] = []
    for rel in FILES:
        errors.extend(check_file(rel))
    if errors:
        print("\n".join(errors))
        print(f"Link check failed: {len(errors)} issue(s)")
        return 1
    print(f"Link check passed: {len(FILES)} files checked")
    return 0


if __name__ == "__main__":
    sys.exit(main())

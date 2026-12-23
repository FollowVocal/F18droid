#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Generate ApprovedBuildHashes.java from a verified production kernel artifact.

This is the only supported way to produce the production-kernel trust anchor
compiled into a camera Host APK. It refuses missing/invalid kernels, invalid
or experimental build manifests, unapproved Swap configuration, dirty source
trees, or a kernel hash that differs from the build manifest.

The output is written outside the source repository so repeated builds never
mutate tracked source and cannot accidentally reuse a stale checked-in value.
"""

import argparse
import hashlib
import json
import os
import re
import struct
import subprocess
import sys
import tempfile

EXPECTED_SCHEMA = "idroid-kernel-build-manifest-v2"
EXPECTED_SWAP_PACE = 1
EXPECTED_SWAP_DIAG = 0
KERNEL_CONFIG_REL = os.path.join("kernel", "swap-build-config.cmake")
TRACKED_REL = os.path.join(
    "experimental", "host", "java", "dev", "idroid", "panel", "ApprovedBuildHashes.java"
)


def fail(message):
    print("generate-approved-build-hashes: ERROR: " + message, file=sys.stderr)
    raise SystemExit(1)


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def git(repo, *args):
    proc = subprocess.run(
        ["git", "-C", repo] + list(args),
        text=True,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )
    if proc.returncode != 0:
        fail("git %s failed: %s" % (" ".join(args), proc.stderr.strip()))
    return proc.stdout.strip()


def validate_kernel_elf(path):
    if not os.path.isfile(path):
        fail("kernel file missing: " + path)
    size = os.path.getsize(path)
    if size <= 0 or size > (512 << 20):
        fail("kernel file size invalid: %d" % size)
    with open(path, "rb") as f:
        header = f.read(20)
    if len(header) < 20 or header[:4] != b"\x7fELF":
        fail("kernel is not an ELF file: " + path)
    if header[4] != 2:  # ELFCLASS64
        fail("kernel is not 64-bit ELF: " + path)
    if header[5] != 1:  # ELFDATA2LSB
        fail("kernel is not little-endian ELF: " + path)
    machine = struct.unpack_from("<H", header, 18)[0]
    if machine != 183:  # EM_AARCH64
        fail("kernel is not AArch64 ELF (e_machine=%d): %s" % (machine, path))
    return size


def validate_manifest(repo, kernel_path, kernel_sha, kernel_size, manifest_path):
    if not os.path.isfile(manifest_path):
        fail("kernel build manifest missing: " + manifest_path)
    try:
        manifest = json.load(open(manifest_path, "r", encoding="utf-8"))
    except Exception as exc:
        fail("kernel build manifest unreadable: %s" % exc)
    if not isinstance(manifest, dict):
        fail("kernel build manifest is not a JSON object")
    if manifest.get("schema") != EXPECTED_SCHEMA:
        fail("manifest schema %r != %r" % (manifest.get("schema"), EXPECTED_SCHEMA))
    if manifest.get("experimental") is True or str(manifest.get("schema", "")).startswith("idroid-experimental"):
        fail("experimental kernel manifest cannot define the production whitelist")
    if manifest.get("source_tree_clean") is not True:
        fail("kernel was not built from a clean source tree")
    if manifest.get("swap_pace_experiment") != EXPECTED_SWAP_PACE:
        fail("unapproved SWAP_PACE_EXPERIMENT value: %r" % manifest.get("swap_pace_experiment"))
    if manifest.get("swap_diag_detail") != EXPECTED_SWAP_DIAG:
        fail("unapproved SWAP_DIAG_DETAIL value: %r" % manifest.get("swap_diag_detail"))
    if manifest.get("kernel_sha256") != kernel_sha:
        fail("manifest kernel_sha256 %r != actual kernel %s" % (manifest.get("kernel_sha256"), kernel_sha))
    if manifest.get("installed_kernel_sha256") != kernel_sha:
        fail("manifest installed_kernel_sha256 %r != actual kernel %s" % (
            manifest.get("installed_kernel_sha256"), kernel_sha))
    if manifest.get("kernel_size") != kernel_size:
        fail("manifest kernel_size %r != actual size %d" % (manifest.get("kernel_size"), kernel_size))

    head = git(repo, "rev-parse", "HEAD")
    if manifest.get("source_commit") != head:
        fail("manifest source_commit %r != repo HEAD %s" % (manifest.get("source_commit"), head))
    status = git(repo, "status", "--porcelain")
    if status:
        fail("source repository is dirty; commit changes and rebuild kernel before generating whitelist")

    config_path = os.path.join(repo, KERNEL_CONFIG_REL)
    if not os.path.isfile(config_path):
        fail("missing kernel build config: " + config_path)
    config_sha = sha256_file(config_path)
    if manifest.get("config_sha256") != config_sha:
        fail("manifest config_sha256 %r != current %s" % (manifest.get("config_sha256"), config_sha))
    return manifest, head, config_sha


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--repo", default=os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    ap.add_argument("--kernel", required=True)
    ap.add_argument("--manifest", required=True)
    ap.add_argument("--template", default=None)
    ap.add_argument("--output", required=True)
    args = ap.parse_args()

    repo = os.path.abspath(args.repo)
    kernel = os.path.abspath(args.kernel)
    output = os.path.abspath(args.output)
    if output == repo or output.startswith(repo + os.sep):
        fail("refusing to write generated whitelist inside source repo: " + output)
    if not os.path.isdir(repo):
        fail("repo not found: " + repo)
    template_path = os.path.abspath(args.template) if args.template else os.path.join(repo, TRACKED_REL)
    if not os.path.isfile(template_path):
        fail("template missing: " + template_path)

    kernel_size = validate_kernel_elf(kernel)
    kernel_sha = sha256_file(kernel)
    if not re.fullmatch(r"[0-9a-f]{64}", kernel_sha):
        fail("invalid kernel sha256: " + kernel_sha)
    manifest, head, config_sha = validate_manifest(
        repo, kernel, kernel_sha, kernel_size, os.path.abspath(args.manifest)
    )

    text = open(template_path, "r", encoding="utf-8").read()
    pattern = re.compile(
        r'(static final String PRODUCTION_KERNEL_SHA256\s*=\s*\n?\s*)"[0-9a-f]*";'
    )
    matches = pattern.findall(text)
    if len(matches) != 1:
        fail("template must contain exactly one PRODUCTION_KERNEL_SHA256 assignment (found %d)" % len(matches))
    generated = pattern.sub(lambda m: m.group(1) + '"' + kernel_sha + '";', text, count=1)
    provenance = (
        "    // Generated whitelist provenance (scripts/generate-approved-build-hashes.py):\n"
        "    // manifest_schema=%s source_commit=%s config_sha256=%s kernel_size=%d\n"
        % (EXPECTED_SCHEMA, head, config_sha, kernel_size)
    )
    marker = '    static final String PRODUCTION_KERNEL_SHA256'
    idx = generated.find(marker)
    if idx < 0:
        fail("failed to locate PRODUCTION_KERNEL_SHA256 in generated output")
    generated = generated[:idx] + provenance + generated[idx:]

    parent = os.path.dirname(output)
    os.makedirs(parent, exist_ok=True)
    fd, tmp = tempfile.mkstemp(prefix=".ApprovedBuildHashes-", suffix=".java", dir=parent)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            f.write(generated)
        os.replace(tmp, output)
    finally:
        if os.path.exists(tmp):
            os.unlink(tmp)
    print("generate-approved-build-hashes: OK production_kernel_sha256=%s source_commit=%s config_sha256=%s output=%s"
          % (kernel_sha, head, config_sha, output))


if __name__ == "__main__":
    main()
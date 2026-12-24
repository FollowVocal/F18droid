#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Verify a camera APK's embedded kernel and compiled-in production whitelist.

Checks the final ZIP payload, not intermediate files:
- lib/arm64-v8a/libikernel.so SHA-256 equals the generated whitelist hash;
- classes.dex contains that exact 64-char hash and does not contain a forbidden stale hash;
- optional required payload hashes for ISP (including the byte-identical preload copy), CameraZoom, fwprep and native panel lib;
- libikernel_exp22g100.so is not packaged.
"""

import argparse
import hashlib
import json
import re
import sys
import zipfile

HEX64 = re.compile(r"^[0-9a-f]{64}$")


def fail(msg):
    print("verify-camera-apk-whitelist: ERROR: " + msg, file=sys.stderr)
    raise SystemExit(1)


def sha256_bytes(data):
    return hashlib.sha256(data).hexdigest()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", required=True)
    ap.add_argument("--expected-kernel-sha256", required=True)
    ap.add_argument("--forbidden-sha256", action="append", default=[])
    ap.add_argument("--isp", default=None)
    ap.add_argument("--zoom", default=None)
    ap.add_argument("--fwprep", default=None)
    ap.add_argument("--panel", default=None)
    ap.add_argument("--report-json", default=None)
    args = ap.parse_args()

    expected = args.expected_kernel_sha256.lower()
    if not HEX64.match(expected):
        fail("expected kernel sha256 is not 64 lowercase hex chars")
    result = {"apk": args.apk, "expected_kernel_sha256": expected, "checks": {}}

    try:
        zf = zipfile.ZipFile(args.apk, "r")
    except Exception as exc:
        fail("cannot open APK: %s" % exc)
    with zf:
        names = set(zf.namelist())
        if "lib/arm64-v8a/libikernel_exp22g100.so" in names:
            fail("experimental kernel must not be packaged in the production payload")
        if "lib/arm64-v8a/libikernel.so" not in names:
            fail("APK missing lib/arm64-v8a/libikernel.so")
        kernel = zf.read("lib/arm64-v8a/libikernel.so")
        kernel_sha = sha256_bytes(kernel)
        result["actual_kernel_sha256"] = kernel_sha
        result["checks"]["kernel_matches_whitelist"] = kernel_sha == expected
        if kernel_sha != expected:
            fail("APK libikernel.so sha256 %s != expected whitelist %s" % (kernel_sha, expected))

        if "classes.dex" not in names:
            fail("APK missing classes.dex")
        dex = zf.read("classes.dex")
        dex_sha = sha256_bytes(dex)
        result["classes_dex_sha256"] = dex_sha
        has_expected = expected.encode("ascii") in dex
        result["checks"]["dex_contains_whitelist"] = has_expected
        if not has_expected:
            fail("classes.dex does not contain compiled whitelist %s" % expected)
        for forbidden in args.forbidden_sha256:
            forbidden = forbidden.lower()
            if HEX64.match(forbidden) and forbidden.encode("ascii") in dex:
                fail("classes.dex contains stale/forbidden kernel hash %s" % forbidden)
            result["checks"]["dex_excludes_" + forbidden[:8]] = True

        for label, member, want in (
            ("isp", "assets/camera/H13ISP.mediacapture", args.isp),
            ("preload", "assets/daemons/idroid-h13isp.dylib", args.isp),
            ("zoom", "assets/daemons/idroid-camera-zoom.dylib", args.zoom),
            ("fwprep", "lib/arm64-v8a/libfwprep.so", args.fwprep),
            ("panel", "lib/arm64-v8a/libidroidpanel.so", args.panel),
        ):
            if not want:
                continue
            if member not in names:
                fail("APK missing " + member)
            got = sha256_bytes(zf.read(member))
            result[label + "_sha256"] = got
            if got != want.lower():
                fail("%s hash %s != expected %s" % (member, got, want.lower()))
            result["checks"][label + "_matches"] = True

    if args.report_json:
        with open(args.report_json, "w", encoding="utf-8") as f:
            json.dump(result, f, indent=2, sort_keys=True)
            f.write("\n")
    print("verify-camera-apk-whitelist: OK kernel=%s classes.dex=%s" % (kernel_sha, dex_sha))


if __name__ == "__main__":
    main()
#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# R117.1.4 offline test runner. No device/adb/install/deploy.
set -eu
cd "$(dirname "$0")/.."
ROOT=$(pwd)
OUT="$ROOT/build/experimental/r117.1.4/tests"
mkdir -p "$OUT"

echo "[1/4] legacy 50 mock tests"
sh prototype/22g100_h4/build_and_run.sh > "$OUT/prototype-50.log" 2>&1
tail -1 "$OUT/prototype-50.log"

echo "[2/4] C++ kernel-side tests"
clang++ -std=c++20 -Wall -Wextra -Werror -O1 \
  experimental/tests/experimental_tests.cpp \
  experimental/kernel/build_profile.cpp experimental/kernel/sha512.cpp \
  experimental/kernel/sha256.cpp experimental/kernel/ed25519.cpp \
  experimental/kernel/token.cpp experimental/kernel/authorization.cpp \
  experimental/kernel/manifest.cpp experimental/kernel/transport.cpp \
  experimental/kernel/hci_fail_closed.cpp experimental/kernel/runtime.cpp \
  -I experimental/kernel -o "$OUT/experimental_tests_bin"
"$OUT/experimental_tests_bin" experimental/tests/fixtures > "$OUT/cpp-tests.log" 2>&1 || {
  cat "$OUT/cpp-tests.log"; exit 1;
}
tail -1 "$OUT/cpp-tests.log"

echo "[3/4] Java Host tests"
rm -rf "$OUT/host-classes"
mkdir -p "$OUT/host-classes"
javac --release 8 -nowarn -d "$OUT/host-classes" \
  app/src/dev/idroid/panel/BluetoothBuildProfileRules.java \
  experimental/host/java/dev/idroid/panel/*.java \
  experimental/tests/ExperimentalHostTests.java 2> "$OUT/host-javac.log"
javac --release 8 -nowarn -cp "$OUT/host-classes" -d "$OUT/host-classes" \
  experimental/tests/ExperimentalHostTests.java 2>> "$OUT/host-javac.log"
java -cp "$OUT/host-classes" dev.idroid.panel.ExperimentalHostTests experimental/tests/fixtures \
  > "$OUT/host-tests.log" 2>&1
tail -1 "$OUT/host-tests.log"

echo "[4/4] Static / build verification"
python3 scripts/verify-experimental-build.py > "$OUT/verify.log" 2>&1
cat "$OUT/verify-results.txt" >> "$OUT/verify.log"

python3 - "$OUT" <<'PY'
import os, re, sys
out = sys.argv[1]
required = """ExperimentalKernelBuildTest ExperimentalHostBuildTest ExperimentalManifestBindingTest ExperimentalKernelHashMismatchTest ExperimentalHostHashMismatchTest Ed25519ValidSignatureTest Ed25519InvalidSignatureTest Ed25519TamperedPayloadTest AuthorizationMachineMismatchTest AuthorizationBuildMismatchTest AuthorizationDarwinMismatchTest AuthorizationExpiredTest AuthorizationNotYetValidTest AuthorizationPermissionEscalationTest AuthorizationReplayTest AuthorizationRevocationTest AuthorizationGenerationMismatchTest AuthorizationKernelHashMismatchTest AuthorizationDuplicateJsonKeyTest AuthorizationUnknownFieldTest AuthorizationCorruptedTokenTest ProductionGateIsolationTest ProductionHostGateStillClosedTest UnknownBuildFailClosedTest ExperimentalTransportDefaultClosedTest ExperimentalTransportRevocationTest ExperimentalTransportShutdownTest ExperimentalTransportGenerationTest ExperimentalTransportNoRetryTest ExperimentalNoFakeHciSuccessTest ExperimentalNoVendorFakeSuccessTest ExperimentalLogIntegrityTest ExperimentalManifestIsolationTest ProductionBuildRejectsExperimentalManifestTest ExperimentalBuildRejectsProductionManifestTest ExperimentalOutputPathIsolationTest ExperimentalPackageIdentityTest ExperimentalSigningCertificateTest ExperimentalVersionCodeTest ExperimentalNoDevBDeploymentTest""".split()
extra_required = "ExperimentalAuthorizationStrictSchemaTest"
merged = {}
order = []
for fn in ("cpp-tests.log", "host-tests.log", "verify-results.txt"):
    p = os.path.join(out, fn)
    if not os.path.isfile(p): continue
    for line in open(p, encoding="utf-8"):
        m = re.match(r"^TEST (\S+) (PASS|FAIL|BLOCKED)\b(.*)$", line.strip())
        if not m: continue
        name, status, detail = m.group(1), m.group(2), m.group(3).strip()
        if name in ("ExperimentalManifestBindingUnitTest",):
            continue
        if name not in merged: order.append(name)
        # worst status wins if duplicate
        rank = {"PASS": 0, "BLOCKED": 1, "FAIL": 2}
        if name not in merged or rank[status] > rank[merged[name][0]]:
            merged[name] = (status, detail)
missing = [n for n in required if n not in merged]
missing_extra = [] if extra_required in merged else [extra_required]
all_req = required + [extra_required]
passed = sum(1 for n in all_req if merged.get(n, ("MISSING",))[0] == "PASS")
blocked = sum(1 for n in all_req if merged.get(n, ("MISSING",))[0] == "BLOCKED")
failed = sum(1 for n in all_req if merged.get(n, ("MISSING",))[0] == "FAIL")
legacy = [l.strip() for l in open(os.path.join(out, "prototype-50.log"), encoding="utf-8") if l.startswith("SUMMARY")]
with open(os.path.join(out, "COMBINED-SUMMARY.md"), "w", encoding="utf-8") as f:
    f.write("# R117.1.4 offline test summary\n\n")
    f.write("- legacy: `%s`\n" % (legacy[-1] if legacy else "MISSING"))
    f.write("- required new tests listed by spec: %d\n" % len(required))
    f.write("- extra test added to reach 41: `%s`\n" % extra_required)
    f.write("- new tests PASS=%d BLOCKED=%d FAIL=%d MISSING=%d\n\n" % (passed, blocked, failed, len(missing)+len(missing_extra)))
    f.write("| Test | Status | Detail |\n|---|---|---|\n")
    for n in all_req:
        st, dt = merged.get(n, ("MISSING", "not executed"))
        f.write("| %s | %s | %s |\n" % (n, st, dt.replace("|", "/")))
    extras = [n for n in order if n not in all_req]
    if extras:
        f.write("\n## Supplementary tests\n\n| Test | Status | Detail |\n|---|---|---|\n")
        for n in extras:
            st, dt = merged[n]
            f.write("| %s | %s | %s |\n" % (n, st, dt.replace("|", "/")))
    f.write("\nFINAL_VERDICT=NOT_READY (Host APK blocked by versionCode conflict)\n")
print("combined: required=%d pass=%d blocked=%d failed=%d missing=%d extras=%d" %
      (len(all_req), passed, blocked, failed, len(missing)+len(missing_extra), len(extras)))
sys.exit(0 if not missing and not missing_extra and failed == 0 and blocked == 0 else 1)
PY

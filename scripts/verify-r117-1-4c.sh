#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# R117.1.4C offline verification: dual-kernel packaging, hashes, ELF and protected assets.
set -eu
cd "$(dirname "$0")/.."
ROOT=$(pwd)
WS="$ROOT/../../.."
OUT="$ROOT/build/experimental/r117.1.4C"
LOGS="$OUT/logs"
R="$OUT/verify-results.txt"
: > "$R"
pass=0; fail=0
chk() {
  if [ "$2" = "$3" ]; then echo "TEST $1 PASS $4" >> "$R"; pass=$((pass+1));
  else echo "TEST $1 FAIL expected=$3 actual=$2 $4" >> "$R"; fail=$((fail+1)); fi
}
sha() { shasum -a 256 "$1" | awk '{print $1}'; }

APK="$OUT/host/F18droid-R117.1.4C-exp1216.apk"
KEXP="$OUT/kernel/ikernel-22g100-exp"
MAN="$OUT/manifest/kernel-manifest-exp.json"
EXP_SHA=$(sha "$KEXP")
APK_SHA=$(sha "$APK")
MAN_SHA=$(sha "$MAN")
PROD_SHA=744c82ebc5fcab058f051c8af8e76c733afd8458d8b9c639a4f49849ffa6d54b
BT="$HOME/Library/Android/sdk/build-tools/36.0.0"

# ELF structure
RE=$(ls "$HOME/dev/env/android-sdk/ndk/29.0.14206865"/toolchains/llvm/prebuilt/*/bin/llvm-readelf | head -1)
H=$("$RE" -h "$KEXP")
case "$H" in *"ELF64"*) a=1;; *) a=0;; esac; chk DualKernelElfClassTest "$a" 1 "ELF64"
case "$H" in *"AArch64"*) a=1;; *) a=0;; esac; chk DualKernelElfMachineTest "$a" 1 "AArch64"
case "$H" in *"EXEC"*) a=1;; *) a=0;; esac; chk DualKernelElfTypeTest "$a" 1 "ET_EXEC"
P=$("$RE" -l "$KEXP")
case "$P" in *INTERP*|*DYNAMIC*) a=0;; *) a=1;; esac; chk DualKernelElfStaticTest "$a" 1 "no PT_INTERP/PT_DYNAMIC"

# Dual-kernel packaging inside signed APK
TMP=$(mktemp -d)
(cd "$TMP" && unzip -q "$APK" 'lib/arm64-v8a/libikernel*.so')
chk DualKernelPackagingTest "$(ls "$TMP/lib/arm64-v8a" | grep -c '^libikernel.*\.so$')" 2 "libikernel.so + libikernel_exp22g100.so"
chk DualKernelHashTest "$(sha "$TMP/lib/arm64-v8a/libikernel.so")" "$PROD_SHA" "production kernel preserved"
chk DualKernelExperimentalHashTest "$(sha "$TMP/lib/arm64-v8a/libikernel_exp22g100.so")" "$EXP_SHA" "independent experimental kernel"
chk ExperimentalHostSigningCertTest "$("$BT/apksigner" verify --print-certs "$APK" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p')" "f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f" "Preview cert"
BADGE=$("$BT/aapt2" dump badging "$APK" | head -1)
case "$BADGE" in *"versionCode='1216'"*"versionName='r117.1.4C-exp22g100'"*) a=1;; *) a=0;; esac; chk ExperimentalHostVersionTest "$a" 1 "$BADGE"
chk ExperimentalHostPackageTest "$("$BT/aapt2" dump badging "$APK" | sed -n "s/^package: name='\([^']*\)'.*/\1/p")" "org.f18droid.panel.preview" "package"
chk ManifestRuntimeHashTest "$(python3 -c "import json;print(json.load(open('$MAN'))['kernel_sha256'])")" "$EXP_SHA" "manifest binds kernel SHA"
chk HostBindingTest "$(python3 -c "import json;print(json.load(open('$MAN'))['host_sha256'])")" "$APK_SHA" "manifest binds Host APK SHA"
rm -rf "$TMP"

# Protected assets
chk Protected1213ApkTest "$(sha "$WS/r117.1.2.4/F18droid-v0.1.117.5-preview.apk")" "bcd963927fdaba8563da8e2dc6141df33c56fbb162fccfaee6b6262f3ac7503e" "1213"
chk Protected1214ApkTest "$(sha "$WS/r117.1.4A/artifacts/host/F18droid-R117.1.4A-exp1214.apk")" "b80ada7f1afa1deaee0a9b8cb06a4253de66d7bcd143ca8cfbb8ca80fd640375" "1214"
chk Protected1215ApkTest "$(sha "$WS/r117.1.4A/artifacts/rollback/F18droid-stable-rollback1215.apk")" "39a7662dd2f48b059044e1d2bfd45113035e875a385eb4100214d74089b425d2" "1215"
chk ProtectedR11714KernelTest "$(sha "$WS/r117.1.4A/artifacts/kernel/ikernel-22g100-exp")" "7b7dd23601cd61de9341b00deceed679cfaa667f9d3712e7a522618978d3cb97" "4A kernel"
chk ProtectedRootfsTest "$(sha "$WS/round52/backups/full-20261215-233209/rootfs.tar")" "5036cae24c20f72eeaa4fb722cad76de0d991b203dff2677238b277aeb7c66e5" "rootfs.tar"
chk ProtectedR11714HeadTest "$(git -C "$WS/r117.1.4/work/r117.1.4-22g100-h4-experimental" rev-parse HEAD 2>/dev/null || true)" "97c45753b867add7103c41faa26b78f89db5cbe0" "R117.1.4 commit"
chk ProtectedR11714AHostHeadTest "$(git -C "$WS/r117.1.4A/work/r117.1.4a-host-build-closure" rev-parse HEAD)" "b9ea22972853eef169188d71093375d19b9c78b3" "R117.1.4A Host commit"
chk ProtectedR11714ARollbackHeadTest "$(git -C "$WS/r117.1.4A/work/r117.1.4a-rollback1215" rev-parse HEAD 2>/dev/null || true)" "e3fe461146a06b16c68a52f51654e45ab5b3fc69" "R117.1.4A Rollback commit"

# WM-03 report archive self-check
if (cd "$WS/.." && shasum -a 256 -c ios18-audit/wm-03/SHA256SUMS.wm-03-final >/dev/null 2>&1); then a=1; else a=0; fi
chk ProtectedWM03EvidenceTest "$a" 1 "SHA256SUMS.wm-03-final verify"

# Test suites
chk CppTestsLogTest "$(tail -1 "$LOGS/cpp-tests.log")" "EXPERIMENTAL_CPP total=61 passed=61 failed=0" "61/61"
chk ExistingHostTestsLogTest "$(tail -1 "$LOGS/host-existing-tests.log")" "EXPERIMENTAL_HOST total=12 passed=12 failed=0" "12/12"
chk NewHostTestsLogTest "$(tail -1 "$LOGS/host-r11714c-tests.log")" "R11714C_HOST total=38 passed=38 failed=0" "38/38"

echo "VERIFY total_passed=$pass failed=$fail"
[ "$fail" -eq 0 ]
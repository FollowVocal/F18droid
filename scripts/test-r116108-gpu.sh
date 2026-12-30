#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# R116.10.8 offline Java host tests (no device). MOCK policy tests are labelled MOCK.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT=${TMPDIR:-/tmp}/r116108-java
rm -rf "$OUT"; mkdir -p "$OUT"
TESTS=(Maintenance8FeatureMappingTest TexelOffsetFeatureTest CNNConvWinogradShaderTest
       PipelineFallbackTest SpotlightPipelineFailureTest DriverSelectionTest
       GpuBundleIntegrityTest GpuInitPolicyTest GpuDriverChoiceTest)
SRC=("$ROOT/app/src/dev/idroid/panel/GpuInitPolicy.java")
for c in "${TESTS[@]}"; do SRC+=("$ROOT/tests/host/$c.java"); done
javac -d "$OUT" "${SRC[@]}"
for c in "${TESTS[@]}"; do
  echo "=== $c"
  java -Dr116108.repo="$ROOT" -cp "$OUT" "dev.idroid.panel.$c"
done

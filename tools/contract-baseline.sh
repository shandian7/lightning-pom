#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

#
# Regenerates next-archtests/contract-baseline.tsv and its .sha256 from the current tree.
#
# Use it when ContractBaselineInventoryTest says the surface moved and the move is intended.
# It cannot write the sentence for you: after it prints the new digest, append a line carrying
# that digest to the 破坏性变更 section of docs/API.md and the Breaking changes section of
# docs/API.en.md. The test refuses to pass until both books name the new baseline.
set -euo pipefail
cd "$(dirname "$0")/.."

JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Dlightningpom.contract.write=true" \
./mvnw -B -ntp -pl next-archtests -am \
    -Dtest=ContractBaselineInventoryTest \
    -Dsurefire.failIfNoSpecifiedTests=false \
    -Dspotless.check.skip=true \
    test

#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

#
# Regenerates next-archtests/clone-baseline.tsv from the current tree.
#
# Two steps, because the scan and the registry live on different sides: the quality profile writes
# target/cpd.xml over every module's main and test sources (100 tokens, D-3), then the archtests test
# rewrites the baseline from that report. Run it when a duplication change is intended; the baseline
# may only shrink otherwise, and the test says which entries grew or vanished.
set -euo pipefail
cd "$(dirname "$0")/.."

./mvnw -B -ntp -q -Pquality validate
./mvnw -B -ntp -pl next-archtests -am \
    -Dtest=CloneBaselineInventoryTest \
    -Dsurefire.failIfNoSpecifiedTests=false \
    -Dspotless.check.skip=true \
    -Dlightningpom.clones.write=true \
    test

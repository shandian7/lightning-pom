#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

#
# Regenerates the frontend API contract and the committed console bundle in one step, then
# refreshes the contract baseline. Run this after changing a controller route, a request/response
# record or anything the generated module names. Review the resulting diffs and update docs/API.md /
# docs/API.en.md (plus the breaking-change digest line when the contract baseline moved).
set -euo pipefail
cd "$(dirname "$0")/.."

JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Dlightningpom.contract.write=true" \
./mvnw -B -ntp -pl next-archtests -am \
    -Dtest=UiContractFreshnessTest \
    -Dsurefire.failIfNoSpecifiedTests=false \
    -Dspotless.check.skip=true \
    test

bash tools/contract-baseline.sh

(cd ui && pnpm check:contract && pnpm build)

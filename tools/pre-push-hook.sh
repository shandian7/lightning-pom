#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# The pre-push hook (upgrade centre P1, §11.5): the earliest place a version bump with nothing behind it can
# be stopped. CI is the floor; this is the nudge that saves a round trip.
#
# `.git/hooks` is not versioned, so the hook itself lives here and `tools/install-hooks.sh` copies it. A
# clone does not have it until that script runs - which is exactly why CI repeats the check.
set -euo pipefail

root="$(git rev-parse --show-toplevel)"
bash "$root/tools/version-bump-gate.sh"
# The bundle budget reads the committed assets, so it needs no install and no build: it is the cheapest
# of the gates and the one a chart dependency can break unnoticed, because the JS total stays under
# its ceiling while one lazy chunk grows past 600 KB.
(cd "$root/ui" && pnpm check:bundle)
node "$root/tools/gitleaks-scan.mjs"

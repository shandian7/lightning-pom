#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# Installs the repository's git hooks (upgrade centre P1, §11.5).
#
# `.git/hooks/` is per-clone and not versioned, so a fresh clone has none of them. This copies the hooks
# this repository keeps in `tools/` into the clone's `.git/hooks/` and makes them executable. Run it once
# after cloning; CI repeats the same checks regardless, so skipping it costs a round trip, not coverage.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
hooks="$(git rev-parse --git-path hooks)"

install -d "$hooks"
for hook in pre-push-hook.sh; do
  name="${hook%-hook.sh}"
  install -m 0755 "$here/$hook" "$hooks/$name"
  echo "installed $hooks/$name"
done

echo "hooks installed; CI still runs the same gates, so this is a convenience rather than a gate."

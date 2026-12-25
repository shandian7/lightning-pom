#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

#
# Which gates a diff touches. Print the Maven invocations the change needs instead
# of always running all four, which on this tree is ten minutes plus a real MySQL.
#
# The mapping is a judgment, not a formula, and it errs toward running the gates
# the changed module feeds. It mirrors the "归属" (attribution) reasoning the
# handoff records by hand for every change: a JDBC change is not an input to the
# real-engine gate unless it touches SQL, and a docs change is only ever an input
# to the citation guard. The floors inside each gate still watch the ruler, so a
# mapping that under-reports is caught there, not here.
#
# Usage: tools/gates-needed.sh [base-ref]
#   base-ref defaults to the ref tools/format-ratchet-base.sh prints; the diff is base-ref...HEAD.
#   The gate commands it prints pass the same script to Spotless, so the diff base and the format
#   base cannot drift apart.
set -eu

base="${1:-$(bash tools/format-ratchet-base.sh 2>/dev/null)}"
changed="$(git diff --name-only "$base"...HEAD)"

need_standalone=0
need_cluster=0
need_realdb=0
need_ui=0
need_archtests=0

for f in $changed; do
  case "$f" in
    next-common/*)
      # The protocol frames, the core ports and the session handling all live in this one module now:
      # everything downstream recompiles and every contract re-runs.
      need_standalone=1; need_cluster=1; need_realdb=1 ;;
    next-runtime-io/*|next-service-clients/*)
      # Shared libraries used by several services: a change recompiles their consumers and can alter
      # transfer, internal-call or cross-service wire behaviour, so the full gate set applies.
      need_standalone=1; need_cluster=1; need_realdb=1; need_archtests=1 ;;
    next-platform-starter/*)
      need_standalone=1; need_cluster=1
      # The SQL lives in the Java adapters, not only in the migration files: they are the primary input to
      # the MySQL TCK, so any main-source change here needs the real engine.
      case "$f" in
        */src/main/*) need_realdb=1 ;;
      esac ;;
    next-agent/*|next-runner/*|next-contract-tests/*)
      need_standalone=1; need_cluster=1 ;;
    next-access-gateway/*)
      case "$f" in
        */src/main/resources/static/*|*/build/ui-src.stamp)
          # The slot and its stamp feed the frontend gate AND the architecture book: UiSlotFreshnessTest
          # recomputes the digest and UiContractFreshnessTest byte-compares the generated contract, and
          # neither is in the frontend gate's reactor (-pl next-access-gateway -am does not build it).
          need_ui=1; need_archtests=1 ;;
        *)
          need_standalone=1; need_cluster=1 ;;
      esac ;;
    next-identity-access/*|next-asset-operations/*|next-pipeline-build/*|next-aigc/*|next-observability/*|next-system-config/*|next-audit-service/*)
      need_standalone=1; need_cluster=1
      # Every service owns its own stores now, so a main-source change in one of them can change SQL:
      # the real engine is the only place that sees that statement run against InnoDB or PostgreSQL.
      case "$f" in
        */src/main/*) need_realdb=1 ;;
      esac ;;
    next-cloud-alibaba/*)
      need_cluster=1 ;;
    next-archtests/*)
      need_archtests=1 ;;
    next-dist/*)
      need_standalone=1 ;;
    ui/*)
      need_ui=1; need_archtests=1 ;;
    docs/*)
      need_archtests=1 ;;
    pom.xml|*/pom.xml)
      need_standalone=1; need_cluster=1 ;;
    .github/*|.workflow/*)
      # No build runs these, but the citation guard resolves the workflow file as a reference root and
      # carries a floor on it, so a rename or a move is a red in the architecture book.
      need_archtests=1 ;;
    *)
      need_standalone=1 ;;
  esac
done

echo "changed files: $(printf '%s\n' "$changed" | sed '/^$/d' | wc -l | tr -d ' ')"
if [ "$need_standalone" = 1 ]; then
  echo "standalone: ./mvnw -B -ntp clean verify -Dspotless.ratchetFrom=\"\$(bash tools/format-ratchet-base.sh)\""
fi
if [ "$need_cluster" = 1 ]; then
  echo "cluster:    ./mvnw -B -ntp -P cluster clean verify -Dspotless.ratchetFrom=\"\$(bash tools/format-ratchet-base.sh)\""
fi
if [ "$need_realdb" = 1 ]; then
  echo "real-db:    ./mvnw -B -ntp -pl :next-platform-starter,:next-access-gateway,:next-identity-access,:next-asset-operations,:next-pipeline-build,:next-system-config -am test \\"
  echo "              -Dlightningpom.test.mysql.url=... -Dlightningpom.test.mysql.username=... -Dlightningpom.test.mysql.password=..."
  echo "            ./mvnw -B -ntp -P cluster -pl :next-contract-tests -am verify \\"
  echo "              -Dspotless.ratchetFrom=\"\$(bash tools/format-ratchet-base.sh)\" \\"
  echo "              -Dlightningpom.test.mysql.url=<a NEW empty schema> ... (the cluster delivery's first boot)"
fi
if [ "$need_ui" = 1 ]; then
  echo "frontend:   (cd ui && pnpm install --frozen-lockfile) && ./mvnw -B -ntp -pl :next-access-gateway -am -P standalone,ui-tests test"
  echo "            (this gate drives a real headless Chrome; see ui/README.md for LIGHTNINGPOM_E2E_CHROME)"
fi
if [ "$need_archtests" = 1 ]; then
  echo "archtests:  ./mvnw -B -ntp -pl next-archtests -am test"
fi
if [ "$need_standalone" = 0 ] && [ "$need_cluster" = 0 ] && [ "$need_realdb" = 0 ] && [ "$need_ui" = 0 ] && [ "$need_archtests" = 0 ]; then
  echo "no gate matched the diff"
fi

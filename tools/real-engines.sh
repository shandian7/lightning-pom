#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# Reproducible real-engine gates. Each subcommand runs the exact tests that the default
# gates visibly skip; none of them mutates the repository or starts an engine for you.
# Supply the endpoints below (the GitHub real-engines workflow supplies them as service
# containers) so a local run and a hosted run execute the same commands.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MVN="${MVN:-$ROOT/mvnw}"

MYSQL_URL="${LIGHTNINGPOM_TEST_MYSQL_URL:-jdbc:mysql://127.0.0.1:3306/lightningpom?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC}"
MYSQL_USER="${LIGHTNINGPOM_TEST_MYSQL_USER:-root}"
MYSQL_PASSWORD="${LIGHTNINGPOM_TEST_MYSQL_PASSWORD:-root}"
POSTGRESQL_URL="${LIGHTNINGPOM_TEST_POSTGRESQL_URL:-jdbc:postgresql://127.0.0.1:5432/lightningpom}"
POSTGRESQL_USER="${LIGHTNINGPOM_TEST_POSTGRESQL_USER:-pz}"
POSTGRESQL_PASSWORD="${LIGHTNINGPOM_TEST_POSTGRESQL_PASSWORD:-}"
RATCHET="$(cd "$ROOT" && bash tools/format-ratchet-base.sh)"

# The dialect suites no longer sit in one adapter module. The JDBC adapter suite moved into
# next-platform-starter with the migrations, and every store that speaks SQL now lives in the service
# that owns it - the pipeline stores are in next-pipeline-build, the transfer ledger in
# next-asset-operations, and so on. A gate that named a single module would keep running and quietly
# cover a fraction of what it covered before the split, which is worse than a gate that is red.
DIALECT_MODULES=":next-platform-starter,:next-access-gateway,:next-identity-access,:next-asset-operations,:next-pipeline-build,:next-system-config"
# The third dialect is narrower on purpose: these are the modules that carry a PostgreSQL-conditional
# suite, and the ones that do not are not pretending to be covered.
POSTGRESQL_MODULES=":next-platform-starter,:next-pipeline-build,:next-contract-tests"

mysql_gate() {
  cd "$ROOT"
  "$MVN" -B -ntp -pl "$DIALECT_MODULES" -am test \
    -Dlightningpom.test.mysql.url="$MYSQL_URL" \
    -Dlightningpom.test.mysql.username="$MYSQL_USER" \
    -Dlightningpom.test.mysql.password="$MYSQL_PASSWORD"
  # The profile is load-bearing here, not decoration: the MySQL driver lives in the test scope of the
  # modules that hold a MySQL-conditional suite, and a contract run that reaches
  # MysqlCommandBatchDispatcherTest without it fails on "No suitable driver" the moment the URL is set
  # rather than skipping. The contract module also carries the cluster-delivery face the deleted
  # control plane used to hold, and its -am builds every service those tests need.
  "$MVN" -B -ntp -Pcluster -pl :next-contract-tests -am verify \
    -Dlightningpom.test.mysql.url="$MYSQL_URL" \
    -Dlightningpom.test.mysql.username="$MYSQL_USER" \
    -Dlightningpom.test.mysql.password="$MYSQL_PASSWORD" \
    -Dspotless.ratchetFrom="$RATCHET"
}

# The third dialect's real engine. The cluster-profile suites still name their engine through the
# MySQL properties - an honest boundary recorded in docs/QUALITY-BASELINE.md, not a silent skip:
# what this gate exercises on PostgreSQL is the whole dialect surface (the terminal-state baseline,
# the CHECK and identity-key guarantees, the audit chain, every store's PG branch).
postgres_gate() {
  cd "$ROOT"
  "$MVN" -B -ntp -pl "$POSTGRESQL_MODULES" -am test \
    -Dlightningpom.test.postgresql.url="$POSTGRESQL_URL" \
    -Dlightningpom.test.postgresql.username="$POSTGRESQL_USER" \
    -Dlightningpom.test.postgresql.password="$POSTGRESQL_PASSWORD"
}

browser_gate() {
  cd "$ROOT/ui"
  pnpm install --frozen-lockfile
  cd "$ROOT"
  if [ -z "${LIGHTNINGPOM_E2E_BASE:-}" ]; then
    # The split delivery's login, transfer and terminal routes belong to the services behind the
    # gateway, not to the edge process alone. Drive the browser against the real composed delivery.
    export LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_REQUIRE_PASSWORD_CHANGE=false
    export LIGHTNINGPOM_ADMIN_LOGIN=ui_e2e_admin
    export LIGHTNINGPOM_ADMIN_PASSWORD=ui-e2e-secret-long
    export LIGHTNINGPOM_PIPELINE_GRAPH_EDITOR_ENABLED=true
    export LIGHTNINGPOM_E2E_BASE="http://127.0.0.1:${LIGHTNINGPOM_PORT:-18081}"
    docker build -t lightningpom:local .
    docker compose -f compose.yaml up -d
    trap 'docker compose -f compose.yaml down -v' EXIT
    for attempt in $(seq 1 90); do
      if curl -fsS "${LIGHTNINGPOM_E2E_BASE}/actuator/health" >/dev/null 2>&1; then
        break
      fi
      sleep 1
    done
  fi
  # The built console travels inside the access gateway's jar: that is where the SPA slot and the
  # ui-tests profile live after the split.
  "$MVN" -B -ntp -pl :next-access-gateway -am -Pstandalone,ui-tests test
}

nacos_gate() {
  : "${LIGHTNINGPOM_NACOS_ADDR:?set LIGHTNINGPOM_NACOS_ADDR to a reachable Nacos 3 endpoint}"
  : "${LIGHTNINGPOM_NACOS_NAMESPACE:?set LIGHTNINGPOM_NACOS_NAMESPACE to a namespace this run may write}"
  cd "$ROOT"
  # The shipped import's placeholder wants a bare host:port, and so does the probe the test publishes through
  # (`http://$addr/nacos/v3/admin/cs/config`). A repository variable configured as a full URL would be read
  # twice with the prefix duplicated, so normalise once here and hand both consumers the same value.
  LIGHTNINGPOM_NACOS_ADDR="${LIGHTNINGPOM_NACOS_ADDR#*://}"
  LIGHTNINGPOM_NACOS_ADDR="${LIGHTNINGPOM_NACOS_ADDR%%/*}"
  export LIGHTNINGPOM_NACOS_ADDR
  # The class is tagged cluster-delivery, which the cluster profile excludes by default; without the two
  # overrides this job selected nothing and "passed" having never contacted Nacos.
  "$MVN" -B -ntp -Pcluster -pl :next-access-gateway -am test \
    -Dtest=ClusterConfigOnNacosTest \
    -Dsurefire.failIfNoSpecifiedTests=false \
    -Dgroups=cluster-delivery \
    -DexcludedGroups= \
    -Dlightningpom.test.nacos.enabled=true \
    -Dspring.cloud.nacos.config.server-addr="$LIGHTNINGPOM_NACOS_ADDR" \
    -Dspring.cloud.nacos.config.namespace="$LIGHTNINGPOM_NACOS_NAMESPACE" \
    -Dspotless.ratchetFrom="$RATCHET"
}

docker_gate() {
  cd "$ROOT"
  "$MVN" -B -ntp -pl :next-agent -am test \
    -Dtest=DockerRealEngineTest \
    -Dsurefire.failIfNoSpecifiedTests=false \
    -Dlightningpom.test.docker=true \
    -Dlightningpom.test.docker.image="${LIGHTNINGPOM_TEST_DOCKER_IMAGE:-alpine:latest}" \
    -Dspotless.ratchetFrom="$RATCHET"
}

svn_gate() {
  cd "$ROOT"
  "$MVN" -B -ntp -pl :next-runner -am test \
    -Dtest=SvnRealEngineTest \
    -Dsurefire.failIfNoSpecifiedTests=false \
    -Dspotless.ratchetFrom="$RATCHET"
}

usage() {
  echo "usage: bash tools/real-engines.sh {mysql|postgres|browser|nacos|docker|svn|all}" >&2
  exit 2
}

case "${1:-}" in
  mysql) mysql_gate ;;
  postgres) postgres_gate ;;
  browser) browser_gate ;;
  nacos) nacos_gate ;;
  docker) docker_gate ;;
  svn) svn_gate ;;
  all) mysql_gate; postgres_gate; browser_gate; nacos_gate; docker_gate; svn_gate ;;
  *) usage ;;
esac

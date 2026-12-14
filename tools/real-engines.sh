#!/usr/bin/env bash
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

mysql_gate() {
  cd "$ROOT"
  "$MVN" -B -ntp -pl :next-infra-jdbc -am test \
    -Dlightningpom.test.mysql.url="$MYSQL_URL" \
    -Dlightningpom.test.mysql.username="$MYSQL_USER" \
    -Dlightningpom.test.mysql.password="$MYSQL_PASSWORD"
  "$MVN" -B -ntp -Pcluster -pl :next-control-plane -am verify \
    -Dlightningpom.test.mysql.url="$MYSQL_URL" \
    -Dlightningpom.test.mysql.username="$MYSQL_USER" \
    -Dlightningpom.test.mysql.password="$MYSQL_PASSWORD" \
    -Dspotless.ratchetFrom="$RATCHET"
  # The profile is load-bearing here, not decoration: the MySQL driver lives in next-control-plane's
  # cluster-profile test scope, and a contract run that reaches MysqlCommandBatchDispatcherTest without it
  # fails on "No suitable driver" the moment the URL is set rather than skipping.
  "$MVN" -B -ntp -Pcluster -pl :next-contract-tests -am verify \
    -Dlightningpom.test.mysql.url="$MYSQL_URL" \
    -Dlightningpom.test.mysql.username="$MYSQL_USER" \
    -Dlightningpom.test.mysql.password="$MYSQL_PASSWORD" \
    -Dspotless.ratchetFrom="$RATCHET"
}

# The third dialect's real engine. The cluster-profile suites still name their engine through the
# MySQL properties - an honest boundary recorded in docs/QUALITY-BASELINE.md, not a silent skip:
# what this gate exercises on PostgreSQL is the whole next-infra-jdbc surface (the terminal-state
# baseline, the CHECK and identity-key guarantees, the audit chain, every store's PG branch).
postgres_gate() {
  cd "$ROOT"
  "$MVN" -B -ntp -pl :next-infra-jdbc -am test \
    -Dlightningpom.test.postgresql.url="$POSTGRESQL_URL" \
    -Dlightningpom.test.postgresql.username="$POSTGRESQL_USER" \
    -Dlightningpom.test.postgresql.password="$POSTGRESQL_PASSWORD"
}

browser_gate() {
  cd "$ROOT/ui"
  pnpm install --frozen-lockfile
  cd "$ROOT"
  "$MVN" -B -ntp -pl :next-control-plane -am -Pstandalone,ui-tests test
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
  "$MVN" -B -ntp -Pcluster -pl :next-control-plane -am test \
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

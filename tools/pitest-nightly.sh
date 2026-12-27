#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

#
# Nightly mutation-testing sweep (P1-7). Mutation testing is opt-in and slow on purpose: it runs the
# tests once per surviving mutant, so it never sits on the push path. This script bounds the sweep to
# three packages where a behaviour change is a security or orchestration defect - core authorization,
# the MCP SSRF guard, and pipeline expression/graph validation - and fails when test strength falls
# below tools/pitest-baseline.tsv.
#
# Run locally:
#   bash tools/pitest-nightly.sh
#   PITEST_MAVEN_ARGS="-o -B -ntp" bash tools/pitest-nightly.sh     # with an already warm ~/.m2
#
# Extra arguments are passed through to ./mvnw (for example -s tools/maven-settings.xml).
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"

read -r -a maven_args <<<"${PITEST_MAVEN_ARGS:--B -ntp}"
extra_args=("$@")
log_dir="$root/target/pitest-nightly"
mkdir -p "$log_dir"

run_scope() {
  local scope="$1" module="$2" classes="$3" tests="$4"
  local log="$log_dir/$scope.log"
  echo "== PIT $scope ($module)"
  # Compile the module and its reactor dependencies first: the mutationCoverage goal is invoked
  # directly and does not run an earlier lifecycle phase, so a fresh checkout has no classes yet.
  if ! ./mvnw "${maven_args[@]}" ${extra_args[@]+"${extra_args[@]}"} -pl ":$module" -am test-compile \
      -DskipTests -Dspotless.check.skip=true >"$log" 2>&1; then
    echo "compilation for $scope failed; tail of $log:" >&2
    tail -80 "$log" >&2
    return 1
  fi
  if ! ./mvnw "${maven_args[@]}" ${extra_args[@]+"${extra_args[@]}"} -P pitest -pl ":$module" \
      org.pitest:pitest-maven:mutationCoverage \
      -DtargetClasses="$classes" \
      -DtargetTests="$tests" \
      -DoutputFormats="HTML,XML" \
      -DtimestampedReports=false >>"$log" 2>&1; then
    echo "PIT run for $scope failed; tail of $log:" >&2
    tail -120 "$log" >&2
    return 1
  fi
  grep -E "^>> (Generated|Line Coverage|Mutations with no coverage)" "$log" | tail -3 || true
}

run_scope core-security next-common \
  'com.lightningpom.core.security.*' \
  'com.lightningpom.core.security.*Test'

run_scope mcp-network-guard next-aigc \
  'com.lightningpom.ai.controlplane.mcp.client.McpNetworkGuard*,com.lightningpom.ai.controlplane.mcp.client.GuardedDnsResolver*' \
  'com.lightningpom.ai.controlplane.mcp.client.McpNetworkGuardTest'

run_scope pipeline-expressions-graph next-pipeline-build \
  'com.lightningpom.pipeline.core.pipeline.PipelineExpression*,com.lightningpom.pipeline.core.pipeline.PipelineGraphValidator,com.lightningpom.pipeline.core.pipeline.PipelineStageValidator,com.lightningpom.pipeline.core.pipeline.PipelineStageOrchestrationValidator,com.lightningpom.pipeline.core.pipeline.PipelineDefinitionOptionsValidator,com.lightningpom.pipeline.core.pipeline.PipelineSubPipelineValidator,com.lightningpom.pipeline.core.pipeline.PipelineValidator' \
  'com.lightningpom.pipeline.core.pipeline.*Test'

node tools/pitest-summary.mjs

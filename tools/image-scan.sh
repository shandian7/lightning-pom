#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

#
# Container image vulnerability gate (P0-1 supply-chain hardening).
#
# Builds the shipped Dockerfile image (or scans an existing IMAGE_REF) and fails on any HIGH or
# CRITICAL package vulnerability. Trivy is pinned by image digest so the scanner cannot move
# underneath the gate; the vulnerability DB is cached under ~/.cache/trivy between runs. The same
# command runs in GitHub Actions (.github/workflows/security.yml) and locally, e.g.
#
#   bash tools/image-scan.sh
#   IMAGE_REF=lightningpom:local bash tools/image-scan.sh --skip-build
#
# Set TRIVY_IMAGE to test a newer pinned digest; a floating tag is deliberately not the default.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
trivy_image="${TRIVY_IMAGE:-aquasec/trivy@sha256:6c905f47039ccead7e05e9c452b9a880e02d5a410d7eb6b70fa71fd9f7f54a36}"
trivy_db_repository="${TRIVY_DB_REPOSITORY:-public.ecr.aws/aquasecurity/trivy-db:2}"
image_ref="${IMAGE_REF:-lightningpom:security-scan}"
report_dir="$root/work/image-scan"
cache_dir="${TRIVY_CACHE_DIR:-$HOME/.cache/trivy}"
skip_build=0

for arg in "$@"; do
  case "$arg" in
    --skip-build) skip_build=1 ;;
    *) echo "unknown argument: $arg" >&2; exit 2 ;;
  esac
done

if [ "$skip_build" != 1 ]; then
  echo "building $image_ref from Dockerfile"
  docker build --build-arg MAVEN_PROFILES=standalone -t "$image_ref" "$root"
fi

mkdir -p "$report_dir" "$cache_dir"
run_trivy() {
  docker run --rm \
    -e TRIVY_DB_REPOSITORY="$trivy_db_repository" \
    -v /var/run/docker.sock:/var/run/docker.sock \
    -v "$cache_dir:/root/.cache/trivy" \
    -v "$report_dir:/output" \
    "$trivy_image" image --scanners vuln --severity HIGH,CRITICAL "$@"
}

echo "scanning $image_ref for HIGH/CRITICAL vulnerabilities with $trivy_image"
# The JSON report is the audit evidence; the table pass is the actual gate. Both hit the same
# vulnerability DB cache, so the second pass is cheap and prints the findings that caused a failure.
run_trivy --format json --output /output/trivy.json "$image_ref"
run_trivy --exit-code 1 "$image_ref"
echo "image scan passed: 0 HIGH/CRITICAL findings; evidence at $report_dir/trivy.json"

#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# Builds the release SBOM: one CycloneDX document for the whole reactor, written beside the packages it
# describes.
#
#   tools/sbom.sh [output-dir]
#
# The document is an aggregate BOM, not a per-module one: the plugin walks the reactor and records every
# module plus every resolved dependency with its purl, licence and hashes, which is the list a customer's
# scanner reads. It is opt-in rather than bound to `package` on purpose - the four default gates must not
# need a plugin download, so the release script is the only caller.
#
# The checks below are the difference between "a file exists" and "the SBOM is usable": a document that
# parsed but named only some of the delivered components, or dropped the purl every consumer keys on,
# would sail through a size check. The floors are measured, not aspirational - the first real build of
# this reactor produced 119 components and 15 modules.
#
# It needs python3 (JSON validation) and a network or warm Maven cache for the plugin on first use.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
out_dir="${1:-$root/target}"
plugin_version="$(awk -F'[<>]' '/<cyclonedx-maven-plugin.version>/{print $3; exit}' "$root/pom.xml")"
version="$(awk -F'[<>]' '/<version>/{print $3; exit}' "$root/pom.xml")"
name="lightningpom-$version.cdx.json"

if [ -z "$plugin_version" ]; then
  echo "[sbom] the root pom names no cyclonedx-maven-plugin.version" >&2
  exit 1
fi
if ! command -v python3 >/dev/null 2>&1; then
  echo "[sbom] python3 is required to validate the document" >&2
  exit 2
fi
mkdir -p "$out_dir"

echo "[sbom] reactor $version, plugin $plugin_version"
( cd "$root" && ./mvnw -B -ntp -q -DskipTests -Dspotless.check.skip=true \
    "org.cyclonedx:cyclonedx-maven-plugin:$plugin_version:makeAggregateBom" \
    -DoutputFormat=json -DoutputName="lightningpom-$version.cdx" )

generated="$root/target/lightningpom-$version.cdx.json"
[ -f "$generated" ] || { echo "[sbom] the plugin wrote no $generated" >&2; exit 1; }
if [ "$generated" != "$out_dir/$name" ]; then
  cp "$generated" "$out_dir/$name"
fi

python3 - "$out_dir/$name" "$version" <<'PY'
import json
import sys

path, version = sys.argv[1], sys.argv[2]
document = json.load(open(path, encoding="utf-8"))
problems = []

spec = document.get("specVersion", "")
if not spec.startswith("1."):
    problems.append(f"specVersion is '{spec}', not CycloneDX 1.x")

bom_version = (document.get("metadata", {}).get("component") or {}).get("version")
if bom_version != version:
    problems.append(f"metadata version is '{bom_version}', the reactor is {version}")

components = document.get("components", [])
if len(components) < 100:
    problems.append(f"only {len(components)} components, below the 100 this reactor resolves")

no_purl = [c.get("name", "?") for c in components if not c.get("purl")]
if no_purl:
    problems.append(f"components without a purl: {no_purl[:5]}")

purls = {c.get("purl", "") for c in components}
delivered = [
    "next-access-gateway",
    "next-identity-access",
    "next-asset-operations",
    "next-pipeline-build",
    "next-aigc",
    "next-observability",
    "next-system-config",
    "next-audit-service",
    "next-agent",
    "next-runner",
]
missing = [m for m in delivered if not any(f"/{m}@" in p for p in purls)]
if missing:
    problems.append(f"the delivered components are absent: {missing}")

if problems:
    sys.exit("[sbom] unusable document: " + "; ".join(problems))

print(f"[sbom] {path}: spec={spec} components={len(components)} version={version}")
PY

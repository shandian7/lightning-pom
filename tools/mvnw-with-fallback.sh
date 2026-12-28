#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

#
# Runs ./mvnw with a Maven settings file chosen for the current network.
#
# The CI pipelines pass `-s tools/maven-settings.xml` (the Aliyun Central proxy) explicitly so
# their command lists stay identical. Local contributors outside mainland China may reach Central
# faster than the mirror, or may be behind a firewall that blocks the mirror. This helper probes
# the mirror once before Maven starts and picks one of two settings files:
#
#   tools/maven-settings.xml          Aliyun public mirror of Central
#   tools/maven-settings-central.xml  direct Maven Central, no mirrors
#
# Override with LIGHTNINGPOM_MAVEN_MIRROR=aliyun|central|auto (default auto).
# Override the probe timeout with LIGHTNINGPOM_MAVEN_PROBE_TIMEOUT (default 4 seconds).
#
# Usage: bash tools/mvnw-with-fallback.sh -B -ntp clean verify -Pstandalone
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
mode="${LIGHTNINGPOM_MAVEN_MIRROR:-auto}"
timeout="${LIGHTNINGPOM_MAVEN_PROBE_TIMEOUT:-4}"
probe_url="https://maven.aliyun.com/repository/public/org/apache/maven/maven-parent/39/maven-parent-39.pom"

case "$mode" in
  aliyun)
    settings="$root/tools/maven-settings.xml"
    ;;
  central)
    settings="$root/tools/maven-settings-central.xml"
    ;;
  auto)
    if command -v curl >/dev/null 2>&1 \
        && curl -fsSI -o /dev/null --max-time "$timeout" "$probe_url" >/dev/null 2>&1; then
      settings="$root/tools/maven-settings.xml"
    else
      settings="$root/tools/maven-settings-central.xml"
      echo "[maven-settings] mirror unreachable or curl unavailable; using direct Maven Central" >&2
    fi
    ;;
  *)
    echo "[maven-settings] unknown LIGHTNINGPOM_MAVEN_MIRROR='$mode' (expected auto, aliyun or central)" >&2
    exit 2
    ;;
esac

exec "$root/mvnw" -s "$settings" "$@"

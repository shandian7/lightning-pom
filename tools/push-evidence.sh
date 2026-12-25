#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# Binds a green push to the commit that produced it.
#
#   tools/push-evidence.sh [--out <dir>]
#
# The release side already attests "which commit made these packages" (tools/release-attest.sh). The push
# side had no equivalent: a green pipeline was a log you could scroll past, not a document tied to a SHA.
# This reads what the gates left on disk - surefire/failsafe reports and the JaCoCo CSV - and writes
# work/gate-logs/push-<short-sha>/evidence.json beside them:
#
#   * source.commit / branch / tree  - the exact commit the numbers describe;
#   * tests[]  - per module, the Tests-run/Failures/Errors/Skipped totals from the reports;
#   * coverage[] - per module, line coverage computed from target/site/jacoco/jacoco.csv;
#   * routes   - the controller mapping count, so the API surface is part of the same evidence;
#   * sbom     - name and sha256 when a dependency document exists in dist/.
#
# It deliberately records only what it can read: a gate that did not run leaves no report, and a failed
# step never reaches this script because the shell stops first. `PUSH_EVIDENCE_GATES` names the gates this
# invocation completed (comma-separated); blank means "whatever the artefacts show".
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
out_root="$root/work/gate-logs"
while [ "$#" -gt 0 ]; do
  case "$1" in
    --out) out_root="$2"; shift 2 ;;
    *) echo "[push-evidence] unknown option: $1" >&2; exit 2 ;;
  esac
done

commit="$(git -C "$root" rev-parse HEAD 2>/dev/null || true)"
[ -n "$commit" ] || { echo "[push-evidence] not a git checkout: no commit to bind" >&2; exit 1; }
case "$commit" in
  *[!0-9a-f]*) echo "[push-evidence] HEAD is not a 40-hex SHA: $commit" >&2; exit 1 ;;
esac
[ "${#commit}" -eq 40 ] || { echo "[push-evidence] HEAD is not a full SHA: $commit" >&2; exit 1 ; }

branch="$(git -C "$root" rev-parse --abbrev-ref HEAD 2>/dev/null || echo detached)"
tree="clean"
[ -n "$(git -C "$root" status --porcelain 2>/dev/null)" ] && tree="dirty"

version="$(awk -F'[<>]' '/<version>/{print $3; exit}' "$root/pom.xml")"
out_dir="$out_root/push-${commit:0:7}"
mkdir -p "$out_dir"

gates="${PUSH_EVIDENCE_GATES:-}"
jdk="$(java -version 2>&1 | head -1 | tr -d '"' || echo unknown)"
maven="$(cd "$root" && ./mvnw -v 2>/dev/null | head -1 | tr -d '"' || echo unknown)"
host="$(uname -srm)"
built_at="$(date -u +%Y-%m-%dT%H:%M:%SZ)"

PUSH_EVIDENCE_OUT="$out_dir/evidence.json" \
PUSH_EVIDENCE_ROOT="$root" \
PUSH_EVIDENCE_VERSION="$version" \
PUSH_EVIDENCE_COMMIT="$commit" \
PUSH_EVIDENCE_BRANCH="$branch" \
PUSH_EVIDENCE_TREE="$tree" \
PUSH_EVIDENCE_GATES="$gates" \
PUSH_EVIDENCE_JDK="$jdk" \
PUSH_EVIDENCE_MAVEN="$maven" \
PUSH_EVIDENCE_HOST="$host" \
PUSH_EVIDENCE_BUILT_AT="$built_at" \
python3 - <<'PY'
import csv
import glob
import hashlib
import json
import os
import re
from pathlib import Path

root = Path(os.environ["PUSH_EVIDENCE_ROOT"])
out = Path(os.environ["PUSH_EVIDENCE_OUT"])

REPORT = re.compile(r"Tests run: (\d+), Failures: (\d+), Errors: (\d+), Skipped: (\d+)")
MAPPING = re.compile(r"@(?:Get|Post|Put|Delete|Patch)Mapping\b")


def tests():
    modules = {}
    for pattern in ("surefire-reports", "failsafe-reports"):
        for report in root.glob(f"*/target/{pattern}/*.txt"):
            text = report.read_text(encoding="utf-8", errors="replace")
            match = REPORT.search(text)
            if not match:
                continue
            entry = modules.setdefault(
                report.parents[1].parent.name,
                {"tests": 0, "failures": 0, "errors": 0, "skipped": 0},
            )
            entry["tests"] += int(match.group(1))
            entry["failures"] += int(match.group(2))
            entry["errors"] += int(match.group(3))
            entry["skipped"] += int(match.group(4))
    return sorted(
        [{"module": name, **values} for name, values in modules.items()],
        key=lambda item: item["module"],
    )


def coverage():
    modules = []
    for csv_path in sorted(root.glob("*/target/site/jacoco/jacoco.csv")):
        missed = covered = 0
        with csv_path.open(newline="", encoding="utf-8") as handle:
            for row in csv.DictReader(handle):
                missed += int(row["LINE_MISSED"])
                covered += int(row["LINE_COVERED"])
        total = missed + covered
        modules.append(
            {
                "module": csv_path.parents[3].name,
                "lines": total,
                "coveredLines": covered,
                "lineRatio": round(covered / total, 4) if total else None,
            }
        )
    return modules


def routes():
    # The controllers moved into the services that own them, one directory per service, so the
    # evidence counts the whole set rather than one module's slice of it.
    total = 0
    for directory in root.glob("next-*/src/main/java/com/lightningpom/*/controlplane/controller"):
        total += sum(
            len(MAPPING.findall(path.read_text(encoding="utf-8")))
            for path in directory.glob("*Controller.java")
        )
    return total


def digest(path):
    sha = hashlib.sha256()
    with path.open("rb") as handle:
        for block in iter(lambda: handle.read(1024 * 1024), b""):
            sha.update(block)
    return sha.hexdigest()


def sboms():
    found = []
    for candidate in sorted(root.glob("dist/lightningpom-*.cdx.json")) + sorted(root.glob("target/lightningpom-*.cdx.json")):
        found.append({"name": candidate.name, "sha256": digest(candidate)})
    return found


document = {
    "schema": 1,
    "product": "lightningpom",
    "version": os.environ["PUSH_EVIDENCE_VERSION"],
    "source": {
        "commit": os.environ["PUSH_EVIDENCE_COMMIT"],
        "branch": os.environ["PUSH_EVIDENCE_BRANCH"],
        "tree": os.environ["PUSH_EVIDENCE_TREE"],
    },
    "builder": {
        "jdk": os.environ["PUSH_EVIDENCE_JDK"],
        "maven": os.environ["PUSH_EVIDENCE_MAVEN"],
        "host": os.environ["PUSH_EVIDENCE_HOST"],
        "builtAt": os.environ["PUSH_EVIDENCE_BUILT_AT"],
    },
    "gates": [gate.strip() for gate in os.environ["PUSH_EVIDENCE_GATES"].split(",") if gate.strip()],
    "tests": tests(),
    "coverage": coverage(),
    "routes": {"controllerMappings": routes()},
    "sbom": sboms(),
}

out.write_text(json.dumps(document, indent=2, sort_keys=True) + "\n", encoding="utf-8")
totals = {
    key: sum(item[key] for item in document["tests"])
    for key in ("tests", "failures", "errors", "skipped")
}
print(
    f"[push-evidence] {out}: commit {document['source']['commit'][:7]}"
    f" tree {document['source']['tree']} tests {totals}"
    f" routes {document['routes']['controllerMappings']} coverage-modules {len(document['coverage'])}"
)
PY

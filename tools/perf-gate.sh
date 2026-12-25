#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

#
# The perf gate: run the JMH benchmarks, compare them with next-archtests/perf-baseline.tsv, and say which
# path drifted. D-1=A: the comparison is a trend with a per-row margin, and a 10x run is a disaster that reds
# whatever the margin says. The gate never enforces an absolute nanosecond budget.
#
# Usage:
#   tools/perf-gate.sh            compare the current run with the baseline
#   tools/perf-gate.sh --update   record this run as the new baseline (measurement only, no comparison)
#
# The nightly job runs the first form; a change that intends to move a number runs --update in the same
# change and says why in the ledger.
set -euo pipefail
cd "$(dirname "$0")/.."

./mvnw -B -ntp -q -pl next-archtests -am \
    -Dtest=PerfRunTest \
    -Dsurefire.failIfNoSpecifiedTests=false \
    -Dlightningpom.perf.run=true \
    -Dspotless.check.skip=true \
    test

python3 - "$@" <<'PY'
import json
import sys

UPDATE = "--update" in sys.argv[1:]
RESULT = "next-archtests/target/jmh-result.json"
BASELINE = "next-archtests/perf-baseline.tsv"

with open(RESULT, encoding="utf-8") as handle:
    rows = json.load(handle)
scores = {
    row["benchmark"]: (row["primaryMetric"]["score"], row["primaryMetric"]["scoreUnit"]) for row in rows
}

if UPDATE:
    with open(BASELINE, "w", encoding="utf-8") as handle:
        handle.write("# perf: the recorded perf baseline for the benchmarks in next-archtests' bench package.\n")
        handle.write("# Regenerate with tools/perf-gate.sh --update (it runs JMH and writes the scores).\n")
        handle.write("# benchmark\tscore\tunit\tmargin_percent\n")
        for name, (score, unit) in sorted(scores.items()):
            handle.write(f"{name}\t{score:.6f}\t{unit}\t30\n")
    print(f"[perf] recorded {len(scores)} benchmarks in {BASELINE}")
    sys.exit(0)

baseline = {}
with open(BASELINE, encoding="utf-8") as handle:
    for line in handle:
        if line.startswith("#") or not line.strip():
            continue
        name, score, unit, margin = line.rstrip("\n").split("\t")
        baseline[name] = (float(score), unit, float(margin))

problems = []
for name, (score, unit) in sorted(scores.items()):
    if name not in baseline:
        problems.append(f"{name}: no baseline row - run tools/perf-gate.sh --update and say why in the ledger")
        continue
    base, base_unit, margin = baseline[name]
    if unit != base_unit:
        problems.append(f"{name}: unit changed from {base_unit} to {unit}")
        continue
    drift = (score - base) / base * 100.0
    disaster = score > base * 10
    slow = drift > margin
    verdict = "DISASTER" if disaster else ("SLOW" if slow else "OK")
    print(
        f"[perf] {name} score={score:.4f}{unit} baseline={base:.4f}{base_unit} "
        f"drift={drift:+.1f}% margin={margin:.0f}% verdict={verdict}"
    )
    if disaster:
        problems.append(f"{name}: DISASTER, {drift:+.1f}% against the baseline (more than 10x)")
    elif slow:
        problems.append(f"{name}: SLOW, {drift:+.1f}% against the baseline (margin {margin:.0f}%)")

for name in baseline:
    if name not in scores:
        problems.append(f"{name}: registered in the baseline but the run produced no score")

if problems:
    print("FAIL: " + "; ".join(problems))
    sys.exit(1)
print(f"[perf] all {len(scores)} benchmarks within margin")
PY

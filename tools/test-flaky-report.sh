#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

#
# Post-gate flaky and slow-test tracker, reading the surefire/failsafe XML already produced by the
# standalone and cluster verifications. No test is re-run and no gate is relaxed: this turns the
# rerun counters Maven already writes into a visible, comparable signal so a test that passes only
# on its second attempt cannot stay invisible in a green build.
#
# A flaky test is reported, not failed: the underlying race still needs a code fix (see the cluster
# port and Awaitility hardening in the quality baseline), and blocking the whole push on a single
# rerun would hide regressions behind retries. The summary is appended to GITHUB_STEP_SUMMARY when
# the GitHub runner provides it.
#
# Usage: bash tools/test-flaky-report.sh
set -euo pipefail

root="$(git rev-parse --show-toplevel 2>/dev/null || pwd)"
cd "$root"

python3 - <<'PY'
import glob
import os
import xml.etree.ElementTree as ET

reports = sorted(glob.glob("next-*/target/surefire-reports/TEST-*.xml")
                 + glob.glob("next-*/target/failsafe-reports/TEST-*.xml"))
if not reports:
    print("[test-flaky] no surefire/failsafe XML reports found; run verify first")
    raise SystemExit(0)

flaky = []
total = 0
failures = 0
errors = 0
skipped = 0
slowest = []
for path in reports:
    try:
        suite = ET.parse(path).getroot()
    except ET.ParseError:
        continue
    module = path.split("/", 1)[0]
    total += int(suite.get("tests", "0"))
    failures += int(suite.get("failures", "0"))
    errors += int(suite.get("errors", "0"))
    skipped += int(suite.get("skipped", "0"))
    elapsed = float(suite.get("time", "0") or "0")
    if elapsed > 0:
        slowest.append((elapsed, module, suite.get("name", "")))
    for case in suite.findall("testcase"):
        reruns = int(case.get("rerunFailingTestsCount", "0") or "0")
        has_flaky = any(child.tag in ("flakyFailure", "flakyError", "rerunFailure", "rerunError")
                        for child in case)
        if reruns > 0 or has_flaky:
            flaky.append((module, suite.get("name", ""), case.get("name", ""), reruns))

lines = [
    "[test-flaky] reports=%d tests=%d failures=%d errors=%d skipped=%d"
    % (len(reports), total, failures, errors, skipped),
    "[test-flaky] flaky tests=%d" % len(flaky),
]
for module, suite, case, reruns in flaky:
    lines.append("  %s :: %s :: %s (reruns=%d)" % (module, suite, case, reruns))
lines.append("[test-flaky] slowest suites:")
for elapsed, module, suite in sorted(slowest, reverse=True)[:10]:
    lines.append("  %8.2fs  %-24s %s" % (elapsed, module, suite))
print("\n".join(lines))

summary = os.environ.get("GITHUB_STEP_SUMMARY")
if summary:
    with open(summary, "a", encoding="utf-8") as out:
        out.write("## Test stability\n\n")
        out.write("Reports: %d, tests: %d, failures: %d, errors: %d, skipped: %d\n\n"
                  % (len(reports), total, failures, errors, skipped))
        out.write("Flaky tests: %d\n\n" % len(flaky))
        for module, suite, case, reruns in flaky:
            out.write("- `%s :: %s :: %s` (reruns=%d)\n" % (module, suite, case, reruns))
        if not flaky:
            out.write("None detected in the latest verify run.\n")
PY

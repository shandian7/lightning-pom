/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The module bundle floor is the average over every package in a module, so a core security or
 * authorization package can lose ten points while the module reading stays flat. This inventory adds a
 * second, independent floor per package for the core security, authorization, identity, MCP and
 * orchestration packages, recorded in {@code package-coverage-floors.tsv}.
 *
 * <p>The floors are derived the same way as the module floors: the recorded reading minus two points,
 * truncated to two decimals. Readings are taken from the JaCoCo CSV each module writes during
 * {@code verify}; on 2026-12-27 the standalone and cluster readings agreed to two decimals for every
 * row. A clean reactor has no report yet, so the report assertion is report-only there, while the
 * baseline, derivation and package-existence checks always run. The module-level JaCoCo check stays
 * the gate that runs unconditionally.
 */
class PackageCoverageFloorInventoryTest {

    private static final String BASELINE = "package-coverage-floors.tsv";

    /** Two points, the gap every floor keeps under the reading it judges. */
    private static final BigDecimal GAP = new BigDecimal("0.02");

    /**
     * The packages the review named as requiring an independent floor. Losing a row for one of these
     * would silently turn the per-package claim back into a module average, so their presence is
     * pinned here.
     */
    private static final Set<String> REQUIRED = Set.of(
            "next-common:com.lightningpom.core.security",
            "next-common:com.lightningpom.core.usecase",
            "next-identity-access:com.lightningpom.identity.controlplane.security",
            "next-identity-access:com.lightningpom.identity.infra.jdbc.identity.rbac",
            "next-aigc:com.lightningpom.ai.controlplane.mcp",
            "next-asset-operations:com.lightningpom.asset.controlplane.terminal");

    /** The report-only assertion: any produced JaCoCo report must keep every package at or above its floor. */
    @Test
    void aReportThatWasProducedNeverSitsBelowItsPackageFloor() throws IOException {
        List<FloorRow> rows = read();
        Path root = RepoTree.root();
        Map<String, Map<String, PackageCoverage>> reports = new LinkedHashMap<>();
        for (FloorRow row : rows) {
            if (reports.containsKey(row.module())) {
                continue;
            }
            Path csv = root.resolve(row.module()).resolve("target/site/jacoco/jacoco.csv");
            if (Files.isRegularFile(csv)) {
                reports.put(row.module(), readReport(csv));
            }
        }
        List<String> failures = evaluate(rows, reports);
        assertTrue(
                failures.isEmpty(),
                "these core packages sit below their own coverage floor (or vanished from the report):\n  "
                        + String.join("\n  ", failures));
    }

    /** The baseline names every core package once, within the same bounds the module floors use. */
    @Test
    void theBaselineCoversTheCoreSecurityAndAuthorizationPackages() throws IOException {
        List<FloorRow> rows = read();
        Set<String> seen = new HashSet<>();
        List<String> duplicated = new ArrayList<>();
        List<String> outOfBounds = new ArrayList<>();
        for (FloorRow row : rows) {
            String key = row.module() + ":" + row.pkg();
            if (!seen.add(key)) {
                duplicated.add(key);
            }
            if (row.floor().compareTo(new BigDecimal("0.45")) < 0 || row.floor().compareTo(BigDecimal.ONE) >= 0) {
                outOfBounds.add(key + " declares " + row.floor());
            }
        }
        assertTrue(duplicated.isEmpty(), "duplicate per-package floor rows: " + duplicated);
        assertTrue(
                outOfBounds.isEmpty(),
                "per-package floors outside [0.45, 1.0), which no measured reading has carried: " + outOfBounds);
        List<String> missing =
                REQUIRED.stream().filter(key -> !seen.contains(key)).sorted().toList();
        assertTrue(missing.isEmpty(), "the per-package baseline dropped core packages: " + missing);
        assertTrue(rows.size() >= REQUIRED.size(), "only " + rows.size() + " per-package floors remain");
    }

    /** Every floor equals its recorded reading minus two points truncated to two decimals, in both directions. */
    @Test
    void everyFloorIsItsRecordedReadingMinusTwoPointsTruncatedToTwoDecimals() throws IOException {
        List<String> broken = new ArrayList<>();
        for (FloorRow row : read()) {
            String key = row.module() + ":" + row.pkg();
            if (!row.floor().toPlainString().matches("[0-9]\\.[0-9]{2}")) {
                broken.add(key + " declares " + row.floor() + " - a floor carries exactly two decimals");
                continue;
            }
            if (!row.reading().toPlainString().matches("[0-9]+\\.[0-9]{2}")) {
                broken.add(key + " records " + row.reading() + " - a reading carries exactly two decimals");
                continue;
            }
            BigDecimal expected = row.reading().movePointLeft(2).subtract(GAP).setScale(2, RoundingMode.DOWN);
            if (row.floor().compareTo(expected) != 0) {
                broken.add(key + " declares " + row.floor() + " but its recorded reading " + row.reading()
                        + "% minus two points truncated is " + expected.toPlainString()
                        + " - raise a floor only together with the reading it was measured from");
            }
        }
        assertTrue(
                broken.isEmpty(),
                "these per-package floors do not follow the derivation their own baseline states:\n  "
                        + String.join("\n  ", broken));
    }

    /** A floor for a package that is not in the module tree would be a reading of nothing. */
    @Test
    void everyListedPackageExistsInItsModule() throws IOException {
        List<String> missing = new ArrayList<>();
        Path root = RepoTree.root();
        for (FloorRow row : read()) {
            Path dir = root.resolve(row.module())
                    .resolve("src/main/java")
                    .resolve(row.pkg().replace('.', '/'));
            if (!Files.isDirectory(dir)) {
                missing.add(row.module() + ":" + row.pkg() + " has no directory at " + root.relativize(dir));
            }
        }
        assertTrue(missing.isEmpty(), "per-package floors naming packages that do not exist: " + missing);
    }

    /** The evaluator itself, on a synthetic report: a drop below the floor and a vanished package both fail. */
    @Test
    void theEvaluatorRejectsADropAndAMissingPackage() {
        List<FloorRow> rows = List.of(
                new FloorRow("m", "p.kept", new BigDecimal("71.24"), new BigDecimal("0.69")),
                new FloorRow("m", "p.gone", new BigDecimal("60.84"), new BigDecimal("0.58")));
        Map<String, Map<String, PackageCoverage>> passing = Map.of(
                "m",
                Map.of(
                        "p.kept", new PackageCoverage(69, 31),
                        "p.gone", new PackageCoverage(58, 42)));
        assertEquals(List.of(), evaluate(rows, passing), "a report exactly on its floors must pass");

        Map<String, Map<String, PackageCoverage>> dropped = Map.of(
                "m",
                Map.of(
                        "p.kept", new PackageCoverage(68, 32),
                        "p.gone", new PackageCoverage(58, 42)));
        List<String> dropFailures = evaluate(rows, dropped);
        assertEquals(1, dropFailures.size(), dropFailures.toString());
        assertTrue(dropFailures.getFirst().contains("p.kept"), dropFailures.toString());

        Map<String, Map<String, PackageCoverage>> vanished = Map.of("m", Map.of("p.kept", new PackageCoverage(69, 31)));
        List<String> goneFailures = evaluate(rows, vanished);
        assertEquals(1, goneFailures.size(), goneFailures.toString());
        assertTrue(goneFailures.getFirst().contains("p.gone"), goneFailures.toString());
    }

    /** Rows whose modules have a report are compared against it; modules without a report are skipped. */
    private static List<String> evaluate(List<FloorRow> rows, Map<String, Map<String, PackageCoverage>> reports) {
        List<String> failures = new ArrayList<>();
        for (FloorRow row : rows) {
            Map<String, PackageCoverage> report = reports.get(row.module());
            if (report == null) {
                continue;
            }
            PackageCoverage coverage = report.get(row.pkg());
            if (coverage == null) {
                failures.add(row.module() + ":" + row.pkg() + " is missing from the JaCoCo report");
                continue;
            }
            double actual = coverage.ratio();
            if (actual + 1e-9 < row.floor().doubleValue()) {
                failures.add(row.module() + ":" + row.pkg() + " declares " + row.floor() + " but the report measured "
                        + String.format("%.4f", actual) + " (" + coverage.covered() + "/"
                        + (coverage.covered() + coverage.missed()) + " lines)");
            }
        }
        return failures;
    }

    /** LINE_COVERED / (LINE_COVERED + LINE_MISSED) summed per package from a JaCoCo CSV report. */
    private static Map<String, PackageCoverage> readReport(Path csv) throws IOException {
        List<String> lines = Files.readAllLines(csv, StandardCharsets.UTF_8);
        Map<String, PackageCoverage> out = new LinkedHashMap<>();
        if (lines.isEmpty()) {
            return out;
        }
        List<String> header = List.of(lines.getFirst().split(",", -1));
        int pkgAt = header.indexOf("PACKAGE");
        int coveredAt = header.indexOf("LINE_COVERED");
        int missedAt = header.indexOf("LINE_MISSED");
        if (pkgAt < 0 || coveredAt < 0 || missedAt < 0) {
            return out;
        }
        for (String line : lines.subList(1, lines.size())) {
            String[] cells = line.split(",", -1);
            String pkg = cells[pkgAt];
            long covered = Long.parseLong(cells[coveredAt]);
            long missed = Long.parseLong(cells[missedAt]);
            PackageCoverage previous = out.get(pkg);
            out.put(
                    pkg,
                    previous == null
                            ? new PackageCoverage(covered, missed)
                            : new PackageCoverage(previous.covered() + covered, previous.missed() + missed));
        }
        return out;
    }

    private static List<FloorRow> read() throws IOException {
        Path file = RepoTree.root().resolve("next-archtests").resolve(BASELINE);
        List<FloorRow> rows = new ArrayList<>();
        for (String raw : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            // A UTF-8 byte-order mark would turn the first header line into a data line with one column.
            String line = raw.startsWith("\uFEFF") ? raw.substring(1) : raw;
            if (line.isBlank() || line.trim().startsWith("#")) {
                continue;
            }
            String[] columns = line.split("\t", -1);
            rows.add(new FloorRow(
                    columns[0].trim(),
                    columns[1].trim(),
                    new BigDecimal(columns[2].trim()),
                    new BigDecimal(columns[3].trim())));
        }
        assertTrue(!rows.isEmpty(), "the per-package baseline is empty: " + file);
        return rows;
    }

    /** One committed floor row: module, package, the reading it was derived from, and the floor. */
    private record FloorRow(String module, String pkg, BigDecimal reading, BigDecimal floor) {}

    /** Line counters summed over every class of one package. */
    private record PackageCoverage(long covered, long missed) {

        double ratio() {
            long total = covered + missed;
            return total == 0 ? 0.0 : (double) covered / total;
        }
    }
}

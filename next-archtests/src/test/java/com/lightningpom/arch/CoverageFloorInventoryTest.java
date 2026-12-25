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
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Coverage has to be a claim a module makes about itself, not a number a parent guesses for it.
 *
 * <p>The jacoco executions live in {@code pluginManagement}, so a module is covered exactly when it
 * declares the plugin — and a declarer must name its own {@code jacoco.bundle.line.minimum}, which
 * makes a forgotten floor a build error rather than a silent skip. What no pom can say is "this
 * module was never asked": a module with sources that neither declares the plugin nor states a skip
 * is a coverage decision nobody made, and this test is the machine that reddens it. Both directions
 * are asserted, the way the other inventories do: a declarer without a floor fails, and a floor
 * without a declarer fails too, because a floor nothing reads is a placebo wearing a measurement.
 *
 * <p>The value itself is bounded and derived: a floor is its path's own recorded reading minus two
 * points, truncated to two decimals (each module records its own reading with the floor, the
 * cluster profile its dated batch reading), and the lowest reading measured so far is control-plane's 49.96%
 * on the cluster path - so
 * a floor outside {@code [0.45, 1.0)} is either an impossible claim nobody can hold or a number too
 * low to be a claim at all. Every occurrence of the floor property is checked, because the cluster
 * profile overrides the same property: an override nobody bounds is a hole wearing the first
 * floor's honesty.
 */
class CoverageFloorInventoryTest {

    private static final Pattern FLOOR =
            Pattern.compile("<jacoco\\.bundle\\.line\\.minimum>([0-9.]+)</jacoco\\.bundle\\.line\\.minimum>");
    private static final Pattern SKIP = Pattern.compile("<jacoco\\.check\\.skip>true</jacoco\\.check\\.skip>");
    private static final Pattern DECLARED = Pattern.compile("<artifactId>jacoco-maven-plugin</artifactId>");

    /**
     * The reading a floor was derived from, exactly as each pom records it next to the floor it
     * judges: "Measured 77.46% on the cluster path at the 2026-11-20 tech-debt cleanup batch". The round that
     * measured it is part of
     * the basis - a floor without a dated reading is a number wearing a measurement's clothes.
     */
    private static final Pattern READING =
            Pattern.compile("Measured ([0-9.]+)% on\\s+the (?:standalone reactor|cluster path) at\\s+"
                    + "(T[0-9]+[a-z]?|the \\d{4}-\\d{2}-\\d{2}\\s+"
                    + "(?:audit-remediation|tech-debt cleanup|pipeline-delivery|real-engines)\\s+batch)\\b");

    /** Two points, the gap every floor keeps under the reading of the path it judges. */
    private static final BigDecimal GAP = new BigDecimal("0.02");

    @Test
    void everyModuleWithSourcesEitherMeasuresItsBundleOrStatesWhyItDoesNot() throws IOException {
        List<String> unanswered = new ArrayList<>();
        List<String> deadFloors = new ArrayList<>();
        List<String> unmeasurableFloors = new ArrayList<>();
        int measured = 0;
        int skipped = 0;
        for (Path root : repoRoots()) {
            try (Stream<Path> modules = Files.list(root)) {
                for (Path module : modules.filter(Files::isDirectory).toList()) {
                    Path pom = module.resolve("pom.xml");
                    if (!Files.isRegularFile(pom) || !hasSources(module)) {
                        continue;
                    }
                    String text = Files.readString(pom);
                    String name = root.relativize(module).toString().replace('\\', '/');
                    Matcher floor = FLOOR.matcher(text);
                    boolean declared = DECLARED.matcher(text).find();
                    if (floor.find()) {
                        measured++;
                        if (!declared) {
                            deadFloors.add(name);
                        }
                        // Every occurrence, not just the first: the cluster profile overrides the same
                        // property, and a second value the inventory never read would be an unguarded
                        // floor.
                        do {
                            double value = Double.parseDouble(floor.group(1));
                            if (value < 0.45 || value >= 1.0) {
                                unmeasurableFloors.add(name + " declares " + floor.group(1));
                            }
                        } while (floor.find());
                    } else if (declared) {
                        unanswered.add(name + " declares the coverage check without naming a floor");
                    } else if (SKIP.matcher(text).find()) {
                        skipped++;
                    } else {
                        unanswered.add(name + " has sources but neither a coverage floor nor a stated skip");
                    }
                }
            } catch (IOException unreadable) {
                throw new UncheckedIOException("cannot walk " + root, unreadable);
            }
        }
        assertTrue(unanswered.isEmpty(), "modules nobody made a coverage decision about: " + unanswered);
        assertTrue(
                deadFloors.isEmpty(),
                "modules naming a floor without declaring the check (the floor is" + " dead text): " + deadFloors);
        assertTrue(
                unmeasurableFloors.isEmpty(),
                "floors outside [0.45, 1.0), which no measured reading has" + " ever honestly carried: "
                        + unmeasurableFloors);
        assertTrue(
                measured >= 2,
                "only " + measured + " modules measure their bundle, below the two that still"
                        + " carry calibrated floors after the service split - the claim is shrinking");
        assertTrue(
                skipped >= 3,
                "only " + skipped + " modules state a skip, below the three whose skips still"
                        + " stand (the adapter bundle left this set by calibrating a floor) - a skip"
                        + " vanished without its reason being revisited");
    }

    /**
     * The derivation itself, pinned per occurrence: the floor equals its recorded reading minus two
     * points truncated to two decimals, and every recorded reading is used by exactly the floor that
     * follows it. Pinned because the two same-named numbers (a module's standalone floor and its
     * cluster override) each drift alone - raising one without the reading it was measured from used
     * to leave both paths green, which is the silence the per-path floors exist to end. Both
     * directions, like every inventory here: a floor with no reading behind it is a finding, and a
     * reading that pins no floor is a measurement wearing a floor's clothes.
     */
    @Test
    void everyFloorIsItsRecordedReadingMinusTwoPointsTruncatedToTwoDecimals() throws IOException {
        List<String> broken = new ArrayList<>();
        int floors = 0;
        int readings = 0;
        for (Path root : repoRoots()) {
            try (Stream<Path> modules = Files.list(root)) {
                for (Path module : modules.filter(Files::isDirectory).toList()) {
                    Path pom = module.resolve("pom.xml");
                    if (!Files.isRegularFile(pom)) {
                        continue;
                    }
                    String text = Files.readString(pom);
                    String name = root.relativize(module).toString().replace('\\', '/');
                    List<Reading> recorded = READING.matcher(text)
                            .results()
                            .map(found -> new Reading(new BigDecimal(found.group(1)), found.end(), found.group(2)))
                            .toList();
                    readings += recorded.size();
                    List<FloorSpot> spots = FLOOR.matcher(text)
                            .results()
                            .map(floor -> new FloorSpot(floor.start(), floor.group(1)))
                            .toList();
                    floors += spots.size();
                    for (FloorSpot spot : spots) {
                        Reading basis = null;
                        for (Reading candidate : recorded) {
                            if (candidate.end < spot.start()) {
                                basis = candidate;
                            }
                        }
                        if (basis == null) {
                            broken.add(name + " declares a floor of " + spot.value()
                                    + " with no recorded reading behind it - a floor is derived, not chosen");
                            continue;
                        }
                        if (!spot.value().matches("[0-9]\\.[0-9]{2}")) {
                            broken.add(name + " declares " + spot.value() + " - a floor carries exactly two decimals");
                            continue;
                        }
                        BigDecimal expected =
                                basis.percent().movePointLeft(2).subtract(GAP).setScale(2, RoundingMode.DOWN);
                        if (new BigDecimal(spot.value()).compareTo(expected) != 0) {
                            broken.add(name + " declares " + spot.value() + " but its recorded reading "
                                    + basis.percent() + "% (at " + basis.round() + ") minus two points truncated to"
                                    + " two decimals is " + expected.toPlainString() + " - raise a floor only"
                                    + " together with the reading it was measured from");
                        }
                    }
                    for (int i = 0; i < recorded.size(); i++) {
                        int from = recorded.get(i).end;
                        int to = i + 1 < recorded.size() ? recorded.get(i + 1).end : text.length();
                        boolean used = false;
                        for (FloorSpot spot : spots) {
                            if (spot.start() > from && spot.start() < to) {
                                used = true;
                            }
                        }
                        if (!used) {
                            broken.add(name + " records a reading of "
                                    + recorded.get(i).percent()
                                    + "% (at " + recorded.get(i).round() + ") that no floor below it uses - a"
                                    + " reading that pins nothing is decoration, not calibration");
                        }
                    }
                }
            } catch (IOException unreadable) {
                throw new UncheckedIOException("cannot walk " + root, unreadable);
            }
        }
        assertTrue(
                broken.isEmpty(),
                "these coverage floors do not follow the derivation their own poms state"
                        + " (reading minus two points, truncated to two decimals): " + broken);
        assertTrue(
                floors >= 3,
                "only " + floors + " floor occurrences were derived, below the three that survive on"
                        + " next-agent and next-runner after the service split - the derivation stopped seeing the poms");
        assertEquals(
                floors,
                readings,
                "the poms state " + readings + " readings for " + floors + " floors -"
                        + " the two records have to stay one-to-one, or one of them is not being read by the other");
    }

    /**
     * The derivation test above can only prove a floor is a number with a story behind it. This one reads
     * the bundle a completed verify actually produced, when it exists: a clean reactor has no report yet,
     * so the check is report-only there and JaCoCo's own {@code check} goal stays the gate that always runs.
     * A floor that a real report has already fallen below is not a calibration, it is a hole in the story.
     *
     * <p>A module may declare two floors, one per delivery path (the control plane does: 0.79 standalone and
     * 0.47 cluster). The report does not name the path that produced it, and a cluster verify legitimately
     * measures a lower number than the standalone one because the standalone-delivery suites are excluded.
     * This check therefore compares against the weakest declared floor; the profile-exact comparison is
     * JaCoCo's own {@code check} goal, which is configured with the active profile's value and fails the
     * build before this report-only assertion is ever consulted.
     */
    @Test
    void aReportThatWasProducedNeverSitsBelowItsDeclaredFloor() throws IOException {
        List<String> below = new ArrayList<>();
        for (Path root : repoRoots()) {
            try (Stream<Path> modules = Files.list(root)) {
                for (Path module : modules.filter(Files::isDirectory).toList()) {
                    Path pom = module.resolve("pom.xml");
                    Path report = module.resolve("target/site/jacoco/jacoco.csv");
                    if (!Files.isRegularFile(pom) || !Files.isRegularFile(report)) {
                        continue;
                    }
                    Matcher floor = FLOOR.matcher(Files.readString(pom, StandardCharsets.UTF_8));
                    double minimum = Double.MAX_VALUE;
                    boolean declared = false;
                    while (floor.find()) {
                        declared = true;
                        minimum = Math.min(minimum, Double.parseDouble(floor.group(1)));
                    }
                    if (!declared) {
                        continue;
                    }
                    double actual = lineCoverage(report);
                    if (actual + 1e-9 < minimum) {
                        below.add(root.relativize(module) + " declares " + minimum + " but its last report measured "
                                + String.format("%.4f", actual));
                    }
                }
            }
        }
        assertTrue(below.isEmpty(), "reports that sit below their own floors: " + below);
    }

    /** LINE_COVERED / (LINE_COVERED + LINE_MISSED), the same counter the jacoco check goal judges. */
    private static double lineCoverage(Path csv) throws IOException {
        List<String> rows = Files.readAllLines(csv, StandardCharsets.UTF_8);
        if (rows.isEmpty()) {
            return 0.0;
        }
        List<String> header = List.of(rows.getFirst().split(",", -1));
        int covered = header.indexOf("LINE_COVERED");
        int missed = header.indexOf("LINE_MISSED");
        if (covered < 0 || missed < 0) {
            return 0.0;
        }
        long hit = 0;
        long total = 0;
        for (String row : rows.subList(1, rows.size())) {
            String[] cells = row.split(",", -1);
            hit += Long.parseLong(cells[covered]);
            total += Long.parseLong(cells[covered]) + Long.parseLong(cells[missed]);
        }
        return total == 0 ? 0.0 : (double) hit / total;
    }

    /** One recorded reading and where it ends in the pom text, so a floor can find the one before it. */
    private record Reading(BigDecimal percent, int end, String round) {}

    /** One floor occurrence and the value it declares, so both checks read the same pass. */
    private record FloorSpot(int start, String value) {}

    private static boolean hasSources(Path module) throws IOException {
        return Files.isDirectory(module.resolve("src").resolve("main").resolve("java"))
                || Files.isDirectory(module.resolve("src").resolve("test").resolve("java"));
    }

    private static List<Path> repoRoots() {
        Path here = Path.of(System.getProperty("user.dir"));
        if (Files.isDirectory(here.resolve("next-archtests"))) {
            return List.of(here);
        }
        List<Path> roots = new ArrayList<>();
        roots.add(here);
        if (here.getParent() != null) {
            roots.add(here.getParent());
        }
        return roots.stream().filter(Files::isDirectory).toList();
    }
}

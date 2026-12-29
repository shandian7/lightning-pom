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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The numbers and the sentences in the quality baseline that nothing was checking.
 *
 * <p>{@code ContractBaselineInventoryTest} already ties five of them to the tree - actions, menu buttons, tables,
 * verbs - and {@code DocCurrentStateInventoryTest} ties the route counts to the controllers. What was left was the
 * console's numbers, the real-engine inventory in prose, and the two documents that describe what the product
 * <em>is</em> rather than what it counts: the roadmap's capability table and its explicit boundaries.
 *
 * <p>Those two are the ones that rot quietly. A capability row stays "Delivered" long after its routes were
 * renamed away, and a boundary stays "not supported" after somebody added the route for it - and a reader trusts
 * both. So each capability row has to be backed by an endpoint family that exists, and each boundary that can be
 * decided from the tree is probed for the fact it denies.
 *
 * <p>Three readings cannot be computed here: the console's coverage percentages and case count come from a
 * Vitest run, and the SBOM's component count comes from a release build. Those must carry the date they were
 * taken - a dated reading is a snapshot and an undated one is a standing claim, which is the difference between
 * "we measured this" and "this is true". The check cannot tell whether the dated number is still current; it can
 * only stop the document from presenting it as if it never ages.
 */
class DocClaimInventoryTest {

    private static final Pattern MEASURED = Pattern.compile("measured on \\d{4}-\\d{2}-\\d{2}");

    /** Area name → substrings that have to appear in at least one shipped route. */
    private static final Map<String, List<String>> CAPABILITY_ROUTES = capabilityRoutes();

    private static Map<String, List<String>> capabilityRoutes() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        out.put("Control plane and agent sessions", List.of("/api/v1/agents", "/api/v1/session"));
        out.put("Identity and access", List.of("/api/v1/users", "/api/v1/roles", "/api/v1/tenants"));
        out.put("Assets and terminals", List.of("/api/v1/assets"));
        out.put("Docker and Swarm", List.of("/docker/swarm/", "/docker/containers"));
        out.put("Builds and repositories", List.of("/api/v1/build-configs", "/api/v1/git-repositories"));
        out.put("Release and distribution", List.of("/api/v1/build-releases"));
        out.put("Pipelines", List.of("/api/v1/pipelines"));
        out.put("AI, MCP and knowledge base", List.of("/api/v1/ai", "/api/v1/mcp", "/api/v1/kb"));
        out.put("Services and monitoring", List.of("/api/v1/services", "/api/v1/alert-rules"));
        out.put("System operations", List.of("/api/v1/system", "/api/v1/updates"));
        return out;
    }

    @Test
    void theConsoleTestFileCountIsTheNumberOfTestFilesOnDisk() throws IOException {
        int files = testFiles();
        String baseline = read("docs/QUALITY-BASELINE.md");
        int claimed = first(baseline, "(\\d+) test files");
        assertEquals(
                files,
                claimed,
                "the quality baseline claims " + claimed + " console test files and the console has " + files
                        + "; a file count is computable, so it should never be written from memory");
    }

    /**
     * The bundle is a delivery fact, not a build-hall artefact: the files under the static slot are committed, so
     * the bytes and the chunk count are readable here. The largest chunk is the number the bundler's own warning
     * watches, and the one that grows first when a vendor dependency sneaks into the shell.
     */
    @Test
    void theCommittedBundleIsTheBundleTheBaselineDescribes() throws IOException {
        List<Path> chunks = jsChunks();
        long total = 0;
        long largest = 0;
        for (Path chunk : chunks) {
            long size = Files.size(chunk);
            total += size;
            largest = Math.max(largest, size);
        }
        String baseline = read("docs/QUALITY-BASELINE.md");
        long claimedBytes =
                Long.parseLong(firstText(baseline, "([\\d,]+) bytes across").replace(",", ""));
        int claimedChunks = first(baseline, "bytes across (\\d+) chunks");
        long claimedLargest = Long.parseLong(
                firstText(baseline, "largest chunk ([\\d,]+) bytes").replace(",", ""));

        assertEquals(chunks.size(), claimedChunks, "the baseline's chunk count is not the committed slot's");
        assertEquals(total, claimedBytes, "the baseline's byte total is not the committed slot's");
        assertEquals(largest, claimedLargest, "the baseline's largest chunk is not the committed slot's");
    }

    @Test
    void theConditionalClassCountInTheBaselineIsTheScannedSet() throws IOException {
        int scanned = mysqlConditionalClasses();
        String baseline = read("docs/QUALITY-BASELINE.md");
        int claimed = first(baseline, "(\\d+) MySQL-conditional classes");
        assertEquals(
                scanned,
                claimed,
                "the baseline says " + claimed + " MySQL-conditional classes and the test tree has " + scanned
                        + "; the sentence is the operator's estimate of what the real-engine gate runs");
    }

    /**
     * {@code docs/quality-baseline.tsv} is the machine-readable snapshot behind the prose guide. Its
     * tree-derived rows must stay equal to the inventories and committed files that own them; only readings
     * produced by an external run (coverage, SBOM, tested platform versions) are date-stamped snapshots.
     */
    @Test
    void theMachineReadableBaselineAgreesWithItsInventoriesAndTheCommittedTree() throws IOException {
        Map<String, String> snapshot = qualityBaselineRows();
        Map<String, Long> expected = new LinkedHashMap<>();

        Map<String, Integer> contract = contractSurfaceCounts();
        expected.put("contract.routes", (long) contract.getOrDefault("route", 0));
        expected.put("contract.frames", (long) contract.getOrDefault("frame", 0));
        expected.put("contract.actions.tenant", (long) contract.getOrDefault("action.tenant", 0));
        expected.put("contract.actions.platform", (long) contract.getOrDefault("action.platform", 0));
        expected.put("contract.menu.rows", (long) contract.getOrDefault("menu", 0));
        expected.put("contract.menu.buttons", (long) contract.getOrDefault("menu.button", 0));
        expected.put("contract.migrations", (long) contract.getOrDefault("migration", 0));
        expected.put("contract.tables", (long) contract.getOrDefault("table", 0));
        expected.put("contract.audit_verbs", (long) contract.getOrDefault("verb", 0));

        expected.put("console.test_files", (long) testFiles());
        expected.put(
                "console.coverage.floor",
                Long.parseLong(firstText(read("ui/vitest.config.ts"), "thresholds:\\s*\\{[^}]*\\blines:\\s*(\\d+)")));

        List<Path> chunks = jsChunks();
        long total = 0;
        long largest = 0;
        for (Path chunk : chunks) {
            long size = Files.size(chunk);
            total += size;
            largest = Math.max(largest, size);
        }
        expected.put("bundle.js_total", total);
        expected.put("bundle.js_chunks", (long) chunks.size());
        expected.put("bundle.js_largest_chunk", largest);
        expected.put(
                "bundle.js_ceiling",
                sourceConstant(
                        "next-archtests/src/test/java/com/lightningpom/arch/BundleSizeInventoryTest.java",
                        "JS_CEILING"));
        expected.put(
                "bundle.css_ceiling",
                sourceConstant(
                        "next-archtests/src/test/java/com/lightningpom/arch/BundleSizeInventoryTest.java",
                        "CSS_CEILING"));
        expected.put(
                "bundle.chunk_ceiling",
                sourceConstant(
                        "next-archtests/src/test/java/com/lightningpom/arch/BundleSizeInventoryTest.java",
                        "CHUNK_CEILING"));
        expected.put("tests.mysql_conditional_classes", (long) mysqlConditionalClasses());

        long[] pmd = countedBaseline("pmd-baseline.tsv");
        expected.put("code_health.pmd_findings", pmd[0]);
        expected.put("code_health.pmd_keys", pmd[1]);
        long[] spotbugs = countedBaseline("spotbugs-baseline.tsv");
        expected.put("code_health.spotbugs_findings", spotbugs[0]);
        expected.put("code_health.spotbugs_keys", spotbugs[1]);
        long[] clones = countedBaseline("clone-baseline.tsv");
        expected.put("code_health.clone_duplications", clones[0]);
        expected.put("code_health.clone_keys", clones[1]);
        expected.put("code_health.source_size_files", baselineRows("source-size-baseline.tsv"));
        expected.put("code_health.controller_size_files", baselineRows("controller-size-baseline.tsv"));
        expected.put("code_health.empty_catch_files", baselineRows("empty-catch-baseline.tsv"));
        expected.put("code_health.pipeline_store_facade_files", baselineRows("pipeline-store-facade-baseline.tsv"));

        List<String> mismatches = new ArrayList<>();
        for (Map.Entry<String, Long> row : expected.entrySet()) {
            String recorded = snapshot.get(row.getKey());
            if (!String.valueOf(row.getValue()).equals(recorded)) {
                mismatches.add(row.getKey() + " records " + recorded + " but the tree measures " + row.getValue());
            }
        }
        for (String key : snapshot.keySet()) {
            boolean treeOwned = key.startsWith("contract.")
                    || key.startsWith("bundle.")
                    || key.startsWith("tests.")
                    || key.startsWith("code_health.")
                    || key.equals("console.test_files")
                    || key.equals("console.coverage.floor");
            if (treeOwned && !expected.containsKey(key)) {
                mismatches.add(key + " has no owner in this guard");
            }
        }
        assertTrue(
                mismatches.isEmpty(), "docs/quality-baseline.tsv disagrees with the tree it snapshots: " + mismatches);
    }

    /**
     * Coverage percentages, the console's case count and the SBOM's component count are produced by runs that do
     * not happen inside this reactor. They are allowed to be here as readings, dated; presenting one as a standing
     * claim is what this check refuses.
     */
    @Test
    void readingsThatCannotBeComputedCarryTheDateTheyWereTaken() throws IOException {
        String baseline = read("docs/QUALITY-BASELINE.md");
        List<String> undated = new ArrayList<>();
        for (String line : baseline.split("\n")) {
            boolean uncomputable = line.contains("Console coverage:")
                    || line.contains("on the last run")
                    || (line.contains("components") && line.contains("with hashes"));
            if (uncomputable && !MEASURED.matcher(line).find()) {
                undated.add(line.trim());
            }
        }
        assertTrue(
                undated.isEmpty(),
                "these readings have no date, so a reader cannot tell a measurement from a" + " promise: " + undated);
    }

    /**
     * Every row of the roadmap's capability table is a claim that a family of the product is delivered. The claim
     * is only checkable as "the endpoints it names exist", which is what this registry does - and both directions
     * are asserted: a row with no probe, and a probe whose routes all vanished, are the two ways the table stops
     * describing the product.
     */
    @Test
    void everyDeliveredCapabilityIsBackedByRoutesThatExist() throws IOException {
        List<String> routes = routes();
        assertTrue(routes.size() >= 200, "only " + routes.size() + " routes were read from the generated contract");

        List<String> missing = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String area : capabilityAreas()) {
            List<String> probes = CAPABILITY_ROUTES.get(area);
            if (probes == null) {
                missing.add(area + " has no route probe in this registry");
                continue;
            }
            seen.add(area);
            boolean backed =
                    probes.stream().anyMatch(probe -> routes.stream().anyMatch(route -> route.contains(probe)));
            if (!backed) {
                missing.add(area + " is 'Delivered' but no route contains any of " + probes);
            }
        }
        assertTrue(missing.isEmpty(), "the capability table no longer matches the shipped surface: " + missing);

        Set<String> stale = new TreeSet<>(CAPABILITY_ROUTES.keySet());
        stale.removeAll(seen);
        assertTrue(
                stale.isEmpty(),
                "this registry probes areas the roadmap no longer lists, so the probes are describing a document"
                        + " that changed: " + stale);
    }

    /**
     * The boundaries are product decisions, and the ones that name a fact are worth a probe: if somebody ships the
     * route the roadmap says does not exist, the sentence is now wrong and a reader has no way to know. The
     * remaining boundaries ("no legacy import", "no arbitrary cyclic graphs") are design statements and stay in
     * prose.
     */
    @Test
    void theBoundariesTheRoadmapStatesAreStillTrue() throws IOException {
        List<String> broken = new ArrayList<>();

        String roadmap = read("docs/ROADMAP.md");
        if (roadmap.contains("No Nginx management")) {
            for (String controller : controllers()) {
                if (controller.toLowerCase().contains("nginx")) {
                    broken.add("the roadmap says there is no Nginx management, and a controller names nginx");
                }
            }
        }
        if (roadmap.contains("token refresh")) {
            for (String route : routes()) {
                if (route.toLowerCase().contains("refresh")) {
                    broken.add("the roadmap says there is no token refresh, and " + route + " exists");
                }
            }
        }

        String baseline = read("docs/QUALITY-BASELINE.md");
        if (baseline.contains("Gitee Go has no release stage")) {
            String gitee = read(".workflow/build.yml");
            if (gitee.contains("release-batch") || gitee.contains("tools/release-")) {
                broken.add("the baseline says Gitee Go has no release stage, and its pipeline invokes the release"
                        + " tooling");
            }
        }

        assertTrue(broken.isEmpty(), "a stated boundary no longer holds: " + broken);
    }

    private static List<String> capabilityAreas() throws IOException {
        String roadmap = read("docs/ROADMAP.md");
        String table = section(roadmap, "## Current capabilities", "## Explicit boundaries");
        List<String> areas = new ArrayList<>();
        for (String line : table.split("\n")) {
            if (!line.startsWith("|") || line.startsWith("|---") || line.contains("| Area |")) {
                continue;
            }
            String area = line.substring(1, line.indexOf('|', 1)).trim();
            if (!area.isEmpty()) {
                areas.add(area);
            }
        }
        assertTrue(
                areas.size() >= 8,
                "only " + areas.size() + " capability rows were read - the table reader is"
                        + " broken, not the roadmap");
        return areas;
    }

    private static Map<String, String> qualityBaselineRows() throws IOException {
        Map<String, String> rows = new LinkedHashMap<>();
        for (String line : read("docs/quality-baseline.tsv").split("\n")) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] cells = line.split("\t", -1);
            assertTrue(cells.length >= 4, "quality-baseline.tsv row has too few columns: " + line);
            rows.put(cells[0] + "." + cells[1], cells[2].trim());
        }
        return rows;
    }

    private static Map<String, Integer> contractSurfaceCounts() throws IOException {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String line : read("next-archtests/contract-baseline.tsv").split("\n")) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] cells = line.split("\t", -1);
            String detail = cells.length > 2 ? cells[2] : "";
            switch (cells[0]) {
                case "action" -> counts.merge("action." + detail, 1, Integer::sum);
                case "menu" -> {
                    counts.merge("menu", 1, Integer::sum);
                    if (detail.equals("BUTTON")) {
                        counts.merge("menu.button", 1, Integer::sum);
                    }
                }
                default -> counts.merge(cells[0], 1, Integer::sum);
            }
        }
        return counts;
    }

    private static long[] countedBaseline(String name) throws IOException {
        long total = 0;
        long rows = 0;
        for (String line : read("next-archtests/" + name).split("\n")) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            rows++;
            total += Long.parseLong(line.split("\t", 2)[0].trim());
        }
        return new long[] {total, rows};
    }

    private static long baselineRows(String name) throws IOException {
        return read("next-archtests/" + name)
                .lines()
                .filter(line -> !line.isBlank() && !line.startsWith("#"))
                .count();
    }

    private static long sourceConstant(String relative, String name) throws IOException {
        Matcher matcher = Pattern.compile("\\b" + name + "\\s*=\\s*([0-9_]+)(?:\\s*\\*\\s*([0-9_]+))?L\\s*;")
                .matcher(read(relative));
        assertTrue(matcher.find(), "cannot find " + name + " in " + relative);
        long value = Long.parseLong(matcher.group(1).replace("_", ""));
        if (matcher.group(2) != null) {
            value *= Long.parseLong(matcher.group(2).replace("_", ""));
        }
        return value;
    }

    private static List<String> routes() throws IOException {
        String contract = read("ui/src/api/api-contract.generated.ts");
        List<String> routes = new ArrayList<>();
        Matcher matcher = Pattern.compile("'(?:GET|POST|PUT|DELETE|PATCH) (/api/v1/[^']*)'")
                .matcher(contract);
        while (matcher.find()) {
            routes.add(matcher.group(1));
        }
        return routes;
    }

    private static List<Path> jsChunks() throws IOException {
        Path assets = root().resolve("next-access-gateway/src/main/resources/static/assets");
        try (Stream<Path> files = Files.list(assets)) {
            return files.filter(path -> path.toString().endsWith(".js"))
                    .sorted()
                    .toList();
        }
    }

    private static int testFiles() throws IOException {
        Path ui = root().resolve("ui/src");
        try (Stream<Path> files = Files.walk(ui)) {
            return (int) files.filter(path -> {
                        String name = path.getFileName().toString();
                        return name.endsWith(".test.ts") || name.endsWith(".test.tsx");
                    })
                    .count();
        }
    }

    /** The same instrument {@code ConditionalTestInventoryTest} accounts for, read from the sources directly. */
    private static int mysqlConditionalClasses() throws IOException {
        Pattern gate = Pattern.compile(
                "^\\s*@(?:[\\w.]+\\.)?Enabled\\w*\\s*\\([^\\n]*lightningpom\\.test\\.mysql\\.url", Pattern.MULTILINE);
        Set<String> classes = new TreeSet<>();
        try (Stream<Path> modules = Files.list(root())) {
            for (Path module : modules.filter(Files::isDirectory).toList()) {
                Path tests = module.resolve("src").resolve("test").resolve("java");
                if (!Files.isDirectory(tests)) {
                    continue;
                }
                try (Stream<Path> files = Files.walk(tests)) {
                    for (Path file : files.filter(path -> path.toString().endsWith(".java"))
                            .toList()) {
                        if (gate.matcher(Files.readString(file, StandardCharsets.UTF_8))
                                .find()) {
                            classes.add(module.getFileName() + "."
                                    + file.getFileName().toString());
                        }
                    }
                }
            }
        }
        assertTrue(
                classes.size() >= 10,
                "only " + classes.size() + " gated classes were found - the scan is" + " reading the wrong directory");
        return classes.size();
    }

    private static List<String> controllers() throws IOException {
        List<String> texts = new ArrayList<>();
        for (Path file : MainSources.javaFiles()) {
            String path = file.toString().replace('\\', '/');
            if (path.contains("/controlplane/controller/")) {
                texts.add(Files.readString(file, StandardCharsets.UTF_8));
            }
        }
        return texts;
    }

    private static String section(String text, String from, String to) {
        int start = text.indexOf(from);
        int end = text.indexOf(to, start);
        assertTrue(start >= 0 && end > start, "cannot find the section between " + from + " and " + to);
        return text.substring(start, end);
    }

    private static int first(String text, String pattern) {
        return Integer.parseInt(firstText(text, pattern).replace(",", ""));
    }

    private static String firstText(String text, String pattern) {
        Matcher matcher = Pattern.compile(pattern).matcher(text);
        assertTrue(
                matcher.find(),
                "the baseline no longer carries a claim matching " + pattern
                        + "; the instrument and the document have to move together");
        return matcher.group(1);
    }

    private static String read(String relative) throws IOException {
        return Files.readString(root().resolve(relative), StandardCharsets.UTF_8);
    }

    private static Path root() {
        Path here = Path.of(System.getProperty("user.dir"));
        Path root = Files.isDirectory(here.resolve("next-common")) ? here : here.getParent();
        assertTrue(root != null && Files.isDirectory(root), "cannot locate the repository root from " + here);
        return root;
    }
}

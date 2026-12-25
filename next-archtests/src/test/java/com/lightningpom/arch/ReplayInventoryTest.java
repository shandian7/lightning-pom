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

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Every GET route is either replayed or waiting with a reason.
 *
 * <p>The replay layer began with reads and was then widened to write flows:
 * {@code SurfaceReplayTest} re-asks each recorded flow on a fresh
 * installation and compares status and JSON shape. This test holds the registry that says which routes are
 * replayed and which are not - and refuses a "not" without a reason naming what has to be seeded. The two
 * directions are the same shape as the other registries: every GET on the contract must be a row, and every row
 * must be a GET on the contract.
 *
 * <p>The pending list is the work order for the write-flow slices, not an exemption ledger: the fixture
 * floor only rises, and a fixture row whose file is missing or answers another path reds here rather than in the
 * replay run.
 */
class ReplayInventoryTest {

    /** Measured on the tree this registry landed on: 89 GET routes, 6 replayed, 83 pending with a reason. */
    private static final int ROUTE_FLOOR = 80;

    private static final int FIXTURE_FLOOR = 89;

    // 0 -> 1 on 2026-12-10: GET /kb/documents/{id}/chunks is a read of seeded state. The pristine replay
    // installation has no document and no embedding provider, and the chunk is written during ingestion, so
    // the route waits for a write flow that can seed both rather than being replayed against an empty body.
    // 1 -> 2 on 2026-12-20: GET /api/v1/audit/trail arrived with the split audit-chain service column and
    // awaits its own seeded fixture in the replay harness.
    private static final int PENDING_CEILING = 2;

    private static final Pattern CONTRACT_ROUTE = Pattern.compile("'(GET) (/api/v1/[^']*)'");

    private static final Pattern FIXTURE_PATH = Pattern.compile("\"path\"\\s*:\\s*\"([^\"]+)\"");

    /** A route template and a flow step path match once query strings and id placeholders are collapsed. */
    private static String normalizePath(String path) {
        String bare = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
        return bare.replaceAll("\\{\\{[A-Za-z0-9_]+\\}\\}", "{}").replaceAll("\\{[A-Za-z0-9_]+\\}", "{}");
    }

    @Test
    void everyGetRouteIsReplayedOrWaitingWithAReason() {
        List<Row> rows = rows();
        List<String> problems = new ArrayList<>();
        int fixtures = 0;
        int pending = 0;
        Map<String, Integer> byDomain = new LinkedHashMap<>();
        for (Row row : rows) {
            byDomain.merge(row.domain(), 1, Integer::sum);
            if (row.status().equals("fixture")) {
                fixtures++;
                Path fixture = repoRoot()
                        .resolve("next-contract-tests/src/test/resources/replay")
                        .resolve(row.detail());
                if (!Files.isRegularFile(fixture)) {
                    problems.add(row.path() + " names the fixture " + row.detail() + ", which does not exist");
                    continue;
                }
                String recorded = read(fixture);
                if (!recorded.contains("\"steps\"")) {
                    problems.add(row.detail() + " is not a flow fixture: no steps");
                }
                String wanted = normalizePath(row.path());
                boolean pathPresent = false;
                Matcher paths = FIXTURE_PATH.matcher(recorded);
                while (paths.find()) {
                    if (normalizePath(paths.group(1)).equals(wanted)) {
                        pathPresent = true;
                        break;
                    }
                }
                if (!pathPresent) {
                    problems.add(row.path() + " names " + row.detail() + ", which records another path");
                }
                if (!recorded.contains("\"shape\"") || !recorded.contains("\"status\"")) {
                    problems.add(row.detail() + " is not a replay fixture: no status or shape");
                }
            } else if (row.status().equals("pending")) {
                pending++;
                if (row.detail().length() < 40) {
                    problems.add(row.path() + " is pending without a reason");
                }
            } else {
                problems.add(row.path() + " has an unknown status " + row.status());
            }
        }
        assertTrue(problems.isEmpty(), "the replay registry and the fixtures disagree: " + problems);
        System.out.println("[replay] routes=" + rows.size() + " fixtures=" + fixtures + " pending=" + pending
                + " domains=" + byDomain);
        assertTrue(rows.size() >= ROUTE_FLOOR, "only " + rows.size() + " routes are registered, below " + ROUTE_FLOOR);
        assertTrue(
                fixtures >= FIXTURE_FLOOR,
                "only " + fixtures + " routes are replayed, below the floor of " + FIXTURE_FLOOR
                        + " - the pending list would pass vacuously");
        assertTrue(
                pending <= PENDING_CEILING,
                pending + " routes are pending, above the ceiling of " + PENDING_CEILING
                        + " - a fixture disappeared instead of a route being recorded");
    }

    @Test
    void theRegistryIsTheContractsGetRoutes() {
        Set<String> contract = new LinkedHashSet<>();
        Matcher matcher = CONTRACT_ROUTE.matcher(read(repoRoot().resolve("ui/src/api/api-contract.generated.ts")));
        while (matcher.find()) {
            contract.add(matcher.group(2));
        }
        Set<String> registered = new LinkedHashSet<>();
        rows().forEach(row -> registered.add(row.path()));
        Set<String> missing = new LinkedHashSet<>(contract);
        missing.removeAll(registered);
        Set<String> extra = new LinkedHashSet<>(registered);
        extra.removeAll(contract);
        assertTrue(missing.isEmpty(), "GET routes on the contract without a replay row: " + missing);
        assertTrue(extra.isEmpty(), "replay rows that are not GET routes on the contract: " + extra);
    }

    @Test
    void theHarnessThatReplaysThemIsInTheTree() {
        Path harness = repoRoot()
                .resolve(
                        "next-contract-tests/src/test/java/com/lightningpom/asset/controlplane/controller/SurfaceReplayTest.java");
        assertTrue(Files.isRegularFile(harness), "the replay harness is missing: " + harness);
        String source = read(harness);
        assertTrue(source.contains("@Test"), "the replay harness has no test in it: " + harness);
        assertTrue(
                source.contains("src/test/resources/replay"),
                "the replay harness no longer reads the fixture directory the registry names: " + harness);
    }

    private record Row(String path, String domain, String status, String detail) {}

    private static List<Row> rows() {
        Path file = repoRoot().resolve("next-archtests").resolve("replay-routes.tsv");
        List<Row> rows = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        int number = 0;
        for (String line : read(file).lines().toList()) {
            number++;
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] cells = line.split("\t", -1);
            if (cells.length != 5) {
                problems.add("line " + number + " has " + cells.length + " columns, not 5");
                continue;
            }
            if (!cells[0].equals("GET")) {
                problems.add("line " + number + " is not a GET row: " + cells[0]);
                continue;
            }
            rows.add(new Row(cells[1], cells[2], cells[3], cells[4]));
        }
        assertTrue(problems.isEmpty(), "replay-routes.tsv is malformed: " + problems);
        assertTrue(!rows.isEmpty(), "the replay registry is empty: " + file);
        return rows;
    }

    private static String read(Path file) {
        return RepoTree.read(file);
    }

    private static Path repoRoot() {
        return RepoTree.root();
    }
}

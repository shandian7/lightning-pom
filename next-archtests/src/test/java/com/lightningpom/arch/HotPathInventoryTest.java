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

import java.io.IOException;
import java.io.UncheckedIOException;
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
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The hot paths the quality baseline names, each with a benchmark or a written reason.
 *
 * <p>This registry turned "performance is covered" into a machine: a path with no benchmark must say why
 * a benchmark would measure the harness or the operator's machine instead of this code, and a path that names a
 * benchmark must name one that exists and is annotated {@code @Benchmark}. That is the same two-sided shape the
 * lifecycle and contract registries use - the registry cannot describe a benchmark the tree does not have, and a
 * benchmark in the tree cannot go unnoticed by the registry.
 *
 * <p>The gate itself lives in {@code tools/perf-gate.sh}: it runs the benchmarks, compares them with
 * {@code perf-baseline.tsv} (trend, per-row margin) and reds a 10x disaster. This test is the inventory half,
 * cheap enough for every build; the forked run is not.
 */
class HotPathInventoryTest {

    /** Measured on the tree this registry landed on: ten paths, five benchmark methods, five reasons. */
    private static final int PATH_FLOOR = 8;

    private static final int BENCHMARK_FLOOR = 5;

    private static final int REASON_FLOOR = 4;

    @Test
    void everyHotPathHasABenchmarkOrAReason() {
        List<Row> rows = rows();
        List<String> problems = new ArrayList<>();
        Map<String, Path> benchmarks = benchmarks();
        Set<String> named = new LinkedHashSet<>();
        int reasoned = 0;
        for (Row row : rows) {
            if (row.benchmarks().isEmpty()) {
                reasoned++;
                if (row.reason().isBlank() || row.reason().length() < 40) {
                    problems.add(row.path() + " has no benchmark and no reason");
                }
                continue;
            }
            for (String benchmark : row.benchmarks()) {
                named.add(benchmark);
                if (!benchmarks.containsKey(benchmark)) {
                    problems.add(row.path() + " names " + benchmark + ", which is not a @Benchmark method in the"
                            + " bench package");
                }
            }
        }
        assertTrue(problems.isEmpty(), "the hot-path registry and the benchmarks disagree: " + problems);
        int benchmarked = named.size();
        System.out.println("[paths] paths=" + rows.size() + " benchmarked=" + benchmarked + " reasoned=" + reasoned);
        assertTrue(
                rows.size() >= PATH_FLOOR,
                "only " + rows.size() + " hot paths are registered, below the floor of " + PATH_FLOOR);
        assertTrue(
                benchmarked >= BENCHMARK_FLOOR,
                "only " + benchmarked + " benchmark methods are wired, below the floor of " + BENCHMARK_FLOOR
                        + " - a registry with no measurements would pass vacuously");
        assertTrue(
                reasoned >= REASON_FLOOR,
                "only " + reasoned + " reasoned rows are registered, below the floor of " + REASON_FLOOR);
    }

    @Test
    void everyBenchmarkInTheTreeIsRegistered() {
        List<Row> rows = rows();
        Set<String> registered = new LinkedHashSet<>();
        rows.forEach(row -> registered.addAll(row.benchmarks()));
        List<String> unregistered = benchmarks().entrySet().stream()
                .filter(entry -> !registered.contains(entry.getKey()))
                .map(entry ->
                        entry.getKey() + " (" + entry.getValue() + ")" + " is a benchmark but no hot path names it")
                .toList();
        assertTrue(unregistered.isEmpty(), "unregistered benchmarks: " + unregistered);
    }

    private record Row(String path, List<String> benchmarks, String reason) {}

    private static List<Row> rows() {
        Path file = repoRoot().resolve("next-archtests").resolve("perf-paths.tsv");
        List<Row> rows = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        int number = 0;
        for (String line : read(file).lines().toList()) {
            number++;
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] cells = line.split("\t", -1);
            if (cells.length != 3) {
                problems.add("line " + number + " has " + cells.length + " columns, not 3");
                continue;
            }
            List<String> benchmark = cells[1].equals("-") ? List.of() : List.of(cells[1].split("\\|"));
            rows.add(new Row(cells[0], benchmark, cells[2]));
        }
        assertTrue(problems.isEmpty(), "perf-paths.tsv is malformed: " + problems);
        assertTrue(!rows.isEmpty(), "the hot-path registry is empty: " + file);
        return rows;
    }

    /** Every {@code @Benchmark} method in the bench package, keyed {@code Class#method}. */
    private static Map<String, Path> benchmarks() {
        Path dir = repoRoot().resolve("next-archtests/src/test/java/com/lightningpom/bench");
        Map<String, Path> out = new LinkedHashMap<>();
        List<Path> files;
        try (Stream<Path> list = Files.list(dir)) {
            files = list.filter(path -> path.toString().endsWith(".java"))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list the benchmarks in " + dir, e);
        }
        Pattern method = Pattern.compile("@Benchmark\\s+public [\\w.<>\\[\\], ?]+ (\\w+)\\s*\\(");
        for (Path file : files) {
            Matcher matcher = method.matcher(read(file));
            while (matcher.find()) {
                String name = file.getFileName().toString();
                out.put(name.substring(0, name.length() - ".java".length()) + "#" + matcher.group(1), file);
            }
        }
        return out;
    }

    private static String read(Path file) {
        return RepoTree.read(file);
    }

    private static Path repoRoot() {
        return RepoTree.root();
    }
}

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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The PMD rule set in {@code tools/pmd/lightningpom-ruleset.xml} runs on every module's main sources in the
 * default {@code verify} gate and writes {@code target/pmd.xml}. This test compares those reports with
 * {@code pmd-baseline.tsv}, keyed by (rule, file): a new pair or a higher count fails, and a pair that shrank
 * or disappeared also fails so the baseline is regenerated in the same change and can only shrink.
 *
 * <p>When PMD did not run (for example a test-only module invocation) the test is skipped rather than passing
 * vacuously; its log line names the command that produces the reports.
 */
class PmdInventoryTest {

    private static final String WRITE_PROPERTY = "lightningpom.pmd.write";

    private static final String BASELINE = "pmd-baseline.tsv";

    private static final Pattern FILE = Pattern.compile("<file name=\"([^\"]+)\">(.*?)</file>", Pattern.DOTALL);

    private static final Pattern VIOLATION = Pattern.compile("<violation [^>]*rule=\"([^\"]+)\"");

    @Test
    void pmdFindingsOnlyShrink() throws IOException {
        Path root = RepoTree.root();
        List<Path> reports = reports(root);
        assumeTrue(
                !reports.isEmpty(),
                "no PMD reports under next-*/target/pmd.xml - run the verify gate (or mvn verify -DskipTests)"
                        + " and then this test");
        Map<String, Integer> current = scan(root, reports);
        Path file = root.resolve("next-archtests").resolve(BASELINE);
        if (System.getProperty(WRITE_PROPERTY) != null) {
            StringBuilder out = new StringBuilder(
                    "# PMD findings in main sources measured by PmdInventoryTest (see tools/pmd/lightningpom-ruleset.xml)."
                            + " Only shrink.\n"
                            + "# count\trule\tpath\n");
            current.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .forEach(e -> out.append(e.getValue())
                            .append('\t')
                            .append(e.getKey())
                            .append('\n'));
            Files.writeString(file, out.toString(), UTF_8);
            return;
        }
        Map<String, Integer> recorded = read(file);
        List<String> failures = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : current.entrySet()) {
            Integer before = recorded.get(entry.getKey());
            if (before == null) {
                failures.add(entry.getKey() + " adds " + entry.getValue() + " finding(s)");
            } else if (entry.getValue() > before) {
                failures.add(entry.getKey() + " grew from " + before + " to " + entry.getValue() + " findings");
            } else if (entry.getValue() < before) {
                failures.add(entry.getKey() + " shrank from " + before + " to " + entry.getValue()
                        + "; regenerate the baseline with -Dlightningpom.pmd.write=true");
            }
        }
        for (String key : recorded.keySet()) {
            if (!current.containsKey(key)) {
                failures.add(
                        key + " no longer has findings; regenerate the baseline with -Dlightningpom.pmd.write=true");
            }
        }
        assertTrue(failures.isEmpty(), "PMD ratchet failed:\n  " + String.join("\n  ", failures));
    }

    private static List<Path> reports(Path root) throws IOException {
        List<Path> out = new ArrayList<>();
        try (Stream<Path> modules = Files.list(root)) {
            for (Path module : modules.toList()) {
                String name = module.getFileName().toString();
                if (!name.startsWith("next-")) {
                    continue;
                }
                Path report = module.resolve("target").resolve("pmd.xml");
                if (Files.isRegularFile(report)) {
                    out.add(report);
                }
            }
        }
        out.sort(null);
        return out;
    }

    private static Map<String, Integer> scan(Path root, List<Path> reports) throws IOException {
        Map<String, Integer> out = new TreeMap<>();
        for (Path report : reports) {
            String xml = Files.readString(report);
            Matcher file = FILE.matcher(xml);
            while (file.find()) {
                String path = root.relativize(Path.of(file.group(1))).toString().replace(File.separatorChar, '/');
                Matcher violation = VIOLATION.matcher(file.group(2));
                while (violation.find()) {
                    out.merge(violation.group(1) + "\t" + path, 1, Integer::sum);
                }
            }
        }
        return out;
    }

    private static Map<String, Integer> read(Path file) throws IOException {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String line : Files.readAllLines(file, UTF_8)) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] columns = line.split("\t", 2);
            out.put(columns[1].trim(), Integer.parseInt(columns[0].trim()));
        }
        return out;
    }
}

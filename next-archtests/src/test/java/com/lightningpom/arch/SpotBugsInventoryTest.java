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
 * SpotBugs runs on every module's main classes in the default {@code verify} gate and writes
 * {@code target/spotbugsXml.xml}. This test compares those reports with {@code spotbugs-baseline.tsv}, keyed by
 * (bug type, class): a new pair or a higher count fails, and a pair that shrank or disappeared also fails so the
 * baseline is regenerated in the same change and can only shrink.
 *
 * <p>Findings on classes outside {@code com.lightningpom} are dependency reports, not this tree's code, and are
 * ignored. The exclude filter in {@code tools/spotbugs/lightningpom-exclude.xml} drops the immutable-value
 * exposure patterns; everything else at Low priority is registered.
 *
 * <p>When SpotBugs did not run (for example a test-only module invocation) the test is skipped rather than
 * passing vacuously; its log line names the command that produces the reports.
 */
class SpotBugsInventoryTest {

    private static final String WRITE_PROPERTY = "lightningpom.spotbugs.write";

    private static final String BASELINE = "spotbugs-baseline.tsv";

    private static final Pattern BUG =
            Pattern.compile("<BugInstance\\b[^>]*\\btype=['\"]([^'\"]+)['\"][^>]*>(.*?)</BugInstance>", Pattern.DOTALL);

    private static final Pattern CLASS = Pattern.compile("<Class\\b[^>]*\\bclassname=['\"]([^'\"]+)['\"]");

    @Test
    void spotbugsFindingsOnlyShrink() throws IOException {
        Path root = RepoTree.root();
        List<Path> reports = reports(root);
        assumeTrue(
                !reports.isEmpty(),
                "no SpotBugs reports under next-*/target/spotbugsXml.xml - run the verify gate (or"
                        + " mvn verify -DskipTests) and then this test");
        Map<String, Integer> current = scan(reports);
        Path file = root.resolve("next-archtests").resolve(BASELINE);
        if (System.getProperty(WRITE_PROPERTY) != null) {
            StringBuilder out =
                    new StringBuilder("# SpotBugs findings in main classes measured by SpotBugsInventoryTest (see"
                            + " tools/spotbugs/lightningpom-exclude.xml). Only shrink.\n"
                            + "# count\tbug\tclass\n");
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
                        + "; regenerate the baseline with -Dlightningpom.spotbugs.write=true");
            }
        }
        for (String key : recorded.keySet()) {
            if (!current.containsKey(key)) {
                failures.add(key
                        + " no longer has findings; regenerate the baseline with"
                        + " -Dlightningpom.spotbugs.write=true");
            }
        }
        assertTrue(failures.isEmpty(), "SpotBugs ratchet failed:\n  " + String.join("\n  ", failures));
    }

    private static List<Path> reports(Path root) throws IOException {
        List<Path> out = new ArrayList<>();
        try (Stream<Path> modules = Files.list(root)) {
            for (Path module : modules.toList()) {
                String name = module.getFileName().toString();
                if (!name.startsWith("next-")) {
                    continue;
                }
                Path report = module.resolve("target").resolve("spotbugsXml.xml");
                if (Files.isRegularFile(report)) {
                    out.add(report);
                }
            }
        }
        out.sort(null);
        return out;
    }

    private static Map<String, Integer> scan(List<Path> reports) throws IOException {
        Map<String, Integer> out = new TreeMap<>();
        for (Path report : reports) {
            Matcher bug = BUG.matcher(Files.readString(report, UTF_8));
            while (bug.find()) {
                Matcher declared = CLASS.matcher(bug.group(2));
                if (!declared.find()) {
                    continue;
                }
                String classname = declared.group(1);
                if (!classname.startsWith("com.lightningpom.")) {
                    continue;
                }
                out.merge(bug.group(1) + "\t" + classname, 1, Integer::sum);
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

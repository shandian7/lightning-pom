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

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * Main-source files above 400 lines are the class-size half of the 2026-12-15 scan: 68 oversized classes, with
 * the pipeline executor, graph scheduler, agent session handler and controllers at the top. The controller,
 * record and empty-catch ratchets already cover their own slices; this one records every remaining oversized
 * main-source file and refuses growth, so a new god class fails and a real extraction may only lower the
 * baseline.
 *
 * <p>File length is the metric here, matching the scan. A file that shrinks below the ceiling must have its
 * stale row removed with {@code -Dlightningpom.sourcesize.write=true}; the baseline can only shrink.
 */
class SourceSizeInventoryTest {

    private static final String WRITE_PROPERTY = "lightningpom.sourcesize.write";

    private static final String BASELINE = "source-size-baseline.tsv";

    private static final int CEILING = 400;

    @Test
    void mainSourceFilesAboveTheCeilingOnlyShrink() throws IOException {
        Map<String, Integer> current = scan();
        Path file = RepoTree.root().resolve("next-archtests").resolve(BASELINE);
        if (System.getProperty(WRITE_PROPERTY) != null) {
            StringBuilder out = new StringBuilder("# Main-source files above " + CEILING
                    + " lines measured by SourceSizeInventoryTest. Only shrink.\n" + "# lines\tpath\n");
            current.forEach(
                    (path, lines) -> out.append(lines).append('\t').append(path).append('\n'));
            Files.writeString(file, out.toString());
            return;
        }
        Map<String, Integer> recorded = read(file);
        List<String> failures = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : current.entrySet()) {
            Integer before = recorded.get(entry.getKey());
            if (before == null) {
                failures.add(entry.getKey() + " has " + entry.getValue() + " lines; split it below the " + CEILING
                        + "-line ceiling");
            } else if (entry.getValue() > before) {
                failures.add(entry.getKey() + " grew from " + before + " to " + entry.getValue() + " lines");
            } else if (entry.getValue() < before) {
                failures.add(entry.getKey() + " shrank from " + before + " to " + entry.getValue()
                        + "; regenerate the baseline with -Dlightningpom.sourcesize.write=true");
            }
        }
        for (String path : recorded.keySet()) {
            if (!current.containsKey(path)) {
                failures.add(path + " is no longer above " + CEILING
                        + " lines; regenerate the baseline with -Dlightningpom.sourcesize.write=true");
            }
        }
        assertTrue(failures.isEmpty(), "source-size ratchet failed:\n  " + String.join("\n  ", failures));
    }

    private static Map<String, Integer> scan() throws IOException {
        Path root = RepoTree.root();
        Map<String, Integer> out = new TreeMap<>();
        for (Path file : MainSources.javaFiles()) {
            int lines = LicenseHeaders.withoutHeader(Files.readAllLines(file)).size();
            if (lines > CEILING) {
                out.put(root.relativize(file).toString().replace(File.separatorChar, '/'), lines);
            }
        }
        return out;
    }

    private static Map<String, Integer> read(Path file) throws IOException {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String line : Files.readAllLines(file)) {
            if (line.isBlank() || line.trim().startsWith("#")) {
                continue;
            }
            String[] columns = line.split("\t", -1);
            out.put(columns[1].trim(), Integer.parseInt(columns[0].trim()));
        }
        return out;
    }
}

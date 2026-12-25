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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Wide records are positional construction hazards: adjacent same-typed components compile when swapped.
 * The 2026-12-15 scan found 51 records with 15+ components (largest PipelineStageView at 51). This inventory
 * records today's wide records and ratchets them: a new record at or above the threshold must be split, and
 * an existing one may only shrink. Regenerate with {@code -Dlightningpom.records.write=true}.
 */
class RecordShapeInventoryTest {

    private static final String WRITE_PROPERTY = "lightningpom.records.write";

    private static final String BASELINE = "record-shape-baseline.tsv";

    private static final int WIDE_COMPONENTS = 15;

    private static final Pattern RECORD = Pattern.compile("\\brecord\\s+([A-Za-z_]\\w*)\\s*(?:<[^>]*>)?\\s*\\(");

    @Test
    void wideRecordsOnlyShrink() throws IOException {
        Map<String, Entry> current = scan();
        Path file = RepoTree.root().resolve("next-archtests").resolve(BASELINE);
        if (System.getProperty(WRITE_PROPERTY) != null) {
            StringBuilder out = new StringBuilder(
                    "# Wide records (15+ components) measured by RecordShapeInventoryTest. Only shrink.\n"
                            + "# count\tname\tpath\n");
            current.values().stream()
                    .sorted((a, b) -> a.name.equals(b.name) ? a.path.compareTo(b.path) : a.name.compareTo(b.name))
                    .forEach(entry -> out.append(entry.count)
                            .append('\t')
                            .append(entry.name)
                            .append('\t')
                            .append(entry.path)
                            .append('\n'));
            Files.writeString(file, out.toString());
            return;
        }
        Map<String, Entry> recorded = read(file);
        List<String> failures = new ArrayList<>();
        for (Entry entry : current.values()) {
            Entry before = recorded.get(entry.key());
            if (before == null) {
                failures.add("new wide record " + entry.name + " (" + entry.count + " components) at " + entry.path
                        + "; split it or move components into value objects before adding it");
            } else if (entry.count > before.count) {
                failures.add(entry.name + " grew from " + before.count + " to " + entry.count + " components");
            } else if (entry.count < before.count) {
                failures.add(entry.name + " shrank from " + before.count + " to " + entry.count
                        + "; regenerate the baseline with -Dlightningpom.records.write=true");
            }
        }
        for (Entry before : recorded.values()) {
            if (!current.containsKey(before.key())) {
                failures.add(before.name + " is no longer a wide record (or vanished); regenerate the baseline");
            }
        }
        assertTrue(failures.isEmpty(), "wide-record ratchet failed:\n  " + String.join("\n  ", failures));
    }

    private static Map<String, Entry> scan() throws IOException {
        Path root = RepoTree.root();
        Map<String, Entry> out = new LinkedHashMap<>();
        List<Path> files = MainSources.javaFiles();
        for (Path path : files) {
            String source = stripComments(Files.readString(path));
            Matcher matcher = RECORD.matcher(source);
            while (matcher.find()) {
                int open = matcher.end() - 1;
                int close = matchingParen(source, open);
                if (close < 0) {
                    continue;
                }
                int count = componentCount(source.substring(open + 1, close));
                if (count >= WIDE_COMPONENTS) {
                    String name = matcher.group(1);
                    String rel = root.relativize(path).toString().replace('\\', '/');
                    out.put(name + "|" + rel, new Entry(name, rel, count));
                }
            }
        }
        return out;
    }

    private static int matchingParen(String source, int open) {
        int depth = 0;
        for (int index = open; index < source.length(); index++) {
            char c = source.charAt(index);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return index;
                }
            }
        }
        return -1;
    }

    private static int componentCount(String components) {
        if (components.isBlank()) {
            return 0;
        }
        int depth = 0;
        int count = 1;
        for (int index = 0; index < components.length(); index++) {
            char c = components.charAt(index);
            if (c == '<' || c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == '>' || c == ')' || c == ']' || c == '}') {
                depth--;
            } else if (c == ',' && depth == 0) {
                count++;
            }
        }
        return count;
    }

    private static String stripComments(String source) {
        return source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", "");
    }

    private static Map<String, Entry> read(Path file) throws IOException {
        Map<String, Entry> out = new LinkedHashMap<>();
        for (String line : Files.readAllLines(file)) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\t");
            Entry entry = new Entry(parts[1], parts[2], Integer.parseInt(parts[0]));
            out.put(entry.key(), entry);
        }
        return out;
    }

    private record Entry(String name, String path, int count) {
        String key() {
            return name + "|" + path;
        }
    }
}

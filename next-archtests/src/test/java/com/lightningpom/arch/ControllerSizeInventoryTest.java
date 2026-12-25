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
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Controllers are routers: authorization, request binding and a call into a use case. The 2026-12-15 scan
 * found 89 controllers totalling 13,131 lines with PipelineRunController at 934 lines (including view
 * mapping). This ratchet records every controller above 250 lines and refuses growth; a new controller over
 * the ceiling must be split. PipelineRunController additionally must stay under 300 lines and must not
 * construct the large view records directly - mapping belongs in the view assembler.
 */
class ControllerSizeInventoryTest {

    private static final String WRITE_PROPERTY = "lightningpom.controllers.write";

    private static final String BASELINE = "controller-size-baseline.tsv";

    private static final int CEILING = 250;

    private static final Pattern VIEW_CONSTRUCTION = Pattern.compile("new\\s+Pipeline[A-Za-z]*View\\s*\\(");

    @Test
    void controllerSizesOnlyShrink() throws IOException {
        Map<String, Integer> current = scan();
        Path file = RepoTree.root().resolve("next-archtests").resolve(BASELINE);
        if (System.getProperty(WRITE_PROPERTY) != null) {
            StringBuilder out = new StringBuilder("# Controllers above " + CEILING
                    + " lines measured by ControllerSizeInventoryTest. Only shrink.\n" + "# lines\tcontroller\n");
            current.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .forEach(e -> out.append(e.getValue())
                            .append('\t')
                            .append(e.getKey())
                            .append('\n'));
            Files.writeString(file, out.toString());
            return;
        }
        Map<String, Integer> recorded = read(file);
        List<String> failures = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : current.entrySet()) {
            Integer before = recorded.get(entry.getKey());
            if (before == null) {
                failures.add(entry.getKey() + " has " + entry.getValue()
                        + " lines; split the controller to stay under the " + CEILING + "-line ceiling");
            } else if (entry.getValue() > before) {
                failures.add(entry.getKey() + " grew from " + before + " to " + entry.getValue() + " lines");
            } else if (entry.getValue() < before) {
                failures.add(entry.getKey() + " shrank from " + before + " to " + entry.getValue()
                        + "; regenerate the baseline with -Dlightningpom.controllers.write=true");
            }
        }
        for (String name : recorded.keySet()) {
            if (!current.containsKey(name)) {
                failures.add(name + " is now under the ceiling or vanished; regenerate the baseline");
            }
        }
        assertTrue(failures.isEmpty(), "controller-size ratchet failed:\n  " + String.join("\n  ", failures));
    }

    @Test
    void theRunControllerIsARouterNotAMapper() throws IOException {
        Path root = RepoTree.root();
        Path runController = root.resolve(
                "next-pipeline-build/src/main/java/com/lightningpom/pipeline/controlplane/controller/PipelineRunController.java");
        String source = Files.readString(runController);
        int lines =
                LicenseHeaders.withoutHeader(Files.readAllLines(runController)).size();
        assertTrue(lines <= 300, "PipelineRunController has " + lines + " lines; the target is under 300");
        assertTrue(
                !VIEW_CONSTRUCTION.matcher(source).find(),
                "PipelineRunController constructs a pipeline view directly; delegate to PipelineRunViewAssembler");
    }

    private static Map<String, Integer> scan() throws IOException {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Path file : MainSources.javaFiles()) {
            String path = file.toString().replace('\\', '/');
            if (!path.contains("/controlplane/controller/") || !path.endsWith(".java")) {
                continue;
            }
            String source = Files.readString(file);
            if (!java.util.regex.Pattern.compile("(?m)^@RestController\\s*$")
                    .matcher(source)
                    .find()) {
                continue;
            }
            int lines = LicenseHeaders.withoutHeader(Files.readAllLines(file)).size();
            if (lines > CEILING) {
                out.put(file.getFileName().toString(), lines);
            }
        }
        return out;
    }

    private static Map<String, Integer> read(Path file) throws IOException {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String line : Files.readAllLines(file)) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\t");
            out.put(parts[1], Integer.parseInt(parts[0]));
        }
        return out;
    }
}

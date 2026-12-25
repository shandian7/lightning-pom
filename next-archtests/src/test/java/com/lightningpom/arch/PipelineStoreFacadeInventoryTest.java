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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * {@code PipelineStore} was split into consumer-sized facets (definition/run/stage/artifact/log/notification)
 * so a collaborator declares only the capability it uses. This ratchet records every main-source file that still
 * imports the aggregate facade and refuses a growing list: a new direct user fails, a genuine extraction may only
 * lower the count.
 *
 * <p>The remaining users are the composition root ({@code PipelineConfiguration}), the implementation and its
 * contract tests, and the executor half of the tick - the classes that genuinely drive several aggregates in one
 * call. They are allowed to stay, but they may not become the pattern a new collaborator copies. The port
 * definitions themselves live in {@code com.lightningpom.core.pipeline} and need no import, so they are outside
 * this metric by construction.
 *
 * <p>Regenerate the baseline with {@code -Dlightningpom.pipelinefacade.write=true}; it can only shrink.
 */
class PipelineStoreFacadeInventoryTest {

    private static final String WRITE_PROPERTY = "lightningpom.pipelinefacade.write";

    private static final String BASELINE = "pipeline-store-facade-baseline.tsv";

    private static final String FACADE_IMPORT = "import com.lightningpom.pipeline.core.pipeline.PipelineStore;";

    @Test
    void directUsersOfTheAggregateFacadeOnlyShrink() throws IOException {
        Set<String> current = scan();
        Path file = RepoTree.root().resolve("next-archtests").resolve(BASELINE);
        if (System.getProperty(WRITE_PROPERTY) != null) {
            StringBuilder out =
                    new StringBuilder("# Main-source files importing the aggregate PipelineStore facade, measured by\n"
                            + "# PipelineStoreFacadeInventoryTest. Only shrink; regenerate with\n"
                            + "# -Dlightningpom.pipelinefacade.write=true.\n" + "# path\n");
            current.forEach(path -> out.append(path).append('\n'));
            Files.writeString(file, out.toString());
            return;
        }
        Set<String> recorded = read(file);
        List<String> failures = new ArrayList<>();
        for (String path : current) {
            if (!recorded.contains(path)) {
                failures.add(path + " imports PipelineStore; inject the facet it actually uses");
            }
        }
        for (String path : recorded) {
            if (!current.contains(path)) {
                failures.add(path + " no longer imports PipelineStore; regenerate the baseline with"
                        + " -Dlightningpom.pipelinefacade.write=true");
            }
        }
        assertTrue(failures.isEmpty(), "pipeline-store facade ratchet failed:\n  " + String.join("\n  ", failures));
    }

    private static Set<String> scan() throws IOException {
        Path root = RepoTree.root();
        Set<String> out = new TreeSet<>();
        for (Path file : MainSources.javaFiles()) {
            if (RepoTree.read(file).contains(FACADE_IMPORT)) {
                out.add(root.relativize(file).toString().replace(java.io.File.separatorChar, '/'));
            }
        }
        return out;
    }

    private static Set<String> read(Path file) throws IOException {
        Set<String> out = new LinkedHashSet<>();
        for (String line : Files.readAllLines(file)) {
            if (line.isBlank() || line.trim().startsWith("#")) {
                continue;
            }
            out.add(line.trim());
        }
        return out;
    }
}

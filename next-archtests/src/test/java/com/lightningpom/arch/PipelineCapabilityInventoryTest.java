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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.MenuCatalog;
import com.lightningpom.core.security.MenuItem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The pipeline console surface as a guard, not an inventory: every capability the gap list asked for
 * (grant page, operation-level buttons, dry-run, large-graph windowing, route refusal) has a page, a
 * route, an API wrapper and both translations. A refactor that drops one of them reds here before a
 * reviewer has to notice the missing page by hand.
 */
class PipelineCapabilityInventoryTest {

    private static final Path ROOT = RepoTree.root();

    @Test
    void theConsoleShipsEveryPipelineCapabilityPage() {
        for (String file : List.of(
                "ui/src/screens/Pipelines.tsx",
                "ui/src/screens/pipeline/PipelineRunGraph.tsx",
                "ui/src/screens/pipeline/PipelineChains.tsx",
                "ui/src/screens/pipeline/PipelineGrants.tsx",
                "ui/src/screens/pipeline/PipelineTemplates.tsx",
                "ui/src/screens/pipeline/PipelineAdmission.tsx")) {
            Path path = ROOT.resolve(file);
            assertTrue(Files.isRegularFile(path), file + " is missing");
            assertFalse(RepoTree.read(path).isBlank(), file + " is empty");
        }
    }

    @Test
    void theGrantPageIsWiredToItsApiAndBothLanguages() {
        String api = pipelineApiSource();
        for (String symbol : List.of(
                "listPipelineGrants",
                "createPipelineGrant",
                "approvePipelineGrant",
                "revokePipelineGrant",
                "listPipelineChainEventsForChain",
                "PipelineGrantView",
                "PipelineGrantWrite")) {
            assertTrue(api.contains(symbol), "api/pipeline no longer exports " + symbol);
        }

        String pipelines = RepoTree.read(ROOT.resolve("ui/src/screens/Pipelines.tsx"));
        assertTrue(pipelines.contains("PipelineGrants"), "the grant page is no longer mounted");
        assertTrue(pipelines.contains("'grants'"), "the grants hash route is gone");
        assertTrue(pipelines.contains("MANAGE_PIPELINE_GRANTS"), "the grant action gate is gone");
        assertTrue(pipelines.contains("status=\"403\""), "the page-level 403 result is gone");

        for (String messages :
                List.of("ui/src/screens/pipeline/i18n/messages-zh.ts", "ui/src/screens/pipeline/i18n/messages-en.ts")) {
            String text = RepoTree.read(ROOT.resolve(messages));
            for (String key : List.of(
                    "'menu.pipelines.grants'",
                    "'menu.pipelines.chains'",
                    "'menu.pipelines.templates'",
                    "'menu.pipelines.quota'",
                    "'pipelines.grants.title'",
                    "'pipelines.grants.scope.TRIGGER'")) {
                assertTrue(text.contains(key), messages + " is missing " + key);
            }
        }
    }

    @Test
    void pipelineButtonsKeepTheirOperationGranularity() {
        Map<String, Action> expected = Map.of(
                "pipelines.run", Action.RUN_PIPELINES,
                "pipelines.cancel", Action.CANCEL_PIPELINES,
                "pipelines.rerun", Action.RUN_PIPELINES,
                "pipelines.chains", Action.MANAGE_PIPELINE_CHAINS,
                "pipelines.grants", Action.MANAGE_PIPELINE_GRANTS,
                "pipelines.templates", Action.MANAGE_PIPELINE_TEMPLATES,
                "pipelines.quota", Action.MANAGE_PIPELINE_QUOTA);
        for (Map.Entry<String, Action> entry : expected.entrySet()) {
            MenuItem item = MenuCatalog.all().stream()
                    .filter(menu -> menu.code().equals(entry.getKey()))
                    .findFirst()
                    .orElse(null);
            assertNotNull(item, entry.getKey() + " is no longer in the menu catalog");
            assertEquals(entry.getValue(), item.action(), entry.getKey() + " lost its operation action");
        }
    }

    /** The pipeline API facade plus its per-sub-domain modules; the facade re-exports them. */
    private static String pipelineApiSource() {
        StringBuilder out = new StringBuilder(RepoTree.read(ROOT.resolve("ui/src/api/pipeline.ts")));
        Path dir = ROOT.resolve("ui/src/api/pipeline");
        if (Files.isDirectory(dir)) {
            try (var files = Files.list(dir)) {
                files.filter(path -> path.toString().endsWith(".ts"))
                        .sorted()
                        .forEach(path -> out.append('\n').append(RepoTree.read(path)));
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
        return out.toString();
    }

    /** The pipelines screen plus every component it delegates to under screens/pipeline. */
    private static String pipelineConsoleSource() {
        StringBuilder out = new StringBuilder(RepoTree.read(ROOT.resolve("ui/src/screens/Pipelines.tsx")));
        Path dir = ROOT.resolve("ui/src/screens/pipeline");
        try (var files = Files.walk(dir)) {
            files.filter(path -> path.toString().endsWith(".tsx")).sorted().forEach(path -> {
                out.append('\n').append(RepoTree.read(path));
            });
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return out.toString();
    }

    @Test
    void theConsolePassesDryRunAndMarksTheRun() {
        String pipelines = pipelineConsoleSource();
        assertTrue(
                pipelines.contains("startPipeline(id, undefined, undefined, 5, true)"),
                "the definition list no longer sends dryRun=true");
        assertTrue(pipelines.contains("pipelines.dryRunAction"), "the dry-run button label is gone");

        String graph = RepoTree.read(ROOT.resolve("ui/src/screens/pipeline/PipelineRunGraph.tsx"));
        assertTrue(graph.contains("executionMode === 'DRY_RUN'"), "the run graph no longer marks DRY_RUN");
        assertTrue(graph.contains("pipelines.graph.dryRun"), "the run graph dry-run label is gone");
        assertTrue(graph.contains("VIRTUALIZE_AFTER"), "the large-graph threshold is gone");
        assertTrue(graph.contains("WINDOW_COLUMNS"), "the large-graph window size is gone");
        assertTrue(graph.contains("pipelines.graph.windowAll"), "the show-all escape hatch is gone");
    }
}

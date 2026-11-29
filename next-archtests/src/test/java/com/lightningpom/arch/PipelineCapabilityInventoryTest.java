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
        String api = RepoTree.read(ROOT.resolve("ui/src/api/pipeline.ts"));
        for (String symbol : List.of(
                "listPipelineGrants",
                "createPipelineGrant",
                "approvePipelineGrant",
                "revokePipelineGrant",
                "listPipelineChainEventsForChain",
                "PipelineGrantView",
                "PipelineGrantWrite")) {
            assertTrue(api.contains(symbol), "api/pipeline.ts no longer exports " + symbol);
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

    @Test
    void theConsolePassesDryRunAndMarksTheRun() {
        String pipelines = RepoTree.read(ROOT.resolve("ui/src/screens/Pipelines.tsx"));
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

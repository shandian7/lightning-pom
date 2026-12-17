package com.lightningpom.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.controlplane.ai.ModelView;
import com.lightningpom.controlplane.application.UpgradeJobService;
import com.lightningpom.controlplane.pipeline.view.PipelineGraphNodeView;
import com.lightningpom.controlplane.pipeline.view.PipelineRunView;
import com.lightningpom.controlplane.pipeline.view.PipelineStageView;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/**
 * Grouped view records keep the flat accessors and flat JSON field names the console and the older callers
 * already read. Each fixture builds the legacy flat constructor, exercises every zero-arg accessor and the
 * serialized field names, so a grouping change cannot quietly rename a response field.
 */
class GroupedViewRecordsTest {

    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ID2 = UUID.fromString("00000000-0000-0000-0000-000000000002");

    private static void callAccessors(Object view) {
        for (Method method : view.getClass().getDeclaredMethods()) {
            if (method.getParameterCount() != 0
                    || Modifier.isStatic(method.getModifiers())
                    || method.getName().equals("toString")
                    || method.getName().equals("hashCode")) {
                continue;
            }
            try {
                method.setAccessible(true);
                method.invoke(view);
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError("accessor " + method.getName() + " failed", failure);
            }
        }
    }

    private static String json(Object value) {
        return new ObjectMapper().writeValueAsString(value);
    }

    @Test
    void pipelineViewsKeepTheirFlatAccessorsAndJsonFields() {
        PipelineRunView run = new PipelineRunView(
                ID, ID2, 4, 7L, null, null, "owner", null, null, null, null, null, null, null, 2, 3, null, 4, null,
                null, null, null, null, null, null, 1, 2, Map.of(), Map.of());
        PipelineStageView stage = new PipelineStageView(
                ID, "build", 1, "cmd", null, 1, "{}", "{}", null, ID2, null, null, null, List.of(), null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, "inst", 0,
                "{}", null, null, 2, 1, null, null, null, null, Map.of(), null, null, 0, null, null, null, null);
        PipelineGraphNodeView node = new PipelineGraphNodeView(
                "n1", "p1", "build", null, 0, null, null, null, 1, 1, "inst", 0, "cmd", "{}", null, null, null, null,
                null, null, null, null, null, null, null, Map.of());
        PipelineStageDefinitionView definitionStage = new PipelineStageDefinitionView(
                "build", null, 0, 1, null, "{}", null, null, 60, true, null, List.of(), null, null, null, null, null,
                null, List.of(), null, null);
        PipelineDefinitionView definition = new PipelineDefinitionView(
                ID,
                "name",
                "description",
                true,
                3,
                2,
                8,
                100,
                true,
                null,
                3600,
                List.of(),
                null,
                5L,
                10L,
                20L,
                List.of(definitionStage));
        PipelineSimulationView simulation = new PipelineSimulationView(
                ID,
                ID2,
                List.of("build"),
                List.of(List.of("build")),
                List.of("build"),
                Map.of(),
                Map.of(),
                1,
                1,
                0,
                List.of(),
                List.of(),
                true,
                10L,
                20L);
        PipelineTemplateStageView templateStage = new PipelineTemplateStageView(
                "build", null, 0, 1, null, "{}", null, null, 60, true, null, List.of(), null, null, null, null, null,
                null, List.of(), null, null);

        callAccessors(run);
        callAccessors(stage);
        callAccessors(node);
        callAccessors(definition);
        callAccessors(definitionStage);
        callAccessors(simulation);
        callAccessors(templateStage);

        String runJson = json(run);
        assertTrue(runJson.contains("\"runNo\":7"), runJson);
        assertTrue(runJson.contains("\"callDepth\":1"), runJson);
        assertFalse(runJson.contains("\"identity\""), runJson);
        assertFalse(runJson.contains("\"lineage\""), runJson);
        String stageJson = json(stage);
        assertTrue(stageJson.contains("\"stageKey\":\"build\""), stageJson);
        assertTrue(stageJson.contains("\"instanceKey\":\"inst\""), stageJson);
        assertFalse(stageJson.contains("\"identity\""), stageJson);
        String simulationJson = json(simulation);
        assertTrue(simulationJson.contains("\"dryRun\":true"), simulationJson);
        assertFalse(simulationJson.contains("\"retention\""), simulationJson);
    }

    @Test
    void serviceOperationalAndCatalogViewsKeepTheirFlatFields() {
        ServiceBody body = new ServiceBody(
                ID.toString(),
                "svc",
                "JAR",
                "Main",
                null,
                null,
                null,
                null,
                null,
                Map.of(),
                null,
                true,
                1024L,
                2,
                null,
                null,
                null,
                30,
                3);
        ConstantServiceView service = new ConstantServiceView(
                ID,
                ID2,
                "svc",
                "JAR",
                "Main",
                null,
                null,
                null,
                ID,
                null,
                false,
                "ON_FAILURE",
                true,
                1024L,
                2,
                "NONE",
                null,
                null,
                30,
                3,
                1L,
                "owner",
                10L,
                "editor",
                20L,
                new RuntimeView("RUNNING", "RUNNING", 1L, 0, 0, null, 10L, 1L, "OK", null));
        McpServerView server = new McpServerView(
                ID,
                "server",
                "description",
                "HTTP",
                "http://x",
                true,
                1000,
                false,
                List.of(),
                "owner",
                10L,
                "editor",
                20L,
                2,
                1,
                1,
                0);
        McpToolView tool = new McpToolView(
                ID,
                ID2,
                "tool",
                "description",
                Map.of(),
                Map.of(),
                "{}",
                "sha",
                Map.of(),
                true,
                "APPROVED",
                "LOW",
                "sha",
                "reviewer",
                30L,
                10L,
                20L,
                40L);
        OpsView ops = new OpsView(5L, 1, 1, 0, 0, 2, 0, 0, 0, 0, 1, 0, 0, 0, 0L, true, true, List.of());
        CommandRunView command = new CommandRunView(
                "run-1",
                "agent-1",
                "cmd-1",
                null,
                "COMPLETED",
                null,
                0,
                "sha",
                10,
                "sha",
                0,
                false,
                false,
                false,
                "policy",
                "root",
                "bin",
                List.of(),
                "sha",
                null,
                null,
                10L,
                20L,
                30L,
                List.of(new CommandRunView.Transition(
                        1L, "COMPLETED", 30L, 0, null, "sha", 10, "sha", 0, false, false)));
        ChainEventView event =
                new ChainEventView(ID, ID2, ID, ID2, ID, "downstream", null, null, null, null, ID, 1, null, 10L, 20L);
        GrantView grant = new GrantView(
                ID,
                ID2,
                null,
                ID,
                "counterparty",
                ID2,
                "upstream",
                ID,
                "downstream",
                Set.of(),
                true,
                true,
                null,
                10L,
                20L);
        RuleView rule = new RuleView(
                ID, "rule", null, null, true, null, 5, 10, true, null, List.of(), List.of(), "owner", 10L, "editor",
                20L);
        UpgradeJobService.JobView job = new UpgradeJobService.JobView(
                ID.toString(),
                "agent",
                ID2.toString(),
                "agent-1",
                "1.0",
                "1.1",
                "DOWNLOADING",
                50,
                "detail",
                "package",
                "sha",
                "owner",
                "2026-01-01T00:00:00Z",
                "2026-01-01T00:01:00Z",
                true);
        ModelView model = new ModelView(
                ID, ID2, "OPENAI", "OpenAI", true, "CHAT", "gpt", "GPT", Map.of(), Map.of(), 1, true, true, true,
                Map.of(), true, true);

        callAccessors(body);
        callAccessors(service);
        callAccessors(server);
        callAccessors(tool);
        callAccessors(ops);
        callAccessors(command);
        callAccessors(event);
        callAccessors(grant);
        callAccessors(rule);
        callAccessors(job);
        callAccessors(model);

        String serverJson = json(server);
        assertTrue(serverJson.contains("\"name\":\"server\""), serverJson);
        assertTrue(serverJson.contains("\"totalToolCount\":2"), serverJson);
        assertFalse(serverJson.contains("\"identity\""), serverJson);
        assertFalse(serverJson.contains("\"toolCounts\""), serverJson);
        String commandJson = json(command);
        assertTrue(commandJson.contains("\"runId\":\"run-1\""), commandJson);
        assertTrue(commandJson.contains("\"exitCode\":0"), commandJson);
        assertFalse(commandJson.contains("\"identity\""), commandJson);
        assertFalse(commandJson.contains("\"proof\""), commandJson);
        String opsJson = json(ops);
        assertTrue(opsJson.contains("\"staleMinutes\":5"), opsJson);
        assertTrue(opsJson.contains("\"members\":1"), opsJson);
        assertFalse(opsJson.contains("\"summary\""), opsJson);
        String modelJson = json(model);
        assertTrue(modelJson.contains("\"modelName\":\"gpt\""), modelJson);
        assertFalse(modelJson.contains("\"spec\""), modelJson);
    }
}

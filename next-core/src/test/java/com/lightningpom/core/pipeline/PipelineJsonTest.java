package com.lightningpom.core.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 快照 JSON 的确定性、转义和不可变性。 */
class PipelineJsonTest {

    private static final Instant NOW = Instant.parse("2026-11-25T10:00:00Z");

    @Test
    void aNotifyConfigWithNoLeadingFieldsIsStillValidJson() {
        UUID channel = UUID.fromString("00000000-0000-0000-0000-000000000002");
        PipelineStageConfig config = PipelineStageConfig.notify(channel, "PIPELINE_RUN_RESULT", Map.of());

        String json = PipelineJson.writeConfig(config);

        // `targets` is written after fields a NOTIFY config does not have; an unconditional comma produced
        // `{,"targets":[]...}`, which every parser refuses. The leading brace must be followed by a name.
        assertEquals("{\"targets\":[],\"channelId\":\"" + channel + "\",\"templateId\":\"PIPELINE_RUN_RESULT\"}", json);
    }

    @Test
    void releaseTargetsAreACompleteJsonArray() {
        UUID agent = UUID.fromString("00000000-0000-0000-0000-000000000001");
        PipelineReleaseTargetConfig target = new PipelineReleaseTargetConfig(agent, "root", "app", true, null);
        PipelineStageConfig config = PipelineStageConfig.release("build-app", List.of(target), null, null);

        String json = PipelineJson.writeConfig(config);

        assertEquals(
                "{\"upstreamStageKey\":\"build-app\",\"targets\":[{\"agentId\":\"" + agent
                        + "\",\"rootId\":\"root\",\"path\":\"app\",\"replaceExisting\":true,\"upstreamStageKey\":null}]}",
                json);
        assertTrue(json.indexOf("targets\":[") < json.indexOf("upstreamStageKey\":null"));
    }

    @Test
    void stringsEscapeQuotesBackslashesAndEveryControlCharacter() {
        PipelineStageConfig config = PipelineStageConfig.notify(
                UUID.randomUUID(),
                "PIPELINE_RUN_RESULT",
                Map.of("value", "quote\" slash\\ line\n tab\t control\u0001"));

        String json = PipelineJson.writeConfig(config);

        assertTrue(json.contains("quote\\\" slash\\\\ line\\n tab\\t control\\u0001"), json);
        assertFalse(json.contains("\u0001"));
    }

    @Test
    void mapsAreSortedSoEquivalentConfigsWriteTheSameBytes() {
        Map<String, String> first = new LinkedHashMap<>();
        first.put("z", "last");
        first.put("a", "first");
        Map<String, String> second = new LinkedHashMap<>();
        second.put("a", "first");
        second.put("z", "last");

        UUID channel = UUID.randomUUID();
        assertEquals(
                PipelineJson.writeConfig(PipelineStageConfig.notify(channel, "PIPELINE_RUN_RESULT", first)),
                PipelineJson.writeConfig(PipelineStageConfig.notify(channel, "PIPELINE_RUN_RESULT", second)));
    }

    @Test
    void definitionAndStageSnapshotsDoNotFollowLaterMutation() {
        List<PipelineStageDefinition> stages = new ArrayList<>();
        stages.add(definition("build-app", PipelineStageKind.BUILD, 0));
        PipelineDefinition definition = new PipelineDefinition(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "release",
                "",
                true,
                1,
                1,
                "owner",
                NOW,
                "owner",
                NOW,
                null,
                stages);
        PipelineDefinitionSnapshot snapshot = PipelineDefinitionSnapshot.of(definition);

        stages.clear();
        assertEquals(1, snapshot.stages().size());
        assertThrows(
                UnsupportedOperationException.class, () -> snapshot.stages().clear());
        assertEquals("build-app", snapshot.stages().getFirst().stageKey());
    }

    @Test
    void phaseTwoSnapshotFieldsAreWrittenWithoutDroppingParallelGroups() {
        PipelineStageConfig config = PipelineStageConfig.scriptFanout(
                UUID.randomUUID(), List.of(UUID.randomUUID(), UUID.randomUUID()), Map.of(), Map.of(), Map.of());
        PipelineStageSnapshot stage = new PipelineStageSnapshot(
                "checks",
                PipelineStageKind.SCRIPT,
                0,
                1,
                config,
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                "compliance");
        String json =
                PipelineJson.writeSnapshot(new PipelineDefinitionSnapshot("pipeline", "", true, 2, List.of(stage)));

        assertTrue(json.contains("\"parallelGroup\":\"compliance\""), json);
        assertTrue(json.contains("\"agentIds\":["), json);
    }

    private static PipelineStageDefinition definition(String key, PipelineStageKind kind, int position) {
        PipelineStageConfig config = kind == PipelineStageKind.BUILD
                ? PipelineStageConfig.build(UUID.randomUUID())
                : PipelineStageConfig.notify(UUID.randomUUID(), "PIPELINE_RUN_RESULT", Map.of());
        return new PipelineStageDefinition(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                key,
                kind,
                position,
                1,
                config,
                PipelineJson.writeConfig(config),
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                NOW,
                NOW);
    }
}

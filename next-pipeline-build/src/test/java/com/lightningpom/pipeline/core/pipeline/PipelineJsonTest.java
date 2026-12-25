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
package com.lightningpom.pipeline.core.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineReleaseTargetConfig;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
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

    @Test
    void v2OptionsAndAdvancedOrchestrationAreWrittenWithoutLosingFields() {
        PipelineDefinitionOptions options = new PipelineDefinitionOptions(
                2,
                16,
                200,
                PipelineFailurePolicy.STOP_BRANCH,
                7200,
                List.of(new PipelineParameter(
                        "env",
                        PipelineParameter.Type.STRING,
                        false,
                        "prod",
                        List.of("staging", "prod"),
                        "target",
                        false)),
                new PipelineConcurrency("deploy-${params.env}", 2, 8, PipelineConcurrency.OnLimit.FAIL, 3600, 9));
        PipelineRetry retry = new PipelineRetry(
                3,
                PipelineRetry.Backoff.FIXED,
                10,
                60,
                List.of(PipelineRetry.On.FAILED, PipelineRetry.On.ABNORMAL),
                "stages.build.outputs.retryable == true");
        PipelineMatrix matrix = new PipelineMatrix(
                Map.of("os", List.of("linux", "darwin")),
                List.of(Map.of("os", "windows")),
                List.of(Map.of("os", "darwin")),
                3,
                PipelineMatrix.FailureMode.QUORUM,
                2,
                1,
                PipelineMatrix.Collect.MAP);
        PipelineRepeat repeat = new PipelineRepeat(
                PipelineRepeat.Mode.WHILE,
                null,
                "repeat.index < 3",
                "repeat.outputs.done == true",
                10,
                1,
                "outputs.results",
                PipelineMatrix.FailureMode.ANY,
                2);
        PipelineSubPipeline pipeline = new PipelineSubPipeline(
                UUID.randomUUID().toString(),
                7L,
                PipelineSubPipeline.Mode.ASYNC,
                Map.of("env", "params.env"),
                Map.of("digest", "outputs.digest"),
                Map.of("bundle", "artifacts.bundle"),
                false);
        PipelineOutput output = new PipelineOutput(
                "digest",
                PipelineParameter.Type.JSON,
                "outputs.digest",
                false,
                "digest",
                Map.of("type", "object"),
                PipelineMatrix.Collect.FIRST);
        PipelineStageOrchestration orchestration = new PipelineStageOrchestration(
                "params.env == 'prod'",
                new PipelineJoin(PipelineJoin.Mode.QUORUM, 2, true),
                retry,
                matrix,
                repeat,
                pipeline,
                List.of(output),
                "deploy-${params.env}",
                new PipelineApprovalPolicy(PipelineApprovalPolicy.Scope.BRANCH, 2, "FAIL"),
                PipelineFailurePolicy.STOP_BRANCH);
        PipelineStageSnapshot stage = new PipelineStageSnapshot(
                "deploy",
                PipelineStageKind.PIPELINE,
                3,
                1,
                PipelineStageConfig.empty(),
                PipelineFailurePolicy.STOP_BRANCH,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(new PipelineDependency("build-a", "SUCCESS"), new PipelineDependency("build-b", "ALWAYS")),
                orchestration);

        String json = PipelineJson.writeStages(List.of(stage));

        assertTrue(json.contains("\"dependsOn\":["), json);
        assertTrue(json.contains("\"failurePolicy\":\"STOP_BRANCH\""), json);
        assertTrue(json.contains("\"backoff\":\"FIXED\""), json);
        assertTrue(json.contains("\"axes\":{"), json);
        assertTrue(json.contains("\"mode\":\"WHILE\""), json);
        assertTrue(json.contains("\"definitionId\":\""), json);
        assertTrue(json.contains("\"outputMapping\":{"), json);
        assertTrue(json.contains("\"scope\":\"BRANCH\""), json);
        assertTrue(json.contains("\"collect\":\"FIRST\""), json);

        String optionsJson = PipelineJson.writeDefinitionOptions(options);
        assertTrue(optionsJson.contains("\"formatVersion\":2"), optionsJson);
        assertTrue(optionsJson.contains("\"enum\":[\"staging\",\"prod\"]"), optionsJson);
        assertTrue(optionsJson.contains("\"default\":\"prod\""), optionsJson);
        assertTrue(optionsJson.contains("\"onLimit\":\"FAIL\""), optionsJson);
    }

    @Test
    void genericJsonValuesAreDeterministicAndUnsupportedValuesAreRefused() {
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("z", List.of("last", 2));
        first.put("a", Map.of("enabled", true));
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("a", Map.of("enabled", true));
        second.put("z", List.of("last", 2));

        assertEquals(PipelineJson.writeValue(first), PipelineJson.writeValue(second));
        assertEquals("{\"a\":{\"enabled\":true},\"z\":[\"last\",2]}", PipelineJson.writeValue(first));
        assertThrows(IllegalArgumentException.class, () -> PipelineJson.writeValue(new Object()));
    }

    @Test
    void v1SnapshotsDoNotGainV2Options() {
        PipelineStageConfig config = PipelineStageConfig.build(UUID.randomUUID());
        PipelineStageSnapshot stage = new PipelineStageSnapshot(
                "build",
                PipelineStageKind.BUILD,
                0,
                1,
                config,
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null);
        String json =
                PipelineJson.writeSnapshot(new PipelineDefinitionSnapshot("pipeline", "", true, 1, List.of(stage)));

        assertFalse(json.contains("\"options\""));
        assertFalse(json.contains("\"dependsOn\""));
        assertFalse(json.contains("\"orchestration\""));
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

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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineStageKind;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PipelineSimulationPlannerTest {

    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");
    private static final PipelineFeatures FEATURES =
            new PipelineFeatures(true, true, true, true, true, true, true, false, false, false, false);

    @Test
    void predictsWavesConditionsAndTheCriticalPathWithoutRuns() {
        PipelineDefinitionSnapshot snapshot = new PipelineDefinitionSnapshot(
                "simulation",
                "",
                true,
                1,
                List.of(
                        stage("a", 0, List.of(), null),
                        stage("b", 1, List.of(), "false"),
                        stage("c", 2, List.of("a"), null)),
                false,
                PipelineDefinitionOptions.v2Defaults(),
                PipelineExecutionMode.EXECUTE);

        PipelineSimulationPlanner.Result result = PipelineSimulationPlanner.plan(
                snapshot,
                new PipelineSimulationRequest(Map.of(), Map.of()),
                NOW,
                ZoneOffset.UTC,
                FEATURES,
                Duration.ofMillis(100));

        assertEquals(List.of("a", "b", "c"), result.topologicalOrder());
        assertEquals(List.of(List.of("a"), List.of("c")), result.readyWaves());
        assertEquals(List.of("a", "c"), result.criticalPath());
        assertEquals(1, result.expectedConcurrencyPeak());
        assertTrue(result.warnings().contains("b: CONDITION_FALSE"));
        assertTrue(result.errors().isEmpty());
    }

    @Test
    void simulatedFailureStopsDescendantsUnderTheDefaultPolicy() {
        PipelineDefinitionSnapshot snapshot = new PipelineDefinitionSnapshot(
                "simulation",
                "",
                true,
                1,
                List.of(stage("a", 0, List.of(), null), stage("b", 1, List.of("a"), null)),
                false,
                PipelineDefinitionOptions.v2Defaults(),
                PipelineExecutionMode.EXECUTE);

        PipelineSimulationPlanner.Result result = PipelineSimulationPlanner.plan(
                snapshot,
                new PipelineSimulationRequest(Map.of(), Map.of("a", "FAILED")),
                NOW,
                ZoneOffset.UTC,
                FEATURES,
                Duration.ofMillis(100));

        assertEquals(List.of(List.of("a")), result.readyWaves());
        assertTrue(result.warnings().contains("SIMULATED_FAILURE: a"));
        assertTrue(result.warnings().contains("b: PREVIOUS_FAILED"));
    }

    @Test
    void countsMatrixAndRepeatInstancesAndExplainsFinalizers() {
        PipelineDefinitionOptions options = new PipelineDefinitionOptions(
                2,
                8,
                100,
                PipelineFailurePolicy.STOP_PIPELINE,
                86400,
                List.of(
                        new PipelineParameter("systems", PipelineParameter.Type.JSON, true, null, List.of(), "", false),
                        new PipelineParameter("items", PipelineParameter.Type.JSON, true, null, List.of(), "", false)),
                null);
        PipelineStageSnapshot matrix = new PipelineStageSnapshot(
                "matrix",
                PipelineStageKind.NOTIFY,
                0,
                1,
                PipelineStageConfig.notify(java.util.UUID.randomUUID(), "PIPELINE_RUN_RESULT", Map.of()),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        new PipelineMatrix(
                                Map.of("os", "params.systems"),
                                List.of(Map.of("os", "extra")),
                                List.of(),
                                10,
                                PipelineMatrix.FailureMode.ALL,
                                null,
                                null,
                                PipelineMatrix.Collect.LIST),
                        null,
                        null,
                        List.of(),
                        null,
                        null));
        PipelineStageSnapshot repeat = new PipelineStageSnapshot(
                "repeat",
                PipelineStageKind.NOTIFY,
                1,
                1,
                PipelineStageConfig.notify(java.util.UUID.randomUUID(), "PIPELINE_RUN_RESULT", Map.of()),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        new PipelineRepeat(
                                PipelineRepeat.Mode.FOR_EACH,
                                "params.items",
                                null,
                                null,
                                10,
                                2,
                                "items",
                                PipelineMatrix.FailureMode.ALL,
                                null),
                        null,
                        List.of(),
                        null,
                        null));
        PipelineStageSnapshot finalizer = new PipelineStageSnapshot(
                "finalizer",
                PipelineStageKind.NOTIFY,
                2,
                1,
                PipelineStageConfig.notify(java.util.UUID.randomUUID(), "PIPELINE_RUN_RESULT", Map.of()),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_FAILURE,
                60,
                true,
                null,
                List.of(),
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), null, null, null, null, List.of(), null, null));
        PipelineDefinitionSnapshot snapshot = new PipelineDefinitionSnapshot(
                "simulation",
                "",
                true,
                1,
                List.of(matrix, repeat, finalizer),
                false,
                options,
                PipelineExecutionMode.EXECUTE);
        PipelineSimulationRequest request = new PipelineSimulationRequest(
                Map.of("systems", List.of("linux", "mac"), "items", List.of(1, 2, 3)),
                Map.of("repeat", "NOT_TERMINAL"),
                Map.of(),
                false);

        PipelineSimulationPlanner.Result result = PipelineSimulationPlanner.plan(
                snapshot, request, NOW, ZoneOffset.UTC, FEATURES, Duration.ofMillis(100));

        assertEquals(3, result.matrixInstances());
        assertEquals(3, result.loopInstances());
        assertEquals(2, result.expectedConcurrencyPeak());
        assertTrue(result.warnings().contains("finalizer: RUN_IF_NOT_MET"));
        assertTrue(result.errors().contains("repeat: invalid simulated status NOT_TERMINAL"));
    }

    private static PipelineStageSnapshot stage(String key, int position, List<String> dependencies, String when) {
        return new PipelineStageSnapshot(
                key,
                PipelineStageKind.NOTIFY,
                position,
                1,
                PipelineStageConfig.notify(java.util.UUID.randomUUID(), "PIPELINE_RUN_RESULT", Map.of()),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                dependencies.stream()
                        .map(dependency -> new PipelineDependency(dependency, "SUCCESS"))
                        .toList(),
                new PipelineStageOrchestration(
                        when, PipelineJoin.all(), null, null, null, null, List.of(), null, null));
    }
}

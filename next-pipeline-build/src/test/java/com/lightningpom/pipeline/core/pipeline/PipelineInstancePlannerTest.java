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
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class PipelineInstancePlannerTest {

    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");
    private static final PipelineFeatures FEATURES =
            new PipelineFeatures(true, true, true, true, true, true, true, true, false, false, false);

    @Test
    void matrixExpansionIsStableAndAppliesIncludeThenExclude() {
        PipelineMatrix matrix = new PipelineMatrix(
                Map.of(
                        "os", List.of("linux", "darwin"),
                        "arch", List.of("amd64", "arm64")),
                List.of(Map.of("os", "linux", "arch", "riscv64")),
                List.of(Map.of("os", "darwin", "arch", "amd64")),
                10,
                PipelineMatrix.FailureMode.ALL,
                null,
                1,
                PipelineMatrix.Collect.LIST);
        PipelineStageSnapshot stage = stage(PipelineStageKind.BUILD, null, matrix, null);

        PipelineInstancePlan first = PipelineInstancePlanner.initial(stage, environment(stage, Map.of()));
        PipelineInstancePlan second = PipelineInstancePlanner.initial(stage, environment(stage, Map.of()));

        assertEquals(4, first.instances().size());
        assertEquals(
                List.of(
                        Map.of("os", "linux", "arch", "amd64"),
                        Map.of("os", "linux", "arch", "arm64"),
                        Map.of("os", "darwin", "arch", "arm64"),
                        Map.of("os", "linux", "arch", "riscv64")),
                first.instances().stream()
                        .map(PipelineInstanceSpec::matrixValues)
                        .toList());
        assertEquals(
                first.instances().stream()
                        .map(PipelineInstanceSpec::instanceKey)
                        .toList(),
                second.instances().stream()
                        .map(PipelineInstanceSpec::instanceKey)
                        .toList());
        assertEquals(
                4,
                first.instances().stream()
                        .map(PipelineInstanceSpec::instanceKey)
                        .distinct()
                        .count());
        assertTrue(
                first.instances().stream().allMatch(spec -> spec.instanceKey().length() == 64));
    }

    @Test
    void expandsFiveHundredInstancesAcrossBoundedStagesWithinTheTickBudget() {
        PipelineMatrix matrix = new PipelineMatrix(
                Map.of("item", IntStream.range(0, 100).boxed().toList()),
                List.of(),
                List.of(),
                100,
                PipelineMatrix.FailureMode.ALL,
                null,
                1,
                PipelineMatrix.Collect.LIST);

        int instances = assertTimeout(Duration.ofSeconds(2), () -> {
            int total = 0;
            for (int index = 0; index < 5; index++) {
                PipelineStageSnapshot stage = stage(PipelineStageKind.BUILD, null, matrix, null);
                total += PipelineInstancePlanner.initial(stage, environment(stage, Map.of()))
                        .instances()
                        .size();
            }
            return total;
        });

        assertEquals(500, instances);
    }

    @Test
    void dynamicAxesAndScriptFanoutTargetsParticipateInTheInstanceKey() {
        PipelineMatrix matrix = new PipelineMatrix(
                Map.of("os", "params.targets"),
                List.of(),
                List.of(),
                10,
                PipelineMatrix.FailureMode.ALL,
                null,
                1,
                PipelineMatrix.Collect.LIST);
        PipelineStageSnapshot stage = stage(
                PipelineStageKind.SCRIPT,
                PipelineStageConfig.scriptFanout(
                        UUID.randomUUID(), List.of(UUID.randomUUID(), UUID.randomUUID()), Map.of(), Map.of(), Map.of()),
                matrix,
                null);
        PipelineInstancePlanner.Environment environment = environment(
                stage,
                Map.of(
                        "targets",
                        new PipelineParameter(
                                "targets", PipelineParameter.Type.JSON, false, null, List.of(), "", false)),
                Map.of("targets", List.of("linux", "darwin")));

        PipelineInstancePlan plan = PipelineInstancePlanner.initial(stage, environment);

        assertEquals(4, plan.instances().size());
        assertEquals(
                2,
                plan.instances().stream()
                        .map(PipelineInstanceSpec::targetKey)
                        .distinct()
                        .count());
        assertEquals(
                4,
                plan.instances().stream()
                        .map(PipelineInstanceSpec::instanceKey)
                        .distinct()
                        .count());
        assertTrue(plan.instances().stream().allMatch(spec -> !spec.targetKey().isEmpty()));
    }

    @Test
    void forEachCombinesWithMatrixWithoutReusingKeysAcrossIterations() {
        PipelineMatrix matrix = new PipelineMatrix(
                Map.of("os", List.of("linux", "darwin")),
                List.of(),
                List.of(),
                10,
                PipelineMatrix.FailureMode.ALL,
                null,
                1,
                PipelineMatrix.Collect.LIST);
        PipelineRepeat repeat = new PipelineRepeat(
                PipelineRepeat.Mode.FOR_EACH,
                "params.targets",
                null,
                null,
                2,
                1,
                null,
                PipelineMatrix.FailureMode.ALL,
                null);
        PipelineStageSnapshot stage = stage(PipelineStageKind.SCRIPT, null, matrix, repeat);
        PipelineInstancePlanner.Environment environment = environment(
                stage,
                Map.of(
                        "targets",
                        new PipelineParameter(
                                "targets", PipelineParameter.Type.JSON, false, null, List.of(), "", false)),
                Map.of("targets", List.of("a", "b")));

        PipelineInstancePlan plan = PipelineInstancePlanner.initial(stage, environment);

        assertEquals(4, plan.instances().size());
        assertEquals(
                List.of(0, 1, 0, 1),
                plan.instances().stream().map(PipelineInstanceSpec::repeatIndex).toList());
        assertEquals(
                List.of("a", "b", "a", "b"),
                plan.instances().stream().map(PipelineInstanceSpec::repeatItem).toList());
        assertEquals(
                4,
                plan.instances().stream()
                        .map(PipelineInstanceSpec::instanceKey)
                        .distinct()
                        .count());
    }

    @Test
    void forEachEvaluatesItsItemsForEachMatrixBase() {
        PipelineMatrix matrix = new PipelineMatrix(
                Map.of("os", List.of(List.of("a"), List.of("b", "c"))),
                List.of(),
                List.of(),
                10,
                PipelineMatrix.FailureMode.ALL,
                null,
                1,
                PipelineMatrix.Collect.LIST);
        PipelineRepeat repeat = new PipelineRepeat(
                PipelineRepeat.Mode.FOR_EACH,
                "matrix.os",
                null,
                null,
                3,
                1,
                null,
                PipelineMatrix.FailureMode.ALL,
                null);
        PipelineStageSnapshot stage = stage(PipelineStageKind.SCRIPT, null, matrix, repeat);

        PipelineInstancePlan plan = PipelineInstancePlanner.initial(stage, environment(stage, Map.of()));

        assertEquals(
                List.of("a", "b", "c"),
                plan.instances().stream().map(PipelineInstanceSpec::repeatItem).toList());
        assertEquals(
                List.of(Map.of("os", List.of("a")), Map.of("os", List.of("b", "c")), Map.of("os", List.of("b", "c"))),
                plan.instances().stream()
                        .map(PipelineInstanceSpec::matrixValues)
                        .toList());
    }

    @Test
    void whileCreatesOneIterationAtATimeAndHonorsBreakWhen() {
        PipelineRepeat repeat = new PipelineRepeat(
                PipelineRepeat.Mode.WHILE,
                null,
                "repeat.index < 3",
                "repeat.index == 1",
                3,
                1,
                null,
                PipelineMatrix.FailureMode.ALL,
                null);
        PipelineStageSnapshot stage = stage(PipelineStageKind.BUILD, null, null, repeat);
        PipelineInstancePlanner.Environment environment = environment(stage, Map.of());

        PipelineInstancePlan plan = PipelineInstancePlanner.initial(stage, environment);
        assertEquals(1, plan.instances().size());
        assertEquals(0, plan.instances().getFirst().repeatIndex());

        List<PipelineInstanceSpec> existing = new ArrayList<>(plan.instances());
        Optional<PipelineInstanceSpec> second = PipelineInstancePlanner.nextWhile(
                stage, plan, existing, Map.of(existing.getFirst().instanceKey(), Map.of("value", 1)), 1, environment);
        assertTrue(second.isPresent());
        assertEquals(1, second.orElseThrow().repeatIndex());
        existing.add(second.orElseThrow());

        Optional<PipelineInstanceSpec> third = PipelineInstancePlanner.nextWhile(
                stage,
                plan,
                existing,
                Map.of(
                        existing.getFirst().instanceKey(), Map.of("value", 1),
                        existing.get(1).instanceKey(), Map.of("value", 2)),
                2,
                environment);
        assertFalse(third.isPresent());
    }

    @Test
    void preservesAxisDeclarationOrderAtTheHundredInstanceLimit() {
        LinkedHashMap<String, Object> axes = new LinkedHashMap<>();
        axes.put("z", IntStream.range(0, 10).boxed().toList());
        axes.put("a", IntStream.range(0, 10).boxed().toList());
        PipelineMatrix matrix = new PipelineMatrix(
                axes, List.of(), List.of(), 100, PipelineMatrix.FailureMode.ALL, null, 1, PipelineMatrix.Collect.LIST);
        PipelineStageSnapshot stage = stage(PipelineStageKind.BUILD, null, matrix, null);

        PipelineInstancePlan plan = PipelineInstancePlanner.initial(stage, environment(stage, Map.of()));

        assertEquals(100, plan.instances().size());
        assertEquals(Map.of("z", 0, "a", 0), plan.instances().getFirst().matrixValues());
        assertEquals(Map.of("z", 0, "a", 1), plan.instances().get(1).matrixValues());
        assertEquals(
                100,
                plan.instances().stream()
                        .map(PipelineInstanceSpec::instanceKey)
                        .distinct()
                        .count());
    }

    @Test
    void expansionLimitsFailClosed() {
        PipelineMatrix matrix = new PipelineMatrix(
                Map.of("axis", List.of(1, 2, 3)),
                List.of(),
                List.of(),
                2,
                PipelineMatrix.FailureMode.ALL,
                null,
                1,
                PipelineMatrix.Collect.LIST);
        PipelineStageSnapshot stage = stage(PipelineStageKind.BUILD, null, matrix, null);

        org.junit.jupiter.api.Assertions.assertThrows(
                PipelineLimitExceededException.class,
                () -> PipelineInstancePlanner.initial(stage, environment(stage, Map.of())));
    }

    private static PipelineStageSnapshot stage(
            PipelineStageKind kind, PipelineStageConfig config, PipelineMatrix matrix, PipelineRepeat repeat) {
        PipelineStageConfig selected = config == null
                ? kind == PipelineStageKind.BUILD
                        ? PipelineStageConfig.build(UUID.randomUUID())
                        : PipelineStageConfig.empty()
                : config;
        return new PipelineStageSnapshot(
                "stage",
                kind,
                0,
                1,
                selected,
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), null, matrix, repeat, null, List.of(), null, null));
    }

    private static PipelineInstancePlanner.Environment environment(
            PipelineStageSnapshot stage, Map<String, PipelineParameter> parameters) {
        return environment(stage, parameters, Map.of());
    }

    private static PipelineInstancePlanner.Environment environment(
            PipelineStageSnapshot stage,
            Map<String, PipelineParameter> parameters,
            Map<String, Object> parameterValues) {
        return new PipelineInstancePlanner.Environment(
                parameters,
                parameterValues,
                Map.of(stage.stageKey(), stage),
                Set.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                UUID.randomUUID(),
                PipelineTriggerSource.MANUAL,
                0,
                NOW,
                ZoneOffset.UTC,
                FEATURES,
                Duration.ofMillis(100));
    }
}

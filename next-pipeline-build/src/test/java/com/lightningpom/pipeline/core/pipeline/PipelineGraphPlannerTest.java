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
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PipelineGraphPlannerTest {

    private static final Instant NOW = Instant.parse("2026-11-27T10:00:00Z");
    private static final PipelineFeatures FEATURES =
            new PipelineFeatures(true, true, true, true, false, false, false, false, false, false, false);

    @Test
    void plansOneHundredStagesAndFiveHundredTwelveEdgesWithinTheTickBudget() {
        List<List<String>> dependencies = new ArrayList<>();
        for (int index = 0; index < 100; index++) {
            dependencies.add(index == 0 ? List.of() : new ArrayList<>(List.of("s" + (index - 1))));
        }
        int edges = 99;
        for (int index = 1; index < 100 && edges < 512; index++) {
            for (int dependency = Math.max(0, index - 6); dependency < index - 1 && edges < 512; dependency++) {
                dependencies.get(index).add("s" + dependency);
                edges++;
            }
        }
        List<PipelineStageSnapshot> stages = new ArrayList<>();
        for (int index = 0; index < 100; index++) {
            stages.add(stage("s" + index, index, PipelineRunIf.ON_SUCCESS, dependencies.get(index), null));
        }
        assertEquals(512, edges);
        PipelineDefinitionSnapshot snapshot = snapshot(stages.toArray(PipelineStageSnapshot[]::new));

        assertTimeout(Duration.ofSeconds(2), () -> assertEquals(Set.of("s0"), readyKeys(plan(snapshot, List.of()))));
    }

    @Test
    void allJoinWaitsForEveryDependency() {
        PipelineDefinitionSnapshot snapshot = snapshot(
                stage("a", 0, PipelineRunIf.ON_SUCCESS, List.of(), null),
                stage("b", 1, PipelineRunIf.ON_SUCCESS, List.of(), null),
                stage("c", 2, PipelineRunIf.ON_SUCCESS, List.of("a", "b"), null));

        PipelineGraphPlanner.Plan first = plan(snapshot, List.of());
        assertEquals(Set.of("a", "b"), readyKeys(first));

        PipelineGraphPlanner.Plan second = plan(snapshot, List.of(aggregate("a", PipelineStageStatus.SUCCEEDED)));
        assertEquals(Set.of("b"), readyKeys(second));

        PipelineGraphPlanner.Plan third = plan(
                snapshot,
                List.of(aggregate("a", PipelineStageStatus.SUCCEEDED), aggregate("b", PipelineStageStatus.SUCCEEDED)));
        assertEquals(Set.of("c"), readyKeys(third));
    }

    @Test
    void conditionsSkipOrFailClosed() {
        PipelineDefinitionSnapshot snapshot = snapshot(
                stage("a", 0, PipelineRunIf.ON_SUCCESS, List.of(), "false"),
                stage("b", 1, PipelineRunIf.ON_SUCCESS, List.of(), "missing.value == 1"));

        PipelineGraphPlanner.Plan plan = plan(snapshot, List.of());
        assertEquals("CONDITION_FALSE", plan.skipped().getFirst().reason());
        assertEquals("EXPRESSION_ERROR", plan.failures().getFirst().code());
    }

    @Test
    void stopPipelineAndStopBranchBlockDifferentDescendants() {
        PipelineDefinitionSnapshot global = snapshot(
                stage("a", 0, PipelineRunIf.ON_SUCCESS, List.of(), null, PipelineFailurePolicy.STOP_PIPELINE),
                stage("b", 1, PipelineRunIf.ON_SUCCESS, List.of("a"), null),
                stage("independent", 2, PipelineRunIf.ON_SUCCESS, List.of(), null));
        PipelineGraphPlanner.Plan globalPlan = plan(global, List.of(aggregate("a", PipelineStageStatus.FAILED)));
        assertEquals(
                Set.of("PREVIOUS_FAILED"),
                globalPlan.skipped().stream()
                        .map(PipelineGraphPlanner.Skip::reason)
                        .collect(java.util.stream.Collectors.toSet()));
        assertTrue(globalPlan.skipped().stream()
                .anyMatch(skip -> skip.definition().stageKey().equals("independent")));

        PipelineDefinitionSnapshot branch = snapshot(
                stage("a", 0, PipelineRunIf.ON_SUCCESS, List.of(), null, PipelineFailurePolicy.STOP_BRANCH),
                stage("b", 1, PipelineRunIf.ON_SUCCESS, List.of("a"), null),
                stage("independent", 2, PipelineRunIf.ON_SUCCESS, List.of(), null));
        PipelineGraphPlanner.Plan branchPlan = plan(branch, List.of(aggregate("a", PipelineStageStatus.FAILED)));
        assertEquals(
                List.of("b"),
                branchPlan.skipped().stream()
                        .map(skip -> skip.definition().stageKey())
                        .toList());
        assertTrue(readyKeys(branchPlan).contains("independent"));
    }

    @Test
    void finalizerWaitsForMainGraphAndRunsOnlyOnFailureWhenRequested() {
        PipelineDefinitionSnapshot snapshot = snapshot(
                stage("a", 0, PipelineRunIf.ON_SUCCESS, List.of(), null),
                stage("cleanup", 1, PipelineRunIf.ON_FAILURE, List.of(), null));

        assertTrue(plan(snapshot, List.of()).ready().stream()
                .noneMatch(ready -> ready.definition().stageKey().equals("cleanup")));
        PipelineGraphPlanner.Plan success = plan(snapshot, List.of(aggregate("a", PipelineStageStatus.SUCCEEDED)));
        assertEquals("RUN_IF_NOT_MET", success.skipped().getFirst().reason());
        PipelineGraphPlanner.Plan failure = plan(snapshot, List.of(aggregate("a", PipelineStageStatus.FAILED)));
        assertEquals(Set.of("cleanup"), readyKeys(failure));
    }

    @Test
    void retryBecomesReadyOnlyAfterPersistedBackoff() {
        PipelineRetry retry =
                new PipelineRetry(3, PipelineRetry.Backoff.FIXED, 30, 30, List.of(PipelineRetry.On.FAILED), null);
        PipelineDefinitionSnapshot snapshot = snapshot(stage("a", 0, PipelineRunIf.ON_SUCCESS, List.of(), null, retry));
        PipelineStageRun waiting = aggregate("a", PipelineStageStatus.QUEUED, retry, NOW.plusSeconds(10));

        assertTrue(plan(snapshot, List.of(waiting)).ready().isEmpty());
        assertEquals(
                2,
                plan(snapshot, List.of(aggregate("a", PipelineStageStatus.QUEUED, retry, NOW)))
                        .ready()
                        .getFirst()
                        .attempt());
    }

    @Test
    void finalizerRetryWaitsForBackoffAndAbnormalRunsSkipFinalizers() {
        PipelineRetry retry =
                new PipelineRetry(2, PipelineRetry.Backoff.FIXED, 30, 30, List.of(PipelineRetry.On.FAILED), null);
        PipelineDefinitionSnapshot snapshot = snapshot(
                stage("a", 0, PipelineRunIf.ON_SUCCESS, List.of(), null),
                stage("cleanup", 1, PipelineRunIf.ALWAYS, List.of(), null, retry));
        PipelineStageRun failedMain = aggregate("a", PipelineStageStatus.FAILED);
        PipelineStageRun waiting = aggregate("cleanup", PipelineStageStatus.QUEUED, retry, NOW.plusSeconds(10));

        assertTrue(plan(snapshot, List.of(failedMain, waiting)).ready().isEmpty());
        assertEquals(
                2,
                plan(snapshot, List.of(failedMain, aggregate("cleanup", PipelineStageStatus.QUEUED, retry, NOW)))
                        .ready()
                        .getFirst()
                        .attempt());

        PipelineDefinitionSnapshot always = snapshot(
                stage("a", 0, PipelineRunIf.ON_SUCCESS, List.of(), null),
                stage("cleanup", 1, PipelineRunIf.ALWAYS, List.of(), null));
        assertEquals(
                "ABNORMAL",
                plan(always, List.of(aggregate("a", PipelineStageStatus.ABNORMAL)))
                        .skipped()
                        .getFirst()
                        .reason());
    }

    @Test
    void anyJoinFallsBackToAllWhenItsFeatureGateIsClosed() {
        PipelineDefinitionSnapshot snapshot = snapshot(
                stage("a", 0, PipelineRunIf.ON_SUCCESS, List.of(), null),
                stage(
                        "b",
                        1,
                        PipelineRunIf.ON_SUCCESS,
                        List.of("a"),
                        null,
                        new PipelineJoin(PipelineJoin.Mode.ANY, null, false)));
        PipelineGraphPlanner.Plan plan = plan(
                snapshot,
                List.of(aggregate("a", PipelineStageStatus.SUCCEEDED)),
                new PipelineFeatures(true, true, false, true, false, false, false, false, false, false, false));
        assertTrue(plan.failures().isEmpty());
        assertTrue(readyKeys(plan).contains("b"));
    }

    @Test
    void anyJoinStartsAtThresholdAndShortCircuitsRemainingDependencies() {
        PipelineDefinitionSnapshot snapshot = anyJoinSnapshot(null);

        PipelineGraphPlanner.Plan plan = plan(snapshot, List.of(aggregate("a", PipelineStageStatus.SUCCEEDED)));

        assertEquals(Set.of("c"), readyKeys(plan));
        assertEquals(
                List.of("b"),
                plan.dependencyActions().stream()
                        .map(action -> action.definition().stageKey())
                        .toList());
        assertEquals(Boolean.FALSE, plan.dependencyActions().getFirst().cancel());
        assertEquals("JOIN_SHORT_CIRCUIT", plan.dependencyActions().getFirst().reason());
    }

    @Test
    void aFalseStageConditionDoesNotShortCircuitJoinDependencies() {
        PipelineDefinitionSnapshot snapshot = anyJoinSnapshot("1 == 2");

        PipelineGraphPlanner.Plan plan = plan(snapshot, List.of(aggregate("a", PipelineStageStatus.SUCCEEDED)));

        assertTrue(plan.ready().stream()
                .noneMatch(ready -> ready.definition().stageKey().equals("c")));
        assertTrue(plan.dependencyActions().isEmpty());
        assertTrue(plan.skipped().stream()
                .anyMatch(skip -> skip.definition().stageKey().equals("c") && "CONDITION_FALSE".equals(skip.reason())));
    }

    @Test
    void anyJoinCancelsARemainingDependencyThatIsAlreadyRunning() {
        PipelineDefinitionSnapshot snapshot = anyJoinSnapshot(null);

        PipelineGraphPlanner.Plan plan = plan(
                snapshot,
                List.of(aggregate("a", PipelineStageStatus.SUCCEEDED), aggregate("b", PipelineStageStatus.RUNNING)));

        assertEquals(Set.of("c"), readyKeys(plan));
        assertEquals(Boolean.TRUE, plan.dependencyActions().getFirst().cancel());
    }

    @Test
    void quorumWaitsForItsThresholdAndSkipsOnlyWhenItBecomesImpossible() {
        PipelineDefinitionSnapshot snapshot = snapshot(
                stage("a", 0, PipelineRunIf.ON_SUCCESS, List.of(), null, PipelineFailurePolicy.CONTINUE),
                stage("b", 1, PipelineRunIf.ON_SUCCESS, List.of(), null, PipelineFailurePolicy.CONTINUE),
                stage("c", 2, PipelineRunIf.ON_SUCCESS, List.of(), null, PipelineFailurePolicy.CONTINUE),
                stage(
                        "join",
                        3,
                        PipelineRunIf.ON_SUCCESS,
                        List.of("a", "b", "c"),
                        null,
                        new PipelineJoin(PipelineJoin.Mode.QUORUM, 2, true)));

        PipelineGraphPlanner.Plan waiting = plan(snapshot, List.of(aggregate("a", PipelineStageStatus.SUCCEEDED)));
        assertEquals(0, waiting.dependencyActions().size());
        assertTrue(waiting.ready().stream()
                .noneMatch(ready -> ready.definition().stageKey().equals("join")));

        PipelineGraphPlanner.Plan ready = plan(
                snapshot,
                List.of(aggregate("a", PipelineStageStatus.SUCCEEDED), aggregate("b", PipelineStageStatus.SUCCEEDED)));
        assertEquals(Set.of("join"), readyKeys(ready));
        assertEquals(
                List.of("c"),
                ready.dependencyActions().stream()
                        .map(action -> action.definition().stageKey())
                        .toList());

        PipelineGraphPlanner.Plan impossible = plan(
                snapshot,
                List.of(aggregate("a", PipelineStageStatus.FAILED), aggregate("b", PipelineStageStatus.FAILED)));
        assertTrue(impossible.skipped().stream()
                .anyMatch(skip -> skip.definition().stageKey().equals("join") && "JOIN_NOT_MET".equals(skip.reason())));
    }

    @Test
    void aDisabledJoinFallsBackToAllAndMarksTheResult() {
        PipelineDefinitionSnapshot snapshot = snapshot(
                stage("a", 0, PipelineRunIf.ON_SUCCESS, List.of(), null),
                stage("b", 1, PipelineRunIf.ON_SUCCESS, List.of(), null),
                stage(
                        "join",
                        2,
                        PipelineRunIf.ON_SUCCESS,
                        List.of("a", "b"),
                        null,
                        new PipelineJoin(PipelineJoin.Mode.QUORUM, 1, true)));
        PipelineFeatures joinsOff =
                new PipelineFeatures(true, true, false, true, false, false, false, false, false, false, false);

        PipelineGraphPlanner.Plan waiting =
                plan(snapshot, List.of(aggregate("a", PipelineStageStatus.SUCCEEDED)), joinsOff);
        assertTrue(waiting.ready().stream()
                .noneMatch(ready -> ready.definition().stageKey().equals("join")));

        PipelineGraphPlanner.Plan ready = plan(
                snapshot,
                List.of(aggregate("a", PipelineStageStatus.SUCCEEDED), aggregate("b", PipelineStageStatus.SUCCEEDED)),
                joinsOff);
        PipelineGraphPlanner.Ready join = ready.ready().stream()
                .filter(item -> item.definition().stageKey().equals("join"))
                .findFirst()
                .orElseThrow();
        assertEquals("ALL(JOINS_DISABLED)", join.joinResult());
    }

    private static PipelineGraphPlanner.Plan plan(PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> rows) {
        return plan(snapshot, rows, FEATURES);
    }

    private static PipelineGraphPlanner.Plan plan(
            PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> rows, PipelineFeatures features) {
        return PipelineGraphPlanner.plan(
                snapshot,
                rows,
                Map.of(),
                Map.of(),
                UUID.randomUUID(),
                PipelineTriggerSource.MANUAL,
                0,
                NOW,
                ZoneOffset.UTC,
                features,
                Duration.ofMillis(100));
    }

    private static Set<String> readyKeys(PipelineGraphPlanner.Plan plan) {
        return plan.ready().stream()
                .map(ready -> ready.definition().stageKey())
                .collect(java.util.stream.Collectors.toSet());
    }

    private static PipelineDefinitionSnapshot snapshot(PipelineStageSnapshot... stages) {
        return new PipelineDefinitionSnapshot(
                "graph", "", true, 1, List.of(stages), false, PipelineDefinitionOptions.v2Defaults());
    }

    private static PipelineStageSnapshot stage(
            String key, int position, PipelineRunIf runIf, List<String> dependencies, String when) {
        return stage(key, position, runIf, dependencies, when, PipelineFailurePolicy.STOP_PIPELINE);
    }

    private static PipelineStageSnapshot stage(
            String key,
            int position,
            PipelineRunIf runIf,
            List<String> dependencies,
            String when,
            PipelineFailurePolicy failurePolicy) {
        return stage(key, position, runIf, dependencies, when, failurePolicy, null);
    }

    private static PipelineStageSnapshot stage(
            String key,
            int position,
            PipelineRunIf runIf,
            List<String> dependencies,
            String when,
            PipelineRetry retry) {
        return stage(key, position, runIf, dependencies, when, PipelineFailurePolicy.STOP_PIPELINE, retry);
    }

    private static PipelineStageSnapshot stage(
            String key,
            int position,
            PipelineRunIf runIf,
            List<String> dependencies,
            String when,
            PipelineFailurePolicy failurePolicy,
            PipelineRetry retry) {
        return new PipelineStageSnapshot(
                key,
                PipelineStageKind.BUILD,
                position,
                1,
                PipelineStageConfig.build(UUID.randomUUID()),
                failurePolicy,
                runIf,
                60,
                true,
                null,
                dependencies.stream()
                        .map(dependency -> new PipelineDependency(dependency, "SUCCESS"))
                        .toList(),
                new PipelineStageOrchestration(
                        when, PipelineJoin.all(), retry, null, null, null, List.of(), null, null));
    }

    private static PipelineStageSnapshot stage(
            String key, int position, PipelineRunIf runIf, List<String> dependencies, String when, PipelineJoin join) {
        return new PipelineStageSnapshot(
                key,
                PipelineStageKind.BUILD,
                position,
                1,
                PipelineStageConfig.build(UUID.randomUUID()),
                PipelineFailurePolicy.STOP_PIPELINE,
                runIf,
                60,
                true,
                null,
                dependencies.stream()
                        .map(dependency -> new PipelineDependency(dependency, "SUCCESS"))
                        .toList(),
                new PipelineStageOrchestration(when, join, null, null, null, null, List.of(), null, null));
    }

    private static PipelineDefinitionSnapshot anyJoinSnapshot(String when) {
        return snapshot(
                stage("a", 0, PipelineRunIf.ON_SUCCESS, List.of(), null),
                stage("b", 1, PipelineRunIf.ON_SUCCESS, List.of(), null),
                stage(
                        "c",
                        2,
                        PipelineRunIf.ON_SUCCESS,
                        List.of("a", "b"),
                        when,
                        new PipelineJoin(PipelineJoin.Mode.ANY, null, true)));
    }

    private static PipelineStageRun aggregate(String key, PipelineStageStatus status) {
        return aggregate(key, status, null, null);
    }

    private static PipelineStageRun aggregate(
            String key, PipelineStageStatus status, PipelineRetry retry, Instant nextRetryAt) {
        PipelineStageExecution execution = new PipelineStageExecution(
                "",
                0,
                "{}",
                retry == null ? 1 : retry.maxAttempts(),
                1,
                nextRetryAt,
                null,
                PipelineStageRowRole.AGGREGATE,
                null,
                null,
                null,
                null,
                null,
                "{}",
                null,
                PipelineQueueState.WAITING,
                5,
                null,
                null,
                null,
                null);
        return new PipelineStageRun(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                key,
                0,
                "",
                null,
                null,
                status,
                1,
                "{}",
                "{}",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                1,
                0,
                0,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                status.isTerminal() ? NOW : null,
                NOW,
                NOW,
                execution);
    }
}

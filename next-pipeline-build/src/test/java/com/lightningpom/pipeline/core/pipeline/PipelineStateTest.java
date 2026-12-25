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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 状态汇总、允许迁移与 finalizer 资格规则。 */
class PipelineStateTest {

    private static final Instant NOW = Instant.parse("2026-11-25T10:00:00Z");

    @Test
    void runAndStageTransitionTablesAreExact() {
        Map<PipelineRunStatus, Set<PipelineRunStatus>> runs = new EnumMap<>(PipelineRunStatus.class);
        runs.put(
                PipelineRunStatus.QUEUED,
                Set.of(
                        PipelineRunStatus.RUNNING,
                        PipelineRunStatus.CANCELLING,
                        PipelineRunStatus.CANCELLED,
                        PipelineRunStatus.FAILED,
                        PipelineRunStatus.ABNORMAL));
        runs.put(
                PipelineRunStatus.RUNNING,
                Set.of(
                        PipelineRunStatus.PAUSED,
                        PipelineRunStatus.CANCELLING,
                        PipelineRunStatus.SUCCEEDED,
                        PipelineRunStatus.FAILED,
                        PipelineRunStatus.CANCELLED,
                        PipelineRunStatus.PARTIAL,
                        PipelineRunStatus.ABNORMAL));
        runs.put(
                PipelineRunStatus.PAUSED,
                Set.of(
                        PipelineRunStatus.RUNNING,
                        PipelineRunStatus.CANCELLING,
                        PipelineRunStatus.FAILED,
                        PipelineRunStatus.CANCELLED,
                        PipelineRunStatus.ABNORMAL));
        runs.put(
                PipelineRunStatus.CANCELLING,
                Set.of(
                        PipelineRunStatus.CANCELLED,
                        PipelineRunStatus.FAILED,
                        PipelineRunStatus.PARTIAL,
                        PipelineRunStatus.ABNORMAL));
        Map<PipelineStageStatus, Set<PipelineStageStatus>> stages = new EnumMap<>(PipelineStageStatus.class);
        stages.put(
                PipelineStageStatus.PENDING,
                Set.of(PipelineStageStatus.QUEUED, PipelineStageStatus.SKIPPED, PipelineStageStatus.CANCELLED));
        stages.put(
                PipelineStageStatus.QUEUED,
                Set.of(
                        PipelineStageStatus.RUNNING,
                        PipelineStageStatus.SKIPPED,
                        PipelineStageStatus.CANCELLED,
                        // A stage whose references are gone fails before it ever starts; the executor creates
                        // the row and finishes it in the same transaction, so QUEUED -> FAILED is a real move.
                        PipelineStageStatus.FAILED,
                        PipelineStageStatus.ABNORMAL,
                        PipelineStageStatus.WAITING_APPROVAL));
        stages.put(
                PipelineStageStatus.RUNNING,
                Set.of(
                        PipelineStageStatus.SUCCEEDED,
                        PipelineStageStatus.FAILED,
                        PipelineStageStatus.CANCELLED,
                        PipelineStageStatus.PARTIAL,
                        // A running BUILD whose runner answers UP_TO_DATE ends SKIPPED.
                        PipelineStageStatus.SKIPPED,
                        PipelineStageStatus.ABNORMAL));
        stages.put(
                PipelineStageStatus.WAITING_APPROVAL,
                Set.of(
                        PipelineStageStatus.SUCCEEDED,
                        PipelineStageStatus.FAILED,
                        PipelineStageStatus.CANCELLED,
                        PipelineStageStatus.ABNORMAL));

        for (PipelineRunStatus from : PipelineRunStatus.values()) {
            for (PipelineRunStatus to : PipelineRunStatus.values()) {
                assertEquals(
                        runs.getOrDefault(from, Set.of()).contains(to),
                        PipelineState.canRunTransition(from, to),
                        from + " -> " + to);
            }
        }
        for (PipelineStageStatus from : PipelineStageStatus.values()) {
            for (PipelineStageStatus to : PipelineStageStatus.values()) {
                assertEquals(
                        stages.getOrDefault(from, Set.of()).contains(to),
                        PipelineState.canStageTransition(from, to),
                        from + " -> " + to);
            }
        }
    }

    @Test
    void sourcesAreTheInverseOfTheTransitionTable() {
        for (PipelineStageStatus target : PipelineStageStatus.values()) {
            Set<PipelineStageStatus> expected = java.util.Arrays.stream(PipelineStageStatus.values())
                    .filter(from -> PipelineState.canStageTransition(from, target))
                    .collect(java.util.stream.Collectors.toSet());
            assertEquals(expected, PipelineState.stageSourcesFor(target), "stage sources for " + target);
        }
        for (PipelineRunStatus target : PipelineRunStatus.values()) {
            Set<PipelineRunStatus> expected = java.util.Arrays.stream(PipelineRunStatus.values())
                    .filter(from -> PipelineState.canRunTransition(from, target))
                    .collect(java.util.stream.Collectors.toSet());
            assertEquals(expected, PipelineState.runSourcesFor(target), "run sources for " + target);
        }
    }

    @Test
    void summaryUsesAbnormalThenFailureThenCancellationThenPartialPriority() {
        assertEquals(
                PipelineRunStatus.ABNORMAL,
                PipelineState.summarize(
                        List.of(stage(PipelineStageStatus.FAILED), stage(PipelineStageStatus.ABNORMAL)), true));
        assertEquals(
                PipelineRunStatus.FAILED,
                PipelineState.summarize(
                        List.of(stage(PipelineStageStatus.PARTIAL), stage(PipelineStageStatus.FAILED)), true));
        assertEquals(
                PipelineRunStatus.PARTIAL,
                PipelineState.summarize(
                        List.of(stage(PipelineStageStatus.PARTIAL), stage(PipelineStageStatus.CANCELLED)), true));
        assertEquals(
                PipelineRunStatus.CANCELLED,
                PipelineState.summarize(
                        List.of(stage(PipelineStageStatus.CANCELLED), stage(PipelineStageStatus.SKIPPED)), true));
        assertEquals(
                PipelineRunStatus.CANCELLED,
                PipelineState.summarize(
                        List.of(stage(PipelineStageStatus.CANCELLED), stage(PipelineStageStatus.SKIPPED)), false));
        assertEquals(
                PipelineRunStatus.RUNNING,
                PipelineState.summarize(
                        List.of(stage(PipelineStageStatus.CANCELLED), stage(PipelineStageStatus.RUNNING)), false));
        assertEquals(
                PipelineRunStatus.PARTIAL,
                PipelineState.summarize(
                        List.of(stage(PipelineStageStatus.PARTIAL), stage(PipelineStageStatus.SUCCEEDED)), false));
        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                PipelineState.summarize(
                        List.of(stage(PipelineStageStatus.SUCCEEDED), stage(PipelineStageStatus.SKIPPED)), false));
        assertEquals(
                PipelineRunStatus.RUNNING, PipelineState.summarize(List.of(stage(PipelineStageStatus.RUNNING)), false));
    }

    @Test
    void runIfEligibilityHonoursFailureCancellationAndDisabledStages() {
        PipelineStageSnapshot success = definition(PipelineRunIf.ON_SUCCESS, true);
        PipelineStageSnapshot failure = definition(PipelineRunIf.ON_FAILURE, true);
        PipelineStageSnapshot always = definition(PipelineRunIf.ALWAYS, true);
        PipelineStageSnapshot disabled = definition(PipelineRunIf.ALWAYS, false);

        assertTrue(PipelineState.eligible(success, false, false, false));
        assertTrue(PipelineState.eligible(success, true, false, false));
        assertFalse(PipelineState.eligible(success, true, true, false));
        assertFalse(PipelineState.eligible(failure, false, false, false));
        assertTrue(PipelineState.eligible(failure, true, true, false));
        assertTrue(PipelineState.eligible(always, true, true, false));
        assertFalse(PipelineState.eligible(always, false, true, true));
        assertFalse(PipelineState.eligible(disabled, false, false, false));
        assertTrue(PipelineState.failureLike(List.of(stage(PipelineStageStatus.PARTIAL))));
        assertFalse(PipelineState.failureLike(List.of(stage(PipelineStageStatus.CANCELLED))));

        PipelineStageSnapshot continuing = definition(PipelineRunIf.ON_SUCCESS, true, PipelineFailurePolicy.CONTINUE);
        PipelineStageSnapshot stopping = definition(PipelineRunIf.ON_SUCCESS, true, PipelineFailurePolicy.STOP);
        List<PipelineStageRun> failed = List.of(stage(PipelineStageStatus.FAILED));
        assertFalse(PipelineState.stoppedByFailure(List.of(continuing), failed));
        assertTrue(PipelineState.stoppedByFailure(List.of(stopping), failed));
    }

    private static PipelineStageSnapshot definition(PipelineRunIf runIf, boolean enabled) {
        return definition(runIf, enabled, PipelineFailurePolicy.STOP);
    }

    private static PipelineStageSnapshot definition(
            PipelineRunIf runIf, boolean enabled, PipelineFailurePolicy failurePolicy) {
        return new PipelineStageSnapshot(
                "stage",
                PipelineStageKind.NOTIFY,
                0,
                1,
                PipelineStageConfig.notify(UUID.randomUUID(), "PIPELINE_RUN_RESULT", Map.of()),
                failurePolicy,
                runIf,
                60,
                enabled,
                null);
    }

    private static PipelineStageRun stage(PipelineStageStatus status) {
        return new PipelineStageRun(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                "stage",
                1,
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
                NOW);
    }
}

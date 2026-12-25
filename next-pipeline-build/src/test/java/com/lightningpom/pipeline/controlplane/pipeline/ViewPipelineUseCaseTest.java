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
package com.lightningpom.pipeline.controlplane.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageLogChunk;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.usecase.ViewPipelineUseCase;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ViewPipelineUseCaseTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant AT = Instant.parse("2026-11-27T00:00:00Z");
    private static final Principal CALLER = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));

    private final PipelineStore store = mock(PipelineStore.class);
    private final ViewPipelineUseCase view = new ViewPipelineUseCase(store, store, store, store);

    @Test
    void aggregateLogsDefaultToTheCurrentAttemptAndHistoryRequiresAnAttempt() {
        PipelineRun run = run();
        PipelineStageRun aggregate = stage(run, "build", 0, PipelineStageRowRole.AGGREGATE, 2, 1, null);
        PipelineStageRun first = stage(run, "build", 1, PipelineStageRowRole.ATTEMPT, 1, 2, aggregate.id());
        PipelineStageRun second = stage(run, "build", 2, PipelineStageRowRole.ATTEMPT, 2, 3, aggregate.id());
        when(store.findRun(TENANT.value(), run.id())).thenReturn(Optional.of(run));
        when(store.findStage(TENANT.value(), aggregate.id())).thenReturn(Optional.of(aggregate));
        when(store.stages(TENANT.value(), run.id())).thenReturn(List.of(aggregate, first, second));
        PipelineStageLogChunk current = chunk(run, second, 2);
        when(store.logs(TENANT.value(), second.id(), 2, 1, 11)).thenReturn(List.of(current));

        ViewPipelineUseCase.LogRead read = view.logs(CALLER, TENANT, run.id(), aggregate.id(), null, 1, 10);

        assertEquals(List.of(current), read.chunks());
        verify(store).logs(TENANT.value(), second.id(), 2, 1, 11);

        PipelineStageLogChunk historical = chunk(run, first, 1);
        when(store.logs(TENANT.value(), first.id(), 1, 1, 11)).thenReturn(List.of(historical));
        assertEquals(
                List.of(historical),
                view.logs(CALLER, TENANT, run.id(), aggregate.id(), 1, 1, 10).chunks());
        verify(store).logs(TENANT.value(), first.id(), 1, 1, 11);
    }

    @Test
    void aggregateArtifactsIncludeEveryAttemptUnlessOneIsSelected() {
        PipelineRun run = run();
        PipelineStageRun aggregate = stage(run, "build", 0, PipelineStageRowRole.AGGREGATE, 2, 1, null);
        PipelineStageRun first = stage(run, "build", 1, PipelineStageRowRole.ATTEMPT, 1, 1, aggregate.id());
        PipelineStageRun second = stage(run, "build", 2, PipelineStageRowRole.ATTEMPT, 2, 1, aggregate.id());
        when(store.findRun(TENANT.value(), run.id())).thenReturn(Optional.of(run));
        when(store.findStage(TENANT.value(), aggregate.id())).thenReturn(Optional.of(aggregate));
        when(store.stages(TENANT.value(), run.id())).thenReturn(List.of(aggregate, first, second));
        PipelineArtifactIndex firstArtifact = artifact(run, first, 1);
        PipelineArtifactIndex secondArtifact = artifact(run, second, 2);
        when(store.artifactsForStage(TENANT.value(), run.id(), first.id(), 1)).thenReturn(List.of(firstArtifact));
        when(store.artifactsForStage(TENANT.value(), run.id(), second.id(), 2)).thenReturn(List.of(secondArtifact));

        assertEquals(
                List.of(firstArtifact, secondArtifact),
                view.artifacts(CALLER, TENANT, run.id(), aggregate.id(), null, AT));
        assertEquals(List.of(secondArtifact), view.artifacts(CALLER, TENANT, run.id(), aggregate.id(), 2, AT));
    }

    private static PipelineRun run() {
        return new PipelineRun(
                UUID.randomUUID(),
                TENANT.value(),
                UUID.randomUUID(),
                1,
                "{}",
                1,
                PipelineRunStatus.SUCCEEDED,
                PipelineTriggerSource.MANUAL,
                CALLER.id(),
                null,
                null,
                null,
                null,
                AT,
                AT,
                null,
                null,
                null,
                null,
                null,
                0,
                AT,
                AT,
                PipelineRunExecution.v1Defaults());
    }

    private static PipelineStageRun stage(
            PipelineRun run,
            String key,
            int attempt,
            PipelineStageRowRole role,
            int currentAttempt,
            long cursor,
            UUID aggregateId) {
        PipelineStageExecution execution = new PipelineStageExecution(
                "",
                0,
                "{}",
                2,
                currentAttempt,
                null,
                null,
                role,
                aggregateId,
                null,
                null,
                null,
                null,
                "{}",
                null,
                PipelineQueueState.ADMITTED,
                5,
                AT,
                null,
                null,
                null);
        return new PipelineStageRun(
                UUID.randomUUID(),
                TENANT.value(),
                run.id(),
                null,
                key,
                attempt,
                "",
                null,
                null,
                PipelineStageStatus.SUCCEEDED,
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
                cursor,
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
                AT,
                AT,
                AT,
                AT,
                execution);
    }

    private static PipelineStageLogChunk chunk(PipelineRun run, PipelineStageRun stage, int attempt) {
        return new PipelineStageLogChunk(
                UUID.randomUUID(), TENANT.value(), run.id(), stage.id(), 1, 1, "IDENTITY", "entry\n", 6, AT, attempt);
    }

    private static PipelineArtifactIndex artifact(PipelineRun run, PipelineStageRun stage, int attempt) {
        return new PipelineArtifactIndex(
                UUID.randomUUID(),
                TENANT.value(),
                run.id(),
                stage.id(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                attempt,
                UUID.randomUUID(),
                "artifacts/" + attempt,
                "manifest.json",
                "a".repeat(64),
                1,
                1,
                AT.plusSeconds(60),
                AT.plusSeconds(attempt),
                attempt);
    }
}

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
package com.lightningpom.pipeline.controlplane.pipeline.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;

import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.controlplane.pipeline.PipelineArtifactService;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactStore;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelOutcome;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelResultView;
import com.lightningpom.pipeline.core.pipeline.PipelineExecutionMode;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationStore;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Unit tests for the pure pipeline-run view assembly moved out of the controller. */
class PipelineRunViewAssemblerTest {

    private static final Instant AT = Instant.parse("2026-01-02T03:04:05Z");

    private final PipelineRunViewAssembler assembler = new PipelineRunViewAssembler(
            mock(PipelineNotificationStore.class),
            mock(PipelineArtifactStore.class),
            mock(PipelineApprovalStore.class));

    @Test
    void listItemHidesTheRunIdWithoutDetailPermission() {
        PipelineRun run = run();

        var detailed = assembler.listItem(run, true);
        assertEquals(run.id(), detailed.id());
        assertEquals(7L, detailed.runNo());
        assertEquals(AT.toEpochMilli(), detailed.startedAtEpochMillis());
        assertEquals(PipelineExecutionMode.EXECUTE, detailed.executionMode());

        var redacted = assembler.listItem(run, false);
        assertNull(redacted.id());
        assertEquals(run.definitionId(), redacted.definitionId());
    }

    @Test
    void smallAnswersAndTimestampsAreMappedWithoutTheController() {
        assertEquals(AT.toEpochMilli(), PipelineRunViewAssembler.millis(AT));
        assertNull(PipelineRunViewAssembler.millis(null));

        UUID runId = UUID.randomUUID();
        PipelineRunViews.PipelineRerunAccepted accepted = assembler.rerunAccepted(runId);
        assertEquals(runId, accepted.id());

        PipelineRunViews.PipelineCancelView cancel = assembler.cancel(
                new PipelineCancelResultView(PipelineCancelOutcome.ACCEPTED, runId, PipelineRunStatus.CANCELLING, AT));
        assertEquals(PipelineCancelOutcome.ACCEPTED, cancel.outcome());
        assertEquals(runId, cancel.runId());
        assertEquals(AT.toEpochMilli(), cancel.cancelRequestedAtEpochMillis());

        PipelineRunViews.PipelineManifestView manifest =
                assembler.manifest(new PipelineArtifactService.ManifestPage(List.of(), "next", true));
        assertEquals("next", manifest.nextAfterPath());
        assertEquals(true, manifest.hasMore());
    }

    @Test
    void stagesOfAnEmptyRunAreEmpty() {
        assertEquals(List.of(), assembler.stages(List.<PipelineStageRun>of(), null, true));
    }

    private static PipelineRun run() {
        return new PipelineRun(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                1,
                "{}",
                7,
                PipelineRunStatus.SUCCEEDED,
                PipelineTriggerSource.MANUAL,
                "user-1",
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
}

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
package com.lightningpom.pipeline.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.pipeline.controlplane.pipeline.PipelineMetrics;
import com.lightningpom.pipeline.core.usecase.ManagePipelineTemplatesUseCase;
import com.lightningpom.pipeline.core.usecase.ManagePipelinesUseCase;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import com.lightningpom.pipeline.core.usecase.SimulatePipelineUseCase;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** The workbench routes are gated by the graph-editor capability, not just by the bit in a DTO. */
class PipelineControllerGraphEditorTest {

    private static final PipelineFeatures NO_GRAPH_EDITOR =
            new PipelineFeatures(true, true, true, true, true, true, true, true, true, true, false);

    @Test
    void validateAndSimulateAreRefusedWhenTheGraphEditorIsOff() {
        PipelineController controller = controller();
        assertThrows(PipelineDagDisabledException.class, () -> controller.validate(null, "definition-1", null));
        PipelineRevisionController revisions = revisions();
        assertThrows(PipelineDagDisabledException.class, () -> revisions.simulate(null, "definition-1", null));
    }

    private static PipelineRevisionController revisions() {
        return new PipelineRevisionController(
                mock(ManagePipelinesUseCase.class),
                mock(RunPipelineUseCase.class),
                mock(SimulatePipelineUseCase.class),
                NO_GRAPH_EDITOR,
                Clock.fixed(Instant.parse("2026-11-29T10:00:00Z"), ZoneOffset.UTC),
                mock(PipelineMetrics.class));
    }

    private static PipelineController controller() {
        return new PipelineController(
                mock(ManagePipelinesUseCase.class),
                mock(ManagePipelineTemplatesUseCase.class),
                mock(RunPipelineUseCase.class),
                mock(SimulatePipelineUseCase.class),
                NO_GRAPH_EDITOR,
                Clock.fixed(Instant.parse("2026-11-29T10:00:00Z"), ZoneOffset.UTC),
                mock(PipelineMetrics.class));
    }
}

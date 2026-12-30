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
package com.lightningpom.pipeline.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineRunStore;
import com.lightningpom.pipeline.core.pipeline.PipelineStartResult;
import java.time.Instant;
import java.util.Optional;

/**
 * The post-conflict half of a start: replay the concurrent writer's committed result when there is one,
 * otherwise surface the conflict with the active run that caused it.
 */
final class RunPipelineConflictReplay {

    private final RunPipelineCrossTenantSupport crossTenantSupport;
    private final PipelineRunStore runs;

    RunPipelineConflictReplay(RunPipelineCrossTenantSupport crossTenantSupport, PipelineRunStore runs) {
        this.crossTenantSupport = crossTenantSupport;
        this.runs = runs;
    }

    PipelineStartResult replayAfterConflictOrThrow(
            TenantId tenant,
            PipelineDefinition definition,
            PipelineRunExecution execution,
            String idempotencyKey,
            Instant now,
            RunPipelineUseCase.CrossTenantParent crossTenantParent,
            RunPipelineStarter.Host host,
            PipelineConflictException conflict) {
        Optional<PipelineStartResult> replayed = crossTenantSupport.replayAfterConflict(
                tenant, definition, execution, idempotencyKey, now, crossTenantParent, host);
        if (replayed.isPresent()) {
            return replayed.get();
        }
        PipelineRun active = runs.activeRun(tenant.value(), definition.id()).orElse(null);
        throw new PipelineConflictException(conflict.getMessage(), active == null ? null : active.id());
    }
}

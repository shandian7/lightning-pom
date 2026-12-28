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
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineExecutionMode;
import com.lightningpom.pipeline.core.pipeline.PipelineParameterResolver;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueItem;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunExecution;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Execution-plan construction for {@link RunPipelineUseCase}: resolved parameters, run records and queue items. */
final class RunPipelineExecutions {

    private final PipelineDefinitionQueries definitions;
    private final PipelineFeatures features;
    private final Duration queueLease;
    private final boolean deliveryFailureAffectsRun;
    private final PipelineAdmissionStore admission;
    private final int maxQueueDepth;

    RunPipelineExecutions(
            PipelineDefinitionQueries definitions,
            PipelineFeatures features,
            Duration queueLease,
            boolean deliveryFailureAffectsRun,
            PipelineAdmissionStore admission,
            int maxQueueDepth) {
        this.definitions = definitions;
        this.features = features;
        this.queueLease = queueLease;
        this.deliveryFailureAffectsRun = deliveryFailureAffectsRun;
        this.admission = admission;
        this.maxQueueDepth = maxQueueDepth;
    }

    boolean deliveryFailureAffectsRun() {
        return deliveryFailureAffectsRun;
    }

    PipelineAdmissionStore admission() {
        return admission;
    }

    int maxQueueDepth() {
        return maxQueueDepth;
    }

    PipelineDefinition requireDefinition(TenantId tenant, UUID id) {
        return definitions
                .findDefinition(tenant.value(), id)
                .orElseThrow(() ->
                        new com.lightningpom.core.pipeline.PipelineNotFoundException("pipeline " + id + " not found"));
    }

    PipelineRunExecution freshExecution(PipelineRun original, PipelineDefinitionSnapshot snapshot, Instant now) {
        PipelineRunExecution prior = original.execution();
        int queueTtl = snapshot.options().concurrency() == null
                ? 3600
                : snapshot.options().concurrency().queueTtlSeconds();
        return new PipelineRunExecution(
                null,
                null,
                null,
                0,
                0,
                null,
                prior.parametersJson(),
                "{}",
                prior.concurrencyKey(),
                PipelineQueueState.WAITING,
                prior.priority(),
                now,
                now.plusSeconds(queueTtl),
                null,
                snapshot.definitionVersion(),
                2,
                PipelineExecutionMode.EXECUTE);
    }

    PipelineRunExecution executionFor(
            PipelineDefinition definition, Map<String, Object> parameters, int priority, Instant now) {
        return executionFor(definition, parameters, priority, PipelineExecutionMode.EXECUTE, now);
    }

    PipelineRunExecution executionFor(
            PipelineDefinition definition,
            Map<String, Object> parameters,
            int priority,
            PipelineExecutionMode executionMode,
            Instant now) {
        if (definition.options().formatVersion() != 2) {
            return PipelineRunExecution.v1Defaults().withExecutionMode(executionMode);
        }
        features.requireDefinition(2);
        PipelineParameterResolver.Resolved resolved =
                PipelineParameterResolver.resolve(definition.options(), definition.id(), parameters);
        int queueTtl = definition.options().concurrency() == null
                ? 3600
                : definition.options().concurrency().queueTtlSeconds();
        return PipelineRunExecution.v2(
                        resolved.concurrencyKey(),
                        resolved.json(),
                        PipelineQueueState.WAITING,
                        priority,
                        now,
                        now.plusSeconds(queueTtl))
                .withDefinitionRevision(definition.definitionVersion())
                .withExecutionMode(executionMode);
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    PipelineRun newRequested(
            String actor,
            TenantId tenant,
            PipelineDefinition definition,
            PipelineDefinitionSnapshot snapshot,
            String snapshotJson,
            PipelineTriggerSource source,
            String idempotencyKey,
            UUID rerunOf,
            PipelineRunExecution execution,
            Instant now) {
        UUID runId = UUID.randomUUID();
        PipelineRunExecution runExecution = snapshot.options().formatVersion() == 2
                ? execution.withRootRunId(execution.rootRunId() == null ? runId : execution.rootRunId())
                : execution;
        return new PipelineRun(
                runId,
                tenant.value(),
                definition.id(),
                snapshot.definitionVersion(),
                snapshotJson,
                1,
                com.lightningpom.core.pipeline.PipelineRunStatus.QUEUED,
                source,
                actor,
                idempotencyKey == null || idempotencyKey.isBlank() ? null : idempotencyKey,
                rerunOf,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                snapshot.options().formatVersion() == 2 ? null : now.plus(queueLease),
                null,
                0,
                now,
                now,
                runExecution);
    }

    PipelineQueueItem newQueueItem(PipelineRun created, Instant now) {
        return new PipelineQueueItem(
                UUID.randomUUID(),
                created.tenantId(),
                PipelineQueueItem.SubjectType.RUN,
                created.id(),
                created.id(),
                null,
                created.execution().concurrencyKey(),
                created.execution().priority(),
                PipelineQueueItem.State.WAITING,
                created.execution().queuedAt(),
                created.execution().queueExpiresAt(),
                null,
                null,
                now,
                now);
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    PipelineRunExecution chainExecution(
            PipelineDefinitionSnapshot snapshot,
            UUID definitionId,
            Map<String, Object> parameters,
            int priority,
            UUID upstreamRunId,
            UUID upstreamRootRunId,
            int upstreamChainDepth,
            UUID chainTriggerId,
            int queueTtlSeconds,
            Instant now) {
        PipelineParameterResolver.Resolved resolved =
                PipelineParameterResolver.resolve(snapshot.options(), definitionId, parameters);
        return snapshot.options().formatVersion() == 2
                ? new PipelineRunExecution(
                        upstreamRunId,
                        upstreamRootRunId == null ? upstreamRunId : upstreamRootRunId,
                        null,
                        0,
                        upstreamChainDepth + 1,
                        chainTriggerId,
                        resolved.json(),
                        "{}",
                        resolved.concurrencyKey(),
                        PipelineQueueState.WAITING,
                        priority,
                        now,
                        now.plusSeconds(queueTtlSeconds),
                        null,
                        snapshot.definitionVersion(),
                        2,
                        PipelineExecutionMode.EXECUTE)
                : new PipelineRunExecution(
                        upstreamRunId,
                        upstreamRootRunId == null ? upstreamRunId : upstreamRootRunId,
                        null,
                        0,
                        upstreamChainDepth + 1,
                        chainTriggerId,
                        resolved.json(),
                        "{}",
                        null,
                        PipelineQueueState.WAITING,
                        priority,
                        null,
                        null,
                        null,
                        snapshot.definitionVersion(),
                        1,
                        PipelineExecutionMode.EXECUTE);
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    PipelineRunExecution subPipelineExecution(
            PipelineDefinitionSnapshot snapshot,
            UUID definitionId,
            Map<String, Object> parameters,
            int priority,
            UUID parentRunId,
            UUID rootRunId,
            UUID parentStageRunId,
            int callDepth,
            int chainDepth,
            Instant now) {
        PipelineParameterResolver.Resolved resolved =
                PipelineParameterResolver.resolve(snapshot.options(), definitionId, parameters);
        int queueTtl = snapshot.options().concurrency() == null
                ? 3600
                : snapshot.options().concurrency().queueTtlSeconds();
        return new PipelineRunExecution(
                parentRunId,
                rootRunId,
                parentStageRunId,
                callDepth,
                chainDepth,
                null,
                resolved.json(),
                "{}",
                snapshot.options().formatVersion() == 2 ? resolved.concurrencyKey() : null,
                PipelineQueueState.WAITING,
                priority,
                now,
                now.plusSeconds(queueTtl),
                null,
                snapshot.definitionVersion(),
                snapshot.options().formatVersion(),
                PipelineExecutionMode.EXECUTE);
    }

    PipelineRunExecution crossTenantExecution(
            PipelineDefinitionSnapshot snapshot,
            UUID definitionId,
            Map<String, Object> parameters,
            int priority,
            RunPipelineUseCase.CrossTenantParent parent,
            Instant now) {
        PipelineParameterResolver.Resolved resolved =
                PipelineParameterResolver.resolve(snapshot.options(), definitionId, parameters);
        int queueTtl = snapshot.options().concurrency() == null
                ? 3600
                : snapshot.options().concurrency().queueTtlSeconds();
        return new PipelineRunExecution(
                null,
                null,
                null,
                parent.callDepth(),
                parent.chainDepth(),
                null,
                resolved.json(),
                "{}",
                snapshot.options().formatVersion() == 2 ? resolved.concurrencyKey() : null,
                PipelineQueueState.WAITING,
                priority,
                now,
                now.plusSeconds(queueTtl),
                null,
                snapshot.definitionVersion(),
                snapshot.options().formatVersion(),
                PipelineExecutionMode.EXECUTE);
    }

    static void validateReplayParameters(PipelineRun existing, PipelineRunExecution requested) {
        if (existing.execution().definitionFormatVersion() == 2
                && !existing.execution().parametersJson().equals(requested.parametersJson())) {
            throw new com.lightningpom.pipeline.core.pipeline.PipelineIdempotencyConflictException(
                    "idempotency key was already used with different parameters");
        }
    }
}

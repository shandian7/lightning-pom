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
import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineDisabledException;
import com.lightningpom.pipeline.core.pipeline.PipelineExecutionMode;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantRequiredException;
import com.lightningpom.pipeline.core.pipeline.PipelineGraphValidator;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStartResult;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** The caller-facing start entries of {@link RunPipelineUseCase}: validation, execution plans and sub-pipeline calls. */
final class RunPipelineStarter {

    abstract static class Host {
        @SuppressWarnings("PMD.ExcessiveParameterList")
        abstract PipelineStartResult startCore(
                String actor,
                TenantId tenant,
                PipelineDefinition definition,
                PipelineDefinitionSnapshot snapshot,
                String snapshotJson,
                com.lightningpom.core.pipeline.PipelineTriggerSource source,
                UUID rerunOf,
                PipelineRunExecution execution,
                String idempotencyKey,
                Instant now,
                RunPipelineUseCase.CrossTenantParent crossTenant);

        abstract PipelineStartResult inTransaction(Supplier<PipelineStartResult> work);
    }

    private final PipelineFeatures features;
    private final PipelineCrossTenantRunLinkStore crossTenantRuns;
    private final RunPipelineExecutions executions;
    private final RunPipelineCrossTenantSupport crossTenant;

    RunPipelineStarter(
            PipelineFeatures features,
            PipelineCrossTenantRunLinkStore crossTenantRuns,
            RunPipelineExecutions executions,
            RunPipelineCrossTenantSupport crossTenant) {
        this.features = features;
        this.crossTenantRuns = crossTenantRuns;
        this.executions = executions;
        this.crossTenant = crossTenant;
    }

    void prepareStart(PipelineDefinition definition, PipelineDefinitionSnapshot snapshot, String snapshotJson) {
        features.requireDefinition(snapshot.options().formatVersion());
        if (!definition.enabled()) {
            throw new PipelineDisabledException("pipeline is disabled");
        }
        // The snapshot is what every later tick parses; a definition that cannot fit in a megabyte is refused
        // here, where an operator can still fix it, rather than on the executor's first read of the row.
        int snapshotLimit = snapshot.options().formatVersion() == 2
                ? PipelineGraphValidator.MAX_SNAPSHOT_BYTES
                : PipelineValidator.MAX_SNAPSHOT_BYTES;
        if (snapshotJson != null && snapshotJson.getBytes(StandardCharsets.UTF_8).length > snapshotLimit) {
            throw new StageRefInvalidException("definition snapshot exceeds its size limit");
        }
    }

    PipelineStartResult startManual(
            Principal caller,
            TenantId tenant,
            UUID definitionId,
            Map<String, Object> parameters,
            int priority,
            String idempotencyKey,
            Instant now,
            Host host) {
        if (priority < 0 || priority > 9) {
            throw new com.lightningpom.core.pipeline.PipelineLimitExceededException(
                    "pipeline priority must be between 0 and 9");
        }
        PipelineDefinition definition = executions.requireDefinition(tenant, definitionId);
        PipelineDefinitionSnapshot snapshot =
                PipelineDefinitionSnapshot.of(definition, executions.deliveryFailureAffectsRun());
        return host.startCore(
                caller.id(),
                tenant,
                definition,
                snapshot,
                PipelineJson.writeSnapshot(snapshot),
                com.lightningpom.core.pipeline.PipelineTriggerSource.MANUAL,
                null,
                executions.executionFor(definition, parameters, priority, now),
                idempotencyKey,
                now,
                null);
    }

    PipelineStartResult startDry(
            Principal caller,
            TenantId tenant,
            UUID definitionId,
            Map<String, Object> parameters,
            int priority,
            String idempotencyKey,
            Instant now,
            Host host) {
        PipelineDefinition definition = executions.requireDefinition(tenant, definitionId);
        PipelineDefinitionSnapshot snapshot =
                PipelineDefinitionSnapshot.ofAll(definition).withExecutionMode(PipelineExecutionMode.DRY_RUN);
        return host.startCore(
                caller.id(),
                tenant,
                definition,
                snapshot,
                PipelineJson.writeSnapshot(snapshot),
                com.lightningpom.core.pipeline.PipelineTriggerSource.MANUAL,
                null,
                executions.executionFor(definition, parameters, priority, PipelineExecutionMode.DRY_RUN, now),
                idempotencyKey,
                now,
                null);
    }

    PipelineStartResult startAutomatic(
            TenantId tenant,
            UUID definitionId,
            com.lightningpom.core.pipeline.PipelineTriggerSource source,
            String actor,
            String idempotencyKey,
            boolean dryRun,
            Instant now,
            Host host) {
        if (source != com.lightningpom.core.pipeline.PipelineTriggerSource.CRON
                && source != com.lightningpom.core.pipeline.PipelineTriggerSource.HOOK) {
            throw new IllegalArgumentException("automatic starts require CRON or HOOK");
        }
        PipelineDefinition definition = executions.requireDefinition(tenant, definitionId);
        PipelineDefinitionSnapshot snapshot = dryRun
                ? PipelineDefinitionSnapshot.ofAll(definition).withExecutionMode(PipelineExecutionMode.DRY_RUN)
                : PipelineDefinitionSnapshot.of(definition, executions.deliveryFailureAffectsRun());
        return host.startCore(
                actor,
                tenant,
                definition,
                snapshot,
                PipelineJson.writeSnapshot(snapshot),
                source,
                null,
                executions.executionFor(
                        definition,
                        null,
                        5,
                        dryRun ? PipelineExecutionMode.DRY_RUN : PipelineExecutionMode.EXECUTE,
                        now),
                idempotencyKey,
                now,
                null);
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    PipelineStartResult startChain(
            TenantId tenant,
            UUID definitionId,
            PipelineDefinitionSnapshot snapshot,
            String snapshotJson,
            Map<String, Object> parameters,
            int priority,
            String idempotencyKey,
            UUID chainTriggerId,
            UUID upstreamRunId,
            UUID upstreamRootRunId,
            int upstreamChainDepth,
            int queueTtlSeconds,
            Instant now,
            Host host) {
        features.requireChains();
        if (snapshot == null) {
            throw new PipelineFormatUnsupportedException("chain definition snapshot is required");
        }
        if (priority < 0 || priority > 9) {
            throw new PipelineLimitExceededException("pipeline priority must be between 0 and 9");
        }
        PipelineDefinition definition = executions.requireDefinition(tenant, definitionId);
        PipelineRunExecution execution = executions.chainExecution(
                snapshot,
                definitionId,
                parameters,
                priority,
                upstreamRunId,
                upstreamRootRunId,
                upstreamChainDepth,
                chainTriggerId,
                queueTtlSeconds,
                now);
        return host.startCore(
                "pipeline-chain:" + chainTriggerId,
                tenant,
                definition,
                snapshot,
                snapshotJson,
                com.lightningpom.core.pipeline.PipelineTriggerSource.CHAIN,
                null,
                execution,
                idempotencyKey,
                now,
                null);
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    PipelineStartResult startSubPipeline(
            TenantId tenant,
            UUID definitionId,
            PipelineDefinitionSnapshot snapshot,
            String snapshotJson,
            Map<String, Object> parameters,
            int priority,
            String idempotencyKey,
            String actor,
            UUID parentRunId,
            UUID rootRunId,
            UUID parentStageRunId,
            int callDepth,
            int chainDepth,
            Instant now,
            Host host) {
        if (priority < 0 || priority > 9) {
            throw new com.lightningpom.core.pipeline.PipelineLimitExceededException(
                    "pipeline priority must be between 0 and 9");
        }
        if (snapshot == null) {
            throw new PipelineFormatUnsupportedException("sub-pipeline definition snapshot is required");
        }
        PipelineDefinition definition = executions.requireDefinition(tenant, definitionId);
        PipelineRunExecution execution = executions.subPipelineExecution(
                snapshot,
                definitionId,
                parameters,
                priority,
                parentRunId,
                rootRunId,
                parentStageRunId,
                callDepth,
                chainDepth,
                now);
        return host.startCore(
                actor == null || actor.isBlank() ? "system" : actor,
                tenant,
                definition,
                snapshot,
                snapshotJson,
                com.lightningpom.core.pipeline.PipelineTriggerSource.PIPELINE,
                null,
                execution,
                idempotencyKey,
                now,
                null);
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    PipelineStartResult startCrossTenantSubPipeline(
            TenantId childTenant,
            UUID definitionId,
            PipelineDefinitionSnapshot snapshot,
            String snapshotJson,
            Map<String, Object> parameters,
            int priority,
            String idempotencyKey,
            RunPipelineUseCase.CrossTenantParent parent,
            Instant now,
            Host host) {
        Objects.requireNonNull(childTenant, "childTenant");
        Objects.requireNonNull(parent, "parent");
        if (parent.parentTenantId().equals(childTenant.value())) {
            throw new PipelineGrantInvalidException("a cross-tenant sub-pipeline must span two tenants");
        }
        if (priority < 0 || priority > 9) {
            throw new PipelineLimitExceededException("pipeline priority must be between 0 and 9");
        }
        if (snapshot == null) {
            throw new PipelineFormatUnsupportedException("sub-pipeline definition snapshot is required");
        }
        if (crossTenantRuns != null) {
            PipelineCrossTenantRunLink existing = crossTenantRuns
                    .find(parent.parentTenantId(), parent.parentRunId(), parent.parentStageRunId())
                    .orElse(null);
            if (existing != null) {
                PipelineRun child = crossTenant.requireMatchingCrossTenantChild(childTenant, definitionId, existing);
                return host.inTransaction(
                        () -> new PipelineStartResult(crossTenant.ensureCrossTenantLink(child, parent, now), true));
            }
        }
        if (!features.crossTenant()) {
            throw new PipelineGrantInvalidException("cross-tenant sub-pipelines are disabled");
        }
        if (crossTenant.grantsMissing()) {
            throw new PipelineGrantRequiredException("cross-tenant sub-pipeline storage is not configured");
        }
        PipelineDefinition definition = executions.requireDefinition(childTenant, definitionId);
        PipelineRunExecution execution =
                executions.crossTenantExecution(snapshot, definitionId, parameters, priority, parent, now);
        return host.startCore(
                "pipeline:" + parent.parentRunId(),
                childTenant,
                definition,
                snapshot,
                snapshotJson,
                com.lightningpom.core.pipeline.PipelineTriggerSource.PIPELINE,
                null,
                execution,
                idempotencyKey,
                now,
                parent);
    }
}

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
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelResultView;
import com.lightningpom.pipeline.core.pipeline.PipelineChildRunResolver;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueFullException;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunCreation;
import com.lightningpom.pipeline.core.pipeline.PipelineRunExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineRunStore;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStore;
import com.lightningpom.pipeline.core.pipeline.PipelineStartResult;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Manual trigger, idempotent rerun and the persisted cancellation request. */
public final class RunPipelineUseCase extends RunPipelineStarter.Host {

    /** Starting, rerunning, pausing and resuming a run: the daily operation of a definition. */
    public static final Action RUN_ACTION = Action.RUN_PIPELINES;

    /** Stopping a run and driving its cancellation ACK path. */
    public static final Action CANCEL_ACTION = Action.CANCEL_PIPELINES;

    public static final String RUN = "pipeline.run";
    public static final String CANCEL = "pipeline.cancel";
    public static final String RERUN = "pipeline.rerun";
    public static final String PAUSE = "pipeline.run.pause";
    public static final String RESUME = "pipeline.run.resume";
    public static final int MAX_QUEUE_DEPTH = 1000;

    private final PipelineRunStore runs;
    private final PipelineStageStore stages;
    private final PipelineValidator validator;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final PipelineCrossTenantRunLinkStore crossTenantRuns;
    private final RunPipelineExecutions executions;
    private final RunPipelineCrossTenantSupport crossTenantSupport;
    private final RunPipelineStarter starter;
    private final RunPipelineCancellations cancellations;
    private final RunPipelineLifecycle lifecycle;

    public RunPipelineUseCase(RunPipelineDeps deps) {
        PipelineDefinitionQueries definitions = deps.definitions();
        this.runs = deps.runs();
        this.stages = deps.stages();
        this.validator = deps.validator();
        this.audit = deps.audit();
        this.unitOfWork = deps.unitOfWork();
        this.crossTenantRuns = deps.crossTenantRuns();
        PipelineChildRunResolver childRuns =
                crossTenantRuns == null ? null : new PipelineChildRunResolver(crossTenantRuns);
        this.executions = new RunPipelineExecutions(
                definitions,
                deps.features(),
                deps.queueLease(),
                deps.deliveryFailureAffectsRun(),
                deps.admission(),
                deps.maxQueueDepth());
        this.crossTenantSupport = new RunPipelineCrossTenantSupport(definitions, runs, deps.grants(), crossTenantRuns);
        this.starter = new RunPipelineStarter(deps.features(), crossTenantRuns, executions, crossTenantSupport);
        this.cancellations = new RunPipelineCancellations(runs, stages, childRuns, deps.cancelAckTimeout());
        this.lifecycle = new RunPipelineLifecycle(
                runs, stages, unitOfWork, cancellations, deps.queueLease(), deps.cancelAckTimeout(), this::recordAudit);
    }

    public PipelineStartResult start(
            Principal caller, TenantId tenant, UUID definitionId, String idempotencyKey, Instant now) {
        return starter.startManual(caller, tenant, definitionId, null, 5, idempotencyKey, now, this);
    }

    public PipelineStartResult start(
            Principal caller,
            TenantId tenant,
            UUID definitionId,
            Map<String, Object> parameters,
            int priority,
            String idempotencyKey,
            Instant now) {
        RoleBasedAuthorizer.require(caller, RUN_ACTION, tenant);
        return starter.startManual(caller, tenant, definitionId, parameters, priority, idempotencyKey, now, this);
    }

    public PipelineStartResult startDryRun(
            Principal caller,
            TenantId tenant,
            UUID definitionId,
            Map<String, Object> parameters,
            int priority,
            String idempotencyKey,
            Instant now) {
        RoleBasedAuthorizer.require(caller, RUN_ACTION, tenant);
        return starter.startDry(caller, tenant, definitionId, parameters, priority, idempotencyKey, now, this);
    }

    public PipelineStartResult startAutomatic(
            TenantId tenant,
            UUID definitionId,
            PipelineTriggerSource source,
            String actor,
            String idempotencyKey,
            Instant now) {
        return starter.startAutomatic(tenant, definitionId, source, actor, idempotencyKey, false, now, this);
    }

    public PipelineStartResult startAutomatic(
            TenantId tenant,
            UUID definitionId,
            PipelineTriggerSource source,
            String actor,
            String idempotencyKey,
            boolean dryRun,
            Instant now) {
        return starter.startAutomatic(tenant, definitionId, source, actor, idempotencyKey, dryRun, now, this);
    }

    public PipelineStartResult startChain(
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
            Instant now) {
        return starter.startChain(
                tenant,
                definitionId,
                snapshot,
                snapshotJson,
                parameters,
                priority,
                idempotencyKey,
                chainTriggerId,
                upstreamRunId,
                upstreamRootRunId,
                upstreamChainDepth,
                queueTtlSeconds,
                now,
                this);
    }

    public PipelineStartResult startSubPipeline(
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
            Instant now) {
        return starter.startSubPipeline(
                tenant,
                definitionId,
                snapshot,
                snapshotJson,
                parameters,
                priority,
                idempotencyKey,
                actor,
                parentRunId,
                rootRunId,
                parentStageRunId,
                callDepth,
                chainDepth,
                now,
                this);
    }

    public PipelineStartResult startCrossTenantSubPipeline(
            TenantId childTenant,
            UUID definitionId,
            PipelineDefinitionSnapshot snapshot,
            String snapshotJson,
            Map<String, Object> parameters,
            int priority,
            String idempotencyKey,
            CrossTenantParent parent,
            Instant now) {
        return starter.startCrossTenantSubPipeline(
                childTenant,
                definitionId,
                snapshot,
                snapshotJson,
                parameters,
                priority,
                idempotencyKey,
                parent,
                now,
                this);
    }

    public PipelineStartResult rerun(
            Principal caller,
            TenantId tenant,
            UUID originalRunId,
            boolean useCurrentDefinition,
            PipelineDefinitionSnapshot snapshot,
            String snapshotJson,
            String idempotencyKey,
            Instant now) {
        RoleBasedAuthorizer.require(caller, RUN_ACTION, tenant);
        return crossTenantSupport.rerun(
                caller,
                tenant,
                originalRunId,
                useCurrentDefinition,
                snapshot,
                snapshotJson,
                idempotencyKey,
                now,
                executions,
                this);
    }

    public PipelineRun pause(Principal caller, TenantId tenant, UUID runId, String reason, Instant now) {
        RoleBasedAuthorizer.require(caller, RUN_ACTION, tenant);
        return lifecycle.pause(caller, tenant, runId, reason, now);
    }

    public PipelineRun resume(Principal caller, TenantId tenant, UUID runId, Instant now) {
        RoleBasedAuthorizer.require(caller, RUN_ACTION, tenant);
        return lifecycle.resume(caller, tenant, runId, now);
    }

    public PipelineCancelResultView cancel(Principal caller, TenantId tenant, UUID runId, Instant now) {
        RoleBasedAuthorizer.require(caller, CANCEL_ACTION, tenant);
        return lifecycle.cancel(caller, tenant, runId, now);
    }

    private void recordAudit(
            Principal caller, TenantId tenant, String action, String target, String detail, Instant now) {
        unitOfWork.run(() -> {
            audit.append(AuditEvent.of(tenant, caller.id(), action, target, AuditDetails.checked(detail), now));
            return null;
        });
    }

    @Override
    PipelineStartResult startCore(
            String actor,
            TenantId tenant,
            PipelineDefinition definition,
            PipelineDefinitionSnapshot snapshot,
            String snapshotJson,
            PipelineTriggerSource source,
            UUID rerunOf,
            PipelineRunExecution execution,
            String idempotencyKey,
            Instant now,
            CrossTenantParent crossTenantParent) {
        starter.prepareStart(definition, snapshot, snapshotJson);
        Optional<PipelineStartResult> existing = crossTenantSupport.replayIfExists(
                tenant, definition, execution, idempotencyKey, now, crossTenantParent, this);
        if (existing.isPresent()) {
            return existing.get();
        }
        if (snapshot.options().formatVersion() == 1) {
            validator.validateSnapshot(tenant, snapshot);
        }
        PipelineRun requested = executions.newRequested(
                actor, tenant, definition, snapshot, snapshotJson, source, idempotencyKey, rerunOf, execution, now);
        PipelineStartResult result;
        try {
            result = unitOfWork.run(() -> {
                if (crossTenantParent != null) {
                    PipelineCrossTenantRunLink concurrent = crossTenantRuns
                            .find(
                                    crossTenantParent.parentTenantId(),
                                    crossTenantParent.parentRunId(),
                                    crossTenantParent.parentStageRunId())
                            .orElse(null);
                    if (concurrent != null) {
                        PipelineRun child =
                                crossTenantSupport.requireMatchingCrossTenantChild(tenant, definition.id(), concurrent);
                        return new PipelineStartResult(
                                crossTenantSupport.ensureCrossTenantLink(child, crossTenantParent, now), true);
                    }
                    crossTenantSupport.authorizeCrossTenantCall(tenant, definition.id(), crossTenantParent, now);
                }
                PipelineRunCreation creation = runs.createRun(definition, requested);
                if (creation.replayed()) {
                    PipelineRun child = crossTenantParent == null
                            ? creation.run()
                            : crossTenantSupport.ensureCrossTenantLink(creation.run(), crossTenantParent, now);
                    return new PipelineStartResult(child, true);
                }
                PipelineRun created = creation.run();
                if (crossTenantParent != null) {
                    crossTenantSupport.ensureCrossTenantLink(created, crossTenantParent, now);
                }
                if (executions.admission() != null && created.execution().definitionFormatVersion() == 2) {
                    executions.admission().lockAdmission(created.tenantId());
                    if (executions.admission().countWaitingQueueItems(created.tenantId())
                            >= executions.maxQueueDepth()) {
                        throw new PipelineQueueFullException("tenant pipeline queue is full");
                    }
                    executions.admission().createQueueItem(executions.newQueueItem(created, now));
                }
                audit.append(AuditEvent.of(
                        tenant,
                        actor,
                        source == PipelineTriggerSource.RERUN ? RERUN : RUN,
                        AuditTargets.PIPELINE_RUN + created.id(),
                        AuditDetails.of(
                                "definitionId", definition.id().toString(),
                                "runId", created.id().toString(),
                                "runNo", created.runNo(),
                                "source", source.name()),
                        now));
                return new PipelineStartResult(created, false);
            });
        } catch (PipelineConflictException conflict) {
            Optional<PipelineStartResult> replayed = crossTenantSupport.replayAfterConflict(
                    tenant, definition, execution, idempotencyKey, now, crossTenantParent, this);
            if (replayed.isPresent()) {
                return replayed.get();
            }
            PipelineRun active = runs.activeRun(tenant.value(), definition.id()).orElse(null);
            throw new PipelineConflictException(conflict.getMessage(), active == null ? null : active.id());
        }
        return result;
    }

    @Override
    PipelineStartResult inTransaction(Supplier<PipelineStartResult> work) {
        return unitOfWork.run(work);
    }

    public record CrossTenantParent(
            UUID parentTenantId,
            UUID parentRunId,
            UUID parentStageRunId,
            UUID parentDefinitionId,
            UUID grantId,
            String instanceKey,
            int callDepth,
            int chainDepth,
            PipelineCrossTenantRunLink.Mode mode) {
        public CrossTenantParent {
            Objects.requireNonNull(parentTenantId, "parentTenantId");
            Objects.requireNonNull(parentRunId, "parentRunId");
            Objects.requireNonNull(parentStageRunId, "parentStageRunId");
            Objects.requireNonNull(parentDefinitionId, "parentDefinitionId");
            Objects.requireNonNull(grantId, "grantId");
            Objects.requireNonNull(mode, "mode");
            if (callDepth < 0 || callDepth > 8) {
                throw new IllegalArgumentException("sub-pipeline call depth must be between 0 and 8");
            }
            instanceKey = instanceKey == null ? "" : instanceKey;
        }
    }
}

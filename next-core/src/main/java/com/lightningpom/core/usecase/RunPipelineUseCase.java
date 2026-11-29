package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.core.pipeline.PipelineCancelNotAllowedException;
import com.lightningpom.core.pipeline.PipelineCancelOutcome;
import com.lightningpom.core.pipeline.PipelineCancelResultView;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineDefinition;
import com.lightningpom.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.core.pipeline.PipelineDisabledException;
import com.lightningpom.core.pipeline.PipelineExecutionMode;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineIdempotencyConflictException;
import com.lightningpom.core.pipeline.PipelineJson;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineParameterResolver;
import com.lightningpom.core.pipeline.PipelineQueueFullException;
import com.lightningpom.core.pipeline.PipelineQueueItem;
import com.lightningpom.core.pipeline.PipelineQueueState;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineRunCreation;
import com.lightningpom.core.pipeline.PipelineRunExecution;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineStageRun;
import com.lightningpom.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.core.pipeline.PipelineStageStatus;
import com.lightningpom.core.pipeline.PipelineStartResult;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.pipeline.PipelineValidator;
import com.lightningpom.core.pipeline.StageRefInvalidException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Manual trigger, idempotent rerun and the persisted cancellation request. */
public final class RunPipelineUseCase {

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

    private final PipelineStore store;
    private final PipelineValidator validator;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final Duration queueLease;
    private final Duration cancelAckTimeout;
    private final boolean deliveryFailureAffectsRun;
    private final PipelineFeatures features;
    private final PipelineAdmissionStore admission;
    private final int maxQueueDepth;

    public RunPipelineUseCase(
            PipelineStore store,
            PipelineValidator validator,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Duration queueLease,
            Duration cancelAckTimeout) {
        this(store, validator, audit, unitOfWork, queueLease, cancelAckTimeout, false);
    }

    public RunPipelineUseCase(
            PipelineStore store,
            PipelineValidator validator,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Duration queueLease,
            Duration cancelAckTimeout,
            boolean deliveryFailureAffectsRun) {
        this(
                store,
                validator,
                audit,
                unitOfWork,
                queueLease,
                cancelAckTimeout,
                deliveryFailureAffectsRun,
                PipelineFeatures.disabled());
    }

    public RunPipelineUseCase(
            PipelineStore store,
            PipelineValidator validator,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Duration queueLease,
            Duration cancelAckTimeout,
            boolean deliveryFailureAffectsRun,
            PipelineFeatures features) {
        this(
                store,
                validator,
                audit,
                unitOfWork,
                queueLease,
                cancelAckTimeout,
                deliveryFailureAffectsRun,
                features,
                null);
    }

    public RunPipelineUseCase(
            PipelineStore store,
            PipelineValidator validator,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Duration queueLease,
            Duration cancelAckTimeout,
            boolean deliveryFailureAffectsRun,
            PipelineFeatures features,
            PipelineAdmissionStore admission) {
        this(
                store,
                validator,
                audit,
                unitOfWork,
                queueLease,
                cancelAckTimeout,
                deliveryFailureAffectsRun,
                features,
                admission,
                MAX_QUEUE_DEPTH);
    }

    public RunPipelineUseCase(
            PipelineStore store,
            PipelineValidator validator,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Duration queueLease,
            Duration cancelAckTimeout,
            boolean deliveryFailureAffectsRun,
            PipelineFeatures features,
            PipelineAdmissionStore admission,
            int maxQueueDepth) {
        this.store = store;
        this.validator = validator;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.queueLease = queueLease == null || queueLease.isNegative() || queueLease.isZero()
                ? Duration.ofSeconds(60)
                : queueLease;
        this.cancelAckTimeout = cancelAckTimeout == null || cancelAckTimeout.isNegative() || cancelAckTimeout.isZero()
                ? Duration.ofSeconds(60)
                : cancelAckTimeout;
        this.deliveryFailureAffectsRun = deliveryFailureAffectsRun;
        this.features = features == null ? PipelineFeatures.disabled() : features;
        this.admission = admission;
        this.maxQueueDepth = maxQueueDepth < 1 ? MAX_QUEUE_DEPTH : maxQueueDepth;
    }

    public PipelineStartResult start(
            Principal caller, TenantId tenant, UUID definitionId, String idempotencyKey, Instant now) {
        return start(caller, tenant, definitionId, null, 5, idempotencyKey, now);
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
        if (priority < 0 || priority > 9) {
            throw new com.lightningpom.core.pipeline.PipelineLimitExceededException(
                    "pipeline priority must be between 0 and 9");
        }
        PipelineDefinition definition = requireDefinition(tenant, definitionId);
        PipelineDefinitionSnapshot snapshot = PipelineDefinitionSnapshot.of(definition, deliveryFailureAffectsRun);
        return start(
                caller.id(),
                tenant,
                definition,
                snapshot,
                PipelineJson.writeSnapshot(snapshot),
                PipelineTriggerSource.MANUAL,
                null,
                executionFor(definition, parameters, priority, now),
                idempotencyKey,
                now);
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
        PipelineDefinition definition = requireDefinition(tenant, definitionId);
        PipelineDefinitionSnapshot snapshot =
                PipelineDefinitionSnapshot.ofAll(definition).withExecutionMode(PipelineExecutionMode.DRY_RUN);
        return start(
                caller.id(),
                tenant,
                definition,
                snapshot,
                PipelineJson.writeSnapshot(snapshot),
                PipelineTriggerSource.MANUAL,
                null,
                executionFor(definition, parameters, priority, PipelineExecutionMode.DRY_RUN, now),
                idempotencyKey,
                now);
    }

    public PipelineStartResult startAutomatic(
            TenantId tenant,
            UUID definitionId,
            PipelineTriggerSource source,
            String actor,
            String idempotencyKey,
            Instant now) {
        return startAutomatic(tenant, definitionId, source, actor, idempotencyKey, false, now);
    }

    public PipelineStartResult startAutomatic(
            TenantId tenant,
            UUID definitionId,
            PipelineTriggerSource source,
            String actor,
            String idempotencyKey,
            boolean dryRun,
            Instant now) {
        if (source != PipelineTriggerSource.CRON && source != PipelineTriggerSource.HOOK) {
            throw new IllegalArgumentException("automatic starts require CRON or HOOK");
        }
        PipelineDefinition definition = requireDefinition(tenant, definitionId);
        PipelineDefinitionSnapshot snapshot = dryRun
                ? PipelineDefinitionSnapshot.ofAll(definition).withExecutionMode(PipelineExecutionMode.DRY_RUN)
                : PipelineDefinitionSnapshot.of(definition, deliveryFailureAffectsRun);
        return start(
                actor,
                tenant,
                definition,
                snapshot,
                PipelineJson.writeSnapshot(snapshot),
                source,
                null,
                executionFor(
                        definition,
                        null,
                        5,
                        dryRun ? PipelineExecutionMode.DRY_RUN : PipelineExecutionMode.EXECUTE,
                        now),
                idempotencyKey,
                now);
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
        features.requireChains();
        if (snapshot == null) {
            throw new PipelineFormatUnsupportedException("chain definition snapshot is required");
        }
        if (priority < 0 || priority > 9) {
            throw new PipelineLimitExceededException("pipeline priority must be between 0 and 9");
        }
        PipelineDefinition definition = requireDefinition(tenant, definitionId);
        PipelineParameterResolver.Resolved resolved =
                PipelineParameterResolver.resolve(snapshot.options(), definitionId, parameters);
        PipelineRunExecution execution = snapshot.options().formatVersion() == 2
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
        return start(
                "pipeline-chain:" + chainTriggerId,
                tenant,
                definition,
                snapshot,
                snapshotJson,
                PipelineTriggerSource.CHAIN,
                null,
                execution,
                idempotencyKey,
                now);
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
        if (priority < 0 || priority > 9) {
            throw new com.lightningpom.core.pipeline.PipelineLimitExceededException(
                    "pipeline priority must be between 0 and 9");
        }
        if (snapshot == null) {
            throw new PipelineFormatUnsupportedException("sub-pipeline definition snapshot is required");
        }
        PipelineDefinition definition = requireDefinition(tenant, definitionId);
        PipelineParameterResolver.Resolved resolved =
                PipelineParameterResolver.resolve(snapshot.options(), definitionId, parameters);
        int queueTtl = snapshot.options().concurrency() == null
                ? 3600
                : snapshot.options().concurrency().queueTtlSeconds();
        PipelineRunExecution execution = new PipelineRunExecution(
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
                com.lightningpom.core.pipeline.PipelineExecutionMode.EXECUTE);
        return start(
                actor == null || actor.isBlank() ? "system" : actor,
                tenant,
                definition,
                snapshot,
                snapshotJson,
                PipelineTriggerSource.PIPELINE,
                null,
                execution,
                idempotencyKey,
                now);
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
        PipelineRun original = requireRun(tenant, originalRunId);
        if (original.status() != PipelineRunStatus.FAILED
                && original.status() != PipelineRunStatus.CANCELLED
                && original.status() != PipelineRunStatus.PARTIAL
                && original.status() != PipelineRunStatus.ABNORMAL) {
            throw new PipelineConflictException("only a failed, cancelled, partial or abnormal run may be rerun", null);
        }
        PipelineDefinition definition = useCurrentDefinition
                ? requireDefinition(tenant, original.definitionId())
                : store.findDefinitionIncludingDeleted(tenant.value(), original.definitionId())
                        .orElseThrow(() -> new PipelineNotFoundException("pipeline definition not found"));
        PipelineDefinitionSnapshot selected = useCurrentDefinition
                ? PipelineDefinitionSnapshot.of(definition, deliveryFailureAffectsRun)
                : snapshot == null ? PipelineDefinitionSnapshot.of(definition, deliveryFailureAffectsRun) : snapshot;
        String selectedJson = useCurrentDefinition
                ? PipelineJson.writeSnapshot(selected)
                : snapshotJson == null ? PipelineJson.writeSnapshot(selected) : snapshotJson;
        return start(
                caller.id(),
                tenant,
                definition,
                selected,
                selectedJson,
                PipelineTriggerSource.RERUN,
                original.id(),
                selected.options().formatVersion() == 2
                        ? freshExecution(original, selected, now)
                        : executionFor(definition, null, 5, now),
                idempotencyKey,
                now);
    }

    private PipelineStartResult start(
            String actor,
            TenantId tenant,
            PipelineDefinition definition,
            PipelineDefinitionSnapshot snapshot,
            String snapshotJson,
            PipelineTriggerSource source,
            UUID rerunOf,
            PipelineRunExecution execution,
            String idempotencyKey,
            Instant now) {
        features.requireDefinition(snapshot.options().formatVersion());
        if (!definition.enabled()) {
            throw new PipelineDisabledException("pipeline is disabled");
        }
        // The snapshot is what every later tick parses; a definition that cannot fit in a megabyte is refused
        // here, where an operator can still fix it, rather than on the executor's first read of the row.
        int snapshotLimit = snapshot.options().formatVersion() == 2
                ? com.lightningpom.core.pipeline.PipelineGraphValidator.MAX_SNAPSHOT_BYTES
                : PipelineValidator.MAX_SNAPSHOT_BYTES;
        if (snapshotJson != null
                && snapshotJson.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > snapshotLimit) {
            throw new StageRefInvalidException("definition snapshot exceeds its size limit");
        }
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            PipelineRun existing = store.findRunByIdempotency(tenant.value(), definition.id(), idempotencyKey)
                    .orElse(null);
            if (existing != null) {
                if (existing.execution().definitionFormatVersion() == 2
                        && !existing.execution().parametersJson().equals(execution.parametersJson())) {
                    throw new PipelineIdempotencyConflictException(
                            "idempotency key was already used with different parameters");
                }
                return new PipelineStartResult(existing, true);
            }
        }
        if (snapshot.options().formatVersion() == 1) {
            validator.validateSnapshot(tenant, snapshot);
        }
        UUID runId = UUID.randomUUID();
        PipelineRunExecution runExecution = snapshot.options().formatVersion() == 2
                ? execution.withRootRunId(execution.rootRunId() == null ? runId : execution.rootRunId())
                : execution;
        PipelineRun requested = new PipelineRun(
                runId,
                tenant.value(),
                definition.id(),
                snapshot.definitionVersion(),
                snapshotJson,
                1,
                PipelineRunStatus.QUEUED,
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
        PipelineStartResult result;
        try {
            result = unitOfWork.run(() -> {
                PipelineRunCreation creation = store.createRun(definition, requested);
                if (creation.replayed()) {
                    return new PipelineStartResult(creation.run(), true);
                }
                PipelineRun created = creation.run();
                if (admission != null && created.execution().definitionFormatVersion() == 2) {
                    admission.lockAdmission(created.tenantId());
                    if (admission.countWaitingQueueItems(created.tenantId()) >= maxQueueDepth) {
                        throw new PipelineQueueFullException("tenant pipeline queue is full");
                    }
                    admission.createQueueItem(new PipelineQueueItem(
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
                            now));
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
            if (idempotencyKey != null && !idempotencyKey.isBlank()) {
                PipelineRun replayed = store.findRunByIdempotency(tenant.value(), definition.id(), idempotencyKey)
                        .orElse(null);
                if (replayed != null) {
                    if (replayed.execution().definitionFormatVersion() == 2
                            && !replayed.execution().parametersJson().equals(execution.parametersJson())) {
                        throw new PipelineConflictException(
                                "idempotency key was already used with different parameters", null);
                    }
                    return new PipelineStartResult(replayed, true);
                }
            }
            PipelineRun active =
                    store.activeRun(tenant.value(), definition.id()).orElse(null);
            throw new PipelineConflictException(conflict.getMessage(), active == null ? null : active.id());
        }
        return result;
    }

    private PipelineRunExecution freshExecution(
            PipelineRun original, PipelineDefinitionSnapshot snapshot, Instant now) {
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
                com.lightningpom.core.pipeline.PipelineExecutionMode.EXECUTE);
    }

    private PipelineRunExecution executionFor(
            PipelineDefinition definition, Map<String, Object> parameters, int priority, Instant now) {
        return executionFor(definition, parameters, priority, PipelineExecutionMode.EXECUTE, now);
    }

    private PipelineRunExecution executionFor(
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

    public PipelineRun pause(Principal caller, TenantId tenant, UUID runId, String reason, Instant now) {
        RoleBasedAuthorizer.require(caller, RUN_ACTION, tenant);
        PipelineRun run = requireRun(tenant, runId);
        if (run.status() != PipelineRunStatus.RUNNING) {
            throw new PipelineConflictException("only a running pipeline can be paused", null);
        }
        if (reason != null && reason.length() > 512) {
            throw new StageRefInvalidException("pause reason is at most 512 characters");
        }
        String detail = reason == null || reason.isBlank() ? "manual pause" : reason;
        unitOfWork.run(() -> {
            if (!store.pauseRun(tenant.value(), runId, run.fencingToken(), now)) {
                throw new PipelineConflictException("pipeline left its running state", null);
            }
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    PAUSE,
                    AuditTargets.PIPELINE_RUN + runId,
                    AuditDetails.of("runId", runId.toString(), "runNo", run.runNo(), "reason", detail),
                    now));
            return null;
        });
        return requireRun(tenant, runId);
    }

    public PipelineRun resume(Principal caller, TenantId tenant, UUID runId, Instant now) {
        RoleBasedAuthorizer.require(caller, RUN_ACTION, tenant);
        PipelineRun run = requireRun(tenant, runId);
        if (run.status() != PipelineRunStatus.PAUSED) {
            throw new PipelineConflictException("only a paused pipeline can be resumed", null);
        }
        if (store.stages(tenant.value(), runId).stream()
                .anyMatch(stage -> stage.status() == PipelineStageStatus.WAITING_APPROVAL)) {
            throw new PipelineConflictException("an approval barrier cannot be bypassed", null);
        }
        unitOfWork.run(() -> {
            if (!store.resumeRun(tenant.value(), runId, run.fencingToken(), now.plus(queueLease), now)) {
                throw new PipelineConflictException("pipeline left its paused state", null);
            }
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    RESUME,
                    AuditTargets.PIPELINE_RUN + runId,
                    AuditDetails.of("runId", runId.toString(), "runNo", run.runNo()),
                    now));
            return null;
        });
        return requireRun(tenant, runId);
    }

    public PipelineCancelResultView cancel(Principal caller, TenantId tenant, UUID runId, Instant now) {
        RoleBasedAuthorizer.require(caller, CANCEL_ACTION, tenant);
        PipelineRun run = requireRun(tenant, runId);
        if (run.status() == PipelineRunStatus.SUCCEEDED
                || run.status() == PipelineRunStatus.FAILED
                || run.status() == PipelineRunStatus.PARTIAL) {
            throw new PipelineCancelNotAllowedException("run is not cancellable");
        }
        if (run.status() == PipelineRunStatus.CANCELLED || run.status() == PipelineRunStatus.ABNORMAL) {
            return new PipelineCancelResultView(PipelineCancelOutcome.ALREADY_TERMINAL, run.id(), run.status(), null);
        }
        if (run.cancelRequestedAt() != null) {
            return new PipelineCancelResultView(
                    PipelineCancelOutcome.CANCELLING, run.id(), run.status(), run.cancelRequestedAt());
        }
        if (run.status() != PipelineRunStatus.QUEUED
                && run.status() != PipelineRunStatus.RUNNING
                && run.status() != PipelineRunStatus.PAUSED) {
            throw new PipelineCancelNotAllowedException("run is not cancellable");
        }
        unitOfWork.run(() -> {
            if (!store.requestRunCancel(tenant.value(), runId, now.plus(cancelAckTimeout), now)) {
                throw new PipelineConflictException("run already left an active state", null);
            }
            Set<UUID> visited = new HashSet<>();
            visited.add(runId);
            requestCancellationTree(tenant.value(), run, now, visited);
            List<PipelineStageRun> stages = store.stages(tenant.value(), runId);
            PipelineStageRun activeStage = stages.stream()
                    .filter(stage -> stage.status() == PipelineStageStatus.RUNNING)
                    .findFirst()
                    .orElse(null);
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    CANCEL,
                    AuditTargets.PIPELINE_RUN + runId,
                    cancelAuditDetail(run, activeStage),
                    now));
            return null;
        });
        PipelineRun current = requireRun(tenant, runId);
        return new PipelineCancelResultView(
                PipelineCancelOutcome.ACCEPTED, current.id(), current.status(), current.cancelRequestedAt());
    }

    private void requestCancellationTree(UUID tenantId, PipelineRun run, Instant now, Set<UUID> visited) {
        if (run.execution().callDepth() > 8) {
            return;
        }
        for (PipelineStageRun stage : store.stages(tenantId, run.id())) {
            if (stage.status() == PipelineStageStatus.RUNNING
                    && (stage.buildRunId() != null
                            || stage.commandRunId() != null
                            || stage.releaseBatchId() != null
                            || stage.targetKind() == com.lightningpom.core.pipeline.PipelineTargetKind.RUNNER
                            || stage.targetKind() == com.lightningpom.core.pipeline.PipelineTargetKind.CHANNEL)) {
                store.requestStageCancel(tenantId, stage.id(), UUID.randomUUID().toString(), now);
            } else if (stage.status() == PipelineStageStatus.QUEUED
                    || stage.status() == PipelineStageStatus.WAITING_APPROVAL) {
                store.finishStage(
                        tenantId,
                        run.id(),
                        stage.id(),
                        run.fencingToken(),
                        PipelineStageStatus.CANCELLED,
                        null,
                        null,
                        "CANCELLED_BEFORE_START",
                        now);
            }
            if (stage.execution().subRunId() == null
                    || !visited.add(stage.execution().subRunId())) {
                continue;
            }
            PipelineStageSnapshot definition = store.stageSnapshot(tenantId, run.id(), stage.stageKey());
            if (definition == null
                    || definition.kind() != PipelineStageKind.PIPELINE
                    || definition.orchestration().pipeline() == null
                    || !definition.orchestration().pipeline().cancelChildren()) {
                continue;
            }
            PipelineRun child =
                    store.findRun(tenantId, stage.execution().subRunId()).orElse(null);
            if (child != null && child.cancelRequestedAt() == null) {
                store.requestRunCancel(tenantId, child.id(), now.plus(cancelAckTimeout), now);
                requestCancellationTree(tenantId, child, now, visited);
            }
        }
    }

    private static String cancelAuditDetail(PipelineRun run, PipelineStageRun activeStage) {
        return activeStage == null
                ? AuditDetails.of("runId", run.id().toString(), "runNo", run.runNo())
                : AuditDetails.of(
                        "runId", run.id().toString(),
                        "runNo", run.runNo(),
                        "stageRunId", activeStage.id().toString(),
                        "attempt", activeStage.attempt());
    }

    private PipelineDefinition requireDefinition(TenantId tenant, UUID id) {
        return store.findDefinition(tenant.value(), id)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline " + id + " not found"));
    }

    private PipelineRun requireRun(TenantId tenant, UUID id) {
        return store.findRun(tenant.value(), id)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline run " + id + " not found"));
    }
}

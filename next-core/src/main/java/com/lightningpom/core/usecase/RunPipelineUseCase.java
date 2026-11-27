package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.pipeline.PipelineCancelNotAllowedException;
import com.lightningpom.core.pipeline.PipelineCancelOutcome;
import com.lightningpom.core.pipeline.PipelineCancelResultView;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineDefinition;
import com.lightningpom.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.core.pipeline.PipelineDisabledException;
import com.lightningpom.core.pipeline.PipelineJson;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineRunCreation;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageRun;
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
import java.util.List;
import java.util.UUID;

/** Manual trigger, idempotent rerun and the persisted cancellation request. */
public final class RunPipelineUseCase {

    public static final Action ACTION = Action.MANAGE_PIPELINES;
    public static final String RUN = "pipeline.run";
    public static final String CANCEL = "pipeline.cancel";
    public static final String RERUN = "pipeline.rerun";

    private final PipelineStore store;
    private final PipelineValidator validator;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final Duration queueLease;
    private final Duration cancelAckTimeout;
    private final boolean deliveryFailureAffectsRun;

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
    }

    public PipelineStartResult start(
            Principal caller, TenantId tenant, UUID definitionId, String idempotencyKey, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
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
        if (source != PipelineTriggerSource.CRON && source != PipelineTriggerSource.HOOK) {
            throw new IllegalArgumentException("automatic starts require CRON or HOOK");
        }
        PipelineDefinition definition = requireDefinition(tenant, definitionId);
        PipelineDefinitionSnapshot snapshot = PipelineDefinitionSnapshot.of(definition, deliveryFailureAffectsRun);
        return start(
                actor,
                tenant,
                definition,
                snapshot,
                PipelineJson.writeSnapshot(snapshot),
                source,
                null,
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
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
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
            String idempotencyKey,
            Instant now) {
        if (snapshot.options().formatVersion() != 1) {
            throw new PipelineDagDisabledException("v2 pipeline execution is not enabled in this slice");
        }
        if (!definition.enabled()) {
            throw new PipelineDisabledException("pipeline is disabled");
        }
        // The snapshot is what every later tick parses; a definition that cannot fit in a megabyte is refused
        // here, where an operator can still fix it, rather than on the executor's first read of the row.
        if (snapshotJson != null
                && snapshotJson.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                        > PipelineValidator.MAX_SNAPSHOT_BYTES) {
            throw new StageRefInvalidException("definition snapshot exceeds 1 MiB");
        }
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            PipelineRun existing = store.findRunByIdempotency(tenant.value(), definition.id(), idempotencyKey)
                    .orElse(null);
            if (existing != null) {
                return new PipelineStartResult(existing, true);
            }
        }
        validator.validateSnapshot(tenant, snapshot);
        PipelineRun requested = new PipelineRun(
                UUID.randomUUID(),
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
                now.plus(queueLease),
                null,
                0,
                now,
                now);
        PipelineStartResult result;
        try {
            result = unitOfWork.run(() -> {
                PipelineRunCreation creation = store.createRun(definition, requested);
                if (creation.replayed()) {
                    return new PipelineStartResult(creation.run(), true);
                }
                PipelineRun created = creation.run();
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
                    return new PipelineStartResult(replayed, true);
                }
            }
            PipelineRun active =
                    store.activeRun(tenant.value(), definition.id()).orElse(null);
            throw new PipelineConflictException(conflict.getMessage(), active == null ? null : active.id());
        }
        return result;
    }

    public PipelineCancelResultView cancel(Principal caller, TenantId tenant, UUID runId, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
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
            List<PipelineStageRun> stages = store.stages(tenant.value(), runId);
            for (PipelineStageRun stage : stages) {
                if (stage.status() == PipelineStageStatus.RUNNING
                        && (stage.buildRunId() != null
                                || stage.commandRunId() != null
                                || stage.releaseBatchId() != null
                                || stage.targetKind() == com.lightningpom.core.pipeline.PipelineTargetKind.RUNNER
                                || stage.targetKind() == com.lightningpom.core.pipeline.PipelineTargetKind.CHANNEL)) {
                    store.requestStageCancel(
                            tenant.value(), stage.id(), UUID.randomUUID().toString(), now);
                } else if (stage.status() == PipelineStageStatus.QUEUED
                        || stage.status() == PipelineStageStatus.WAITING_APPROVAL) {
                    // A stage created but not started has no process to stop, so it is finished here rather
                    // than left for a dispatcher that only speaks to RUNNING work. Without this branch the
                    // cancellation can never converge: the executor only writes CANCELLED for stages it has
                    // not created yet, and an existing QUEUED row is neither created nor running.
                    store.finishStage(
                            tenant.value(),
                            runId,
                            stage.id(),
                            run.fencingToken(),
                            PipelineStageStatus.CANCELLED,
                            null,
                            null,
                            "CANCELLED_BEFORE_START",
                            now);
                }
            }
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

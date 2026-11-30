package com.lightningpom.controlplane.pipeline;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseRefusedException;
import com.lightningpom.core.build.BuildReleaseStore;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.command.CommandRunStore;
import com.lightningpom.core.pipeline.PipelineCancelResult;
import com.lightningpom.core.pipeline.PipelineChildRunResolver;
import com.lightningpom.core.pipeline.PipelineCrossTenantRunLinkStore;
import com.lightningpom.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.core.pipeline.PipelineNotificationDelivery;
import com.lightningpom.core.pipeline.PipelineNotificationStatus;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineStageConfig;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineStageRun;
import com.lightningpom.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.core.pipeline.PipelineStageStatus;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.CommandAbortRefusedException;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.usecase.CancelBuildReleaseUseCase;
import com.lightningpom.core.usecase.CancelBuildRunUseCase;
import com.lightningpom.core.usecase.RunPipelineUseCase;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Sends correlated stop frames and turns explicit release/notification completion into a clean ACK. */
@Component
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineCancellationDispatcher {

    private final PipelineStore store;
    private final BuildGateway builds;
    private final CommandGateway commands;
    private final BuildReleaseStore releases;
    private final CommandRunStore commandRuns;
    private final BuildRunStore buildRuns;
    private final AgentStore agents;
    private final CancelBuildRunUseCase cancelBuild;
    private final CancelBuildReleaseUseCase cancelRelease;
    private final PipelineExecutionIdentity identity;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private static final Logger LOG = LoggerFactory.getLogger(PipelineCancellationDispatcher.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private PipelineChildRunResolver childRuns;

    @Autowired(required = false)
    void configureCrossTenant(PipelineCrossTenantRunLinkStore crossTenantRuns) {
        this.childRuns = new PipelineChildRunResolver(crossTenantRuns);
    }

    public PipelineCancellationDispatcher(
            PipelineStore store,
            BuildGateway builds,
            CommandGateway commands,
            BuildReleaseStore releases,
            CommandRunStore commandRuns,
            BuildRunStore buildRuns,
            AgentStore agents,
            CancelBuildRunUseCase cancelBuild,
            CancelBuildReleaseUseCase cancelRelease,
            PipelineExecutionIdentity identity,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Clock clock) {
        this.store = store;
        this.builds = builds;
        this.commands = commands;
        this.releases = releases;
        this.commandRuns = commandRuns;
        this.buildRuns = buildRuns;
        this.agents = agents;
        this.cancelBuild = cancelBuild;
        this.cancelRelease = cancelRelease;
        this.identity = identity;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
    }

    public void dispatch(PipelineRun run) {
        if (run.cancelRequestedAt() == null) {
            return;
        }
        TenantId tenant = TenantId.parse(run.tenantId().toString());
        for (PipelineStageRun stage : store.stages(run.tenantId(), run.id())) {
            if ((stage.status() != PipelineStageStatus.RUNNING
                            && stage.status() != PipelineStageStatus.ABNORMAL
                            && stage.status() != PipelineStageStatus.FAILED)
                    || stage.cancelRequestedAt() == null
                    || stage.cancelAckAt() != null) {
                continue;
            }
            dispatchStage(run, stage);
        }
    }

    public void dispatchStage(PipelineRun run, PipelineStageRun stage) {
        if (stage.cancelRequestedAt() == null || stage.cancelAckAt() != null) {
            return;
        }
        TenantId tenant = TenantId.parse(run.tenantId().toString());
        try {
            switch (kind(run, stage)) {
                case BUILD -> cancelBuild(run, stage);
                case SCRIPT -> cancelScript(run, stage, tenant);
                case RELEASE -> cancelRelease(run, stage, tenant);
                case NOTIFY -> cancelNotify(run, stage);
                case APPROVAL -> finish(run, stage, PipelineStageStatus.CANCELLED, null, "CANCELLED_BEFORE_START");
                case PIPELINE -> cancelPipeline(run, stage);
            }
        } catch (RuntimeException e) {
            LOG.warn("pipeline cancellation dispatch failed for stage {}", stage.id(), e);
        }
    }

    /**
     * Sends a stop frame for one stage a runner reported as still running after the platform wrote its run off.
     *
     * <p>{@link #dispatch(PipelineRun)} only speaks for a run that is still active and waiting for an ack; a
     * recovered or timed-out run is terminal in the database, so nothing would ever ask again. The stop token is
     * the one already on the stage when there is one; otherwise a stable per-stage token is used, so two beats
     * before the machine answers carry the same correlation instead of minting a new one each time.
     *
     * @return the token the frame carried, or null when this kind of stage has no process to stop
     */
    public String stopReported(PipelineRun run, PipelineStageRun stage) {
        TenantId tenant = TenantId.parse(run.tenantId().toString());
        String token = stage.cancelAckToken() != null ? stage.cancelAckToken() : "late-" + stage.id();
        try {
            switch (kind(run, stage)) {
                case BUILD -> {
                    if (stage.runnerId() == null || stage.buildRunId() == null) {
                        return null;
                    }
                    builds.cancel(
                            AgentId.parse(stage.runnerId().toString()),
                            stage.buildRunId().toString(),
                            run.id().toString(),
                            stage.id().toString(),
                            stage.attempt(),
                            token,
                            true);
                }
                case SCRIPT -> {
                    if (stage.targetId() == null || stage.commandRunId() == null) {
                        return null;
                    }
                    commands.abort(
                            agents.findById(tenant, new AgentId(stage.targetId()))
                                    .orElseThrow(),
                            commandRuns
                                    .find(tenant, stage.commandRunId())
                                    .orElseThrow()
                                    .commandId(),
                            "pipeline recovery reconciliation",
                            clock.instant(),
                            run.id().toString(),
                            stage.id().toString(),
                            stage.attempt(),
                            token,
                            true);
                }
                default -> {
                    return null;
                }
            }
            return token;
        } catch (CommandAbortRefusedException | AgentUnreachableException _) {
            // The command is not running on that machine any more (or the machine is already gone): the report
            // was stale, and a stop that was already carried out needs no second frame.
            return null;
        }
    }

    private void cancelPipeline(PipelineRun run, PipelineStageRun stage) {
        Optional<PipelineStageSnapshot> definition = definition(run, stage);
        if (definition.isEmpty()) {
            return;
        }
        PipelineSubPipeline call = definition.get().orchestration().pipeline();
        PipelineChildRunResolver.ChildRun childRef = resolveChildRun(run, stage);
        if (call == null || !call.cancelChildren() || childRef == null) {
            finish(run, stage, PipelineStageStatus.CANCELLED, null, "CANCELLED_BEFORE_START");
            return;
        }
        PipelineRun child = store.findRun(childRef.tenantId(), childRef.runId()).orElse(null);
        if (child == null || child.isTerminal()) {
            finish(run, stage, PipelineStageStatus.CANCELLED, null, "CANCELLED_BEFORE_START");
            return;
        }
        if (child.cancelRequestedAt() == null) {
            Instant deadline = run.cancelDeadlineAt() == null
                    ? clock.instant().plus(Duration.ofSeconds(60))
                    : run.cancelDeadlineAt();
            store.requestRunCancel(child.tenantId(), child.id(), deadline, clock.instant());
        }
    }

    private PipelineChildRunResolver.ChildRun resolveChildRun(PipelineRun run, PipelineStageRun stage) {
        if (childRuns != null) {
            return childRuns
                    .resolve(
                            run.tenantId(),
                            run.id(),
                            stage.id(),
                            stage.execution().subRunId())
                    .orElse(null);
        }
        return stage.execution().subRunId() == null
                ? null
                : new PipelineChildRunResolver.ChildRun(
                        run.tenantId(), stage.execution().subRunId(), false, null);
    }

    private void cancelBuild(PipelineRun run, PipelineStageRun stage) {
        PipelineStageConfig config = config(stage);
        TenantId tenant = TenantId.parse(run.tenantId().toString());
        BuildRun build = buildRuns.find(tenant, stage.buildRunId()).orElse(null);
        if (build == null || (!build.isTerminal() && build.cancelRequestedAt() == null)) {
            cancelBuild.cancel(
                    identity.principal(run),
                    tenant,
                    config.buildConfigId(),
                    stage.buildRunId(),
                    clock.instant(),
                    run.id().toString(),
                    stage.id().toString(),
                    stage.attempt(),
                    stage.cancelAckToken());
        } else {
            builds.cancel(
                    AgentId.parse(stage.runnerId().toString()),
                    stage.buildRunId().toString(),
                    run.id().toString(),
                    stage.id().toString(),
                    stage.attempt(),
                    stage.cancelAckToken(),
                    true);
        }
    }

    private void cancelScript(PipelineRun run, PipelineStageRun stage, TenantId tenant) {
        try {
            commands.abort(
                    agents.findById(tenant, new AgentId(stage.targetId())).orElseThrow(),
                    commandRuns.find(tenant, stage.commandRunId()).orElseThrow().commandId(),
                    "pipeline cancellation",
                    clock.instant(),
                    run.id().toString(),
                    stage.id().toString(),
                    stage.attempt(),
                    stage.cancelAckToken(),
                    true);
        } catch (CommandAbortRefusedException _) {
            acknowledge(run, stage, PipelineCancelResult.ALREADY_EXITED, true, false);
        }
    }

    private void cancelRelease(PipelineRun run, PipelineStageRun stage, TenantId tenant) {
        List<UUID> batchIds = store.releaseBatchIds(tenant.value(), stage.id());
        if (batchIds.isEmpty() && stage.releaseBatchId() != null) {
            batchIds = List.of(stage.releaseBatchId());
        }
        List<BuildReleaseBatch> batches = new ArrayList<>();
        for (UUID batchId : batchIds) {
            BuildReleaseBatch batch = releases.findBatch(tenant, batchId).orElse(null);
            if (batch == null) {
                return;
            }
            if (!batch.status().isTerminal()) {
                try {
                    cancelRelease.cancel(identity.principal(run), tenant, batchId, clock.instant());
                } catch (BuildReleaseRefusedException _) {
                    LOG.debug("release {} finished before pipeline cancellation dispatch", batchId);
                }
                batch = releases.findBatch(tenant, batchId).orElse(batch);
            }
            if (!batch.status().isTerminal()) {
                return;
            }
            batches.add(batch);
        }
        if (!batches.isEmpty()) {
            boolean partial = batches.stream().anyMatch(batch -> batch.succeededCount() > 0);
            acknowledge(run, stage, PipelineCancelResult.EXITED, true, partial);
        }
    }

    private void cancelNotify(PipelineRun run, PipelineStageRun stage) {
        PipelineNotificationDelivery delivery = store.notification(run.tenantId(), stage.notificationDeliveryId())
                .orElse(null);
        if (delivery != null
                && delivery.status() == PipelineNotificationStatus.PENDING
                && delivery.sendStartedAt() == null) {
            PipelineNotificationDelivery cancelled = new PipelineNotificationDelivery(
                    delivery.id(),
                    delivery.tenantId(),
                    delivery.stageRunId(),
                    delivery.channelId(),
                    delivery.sendStartedAt(),
                    PipelineNotificationStatus.CANCELLED,
                    delivery.attempts(),
                    null,
                    delivery.lastAttemptAt(),
                    delivery.lastError(),
                    delivery.createdAt(),
                    clock.instant());
            unitOfWork.run(() -> store.updateNotification(cancelled, run.fencingToken()));
        }
        finish(
                run,
                stage,
                PipelineStageStatus.CANCELLED,
                null,
                delivery != null
                                && (delivery.status() == PipelineNotificationStatus.SENT
                                        || delivery.status() == PipelineNotificationStatus.DEAD
                                        || delivery.sendStartedAt() != null)
                        ? "CANCELLED_AFTER_SUBMIT"
                        : "CANCELLED_BEFORE_START");
    }

    private void acknowledge(
            PipelineRun run, PipelineStageRun stage, PipelineCancelResult result, boolean exited, boolean partial) {
        unitOfWork.run(() -> {
            boolean written = store.acknowledgeStageCancel(
                    run.tenantId(),
                    run.id(),
                    stage.id(),
                    stage.attempt(),
                    stage.cancelAckToken(),
                    result,
                    exited,
                    partial,
                    clock.instant());
            boolean late = false;
            if (!written) {
                late = store.recordLateCancelAck(
                        run.tenantId(),
                        run.id(),
                        stage.id(),
                        stage.attempt(),
                        stage.cancelAckToken(),
                        result,
                        clock.instant());
                written = late;
            }
            if (written) {
                audit.append(AuditEvent.of(
                        TenantId.parse(run.tenantId().toString()),
                        run.triggeredBy(),
                        RunPipelineUseCase.CANCEL,
                        AuditTargets.PIPELINE_RUN + run.id(),
                        AuditDetails.of(
                                "runId", run.id().toString(),
                                "runNo", run.runNo(),
                                "stageRunId", stage.id().toString(),
                                "attempt", stage.attempt(),
                                "outcome", result.name(),
                                "result", partial ? "PARTIAL" : "CANCELLED",
                                "late", late),
                        clock.instant()));
            }
            return null;
        });
    }

    private void finish(
            PipelineRun run, PipelineStageRun stage, PipelineStageStatus status, String code, String reason) {
        unitOfWork.run(() -> store.finishStage(
                run.tenantId(), run.id(), stage.id(), run.fencingToken(), status, code, null, reason, clock.instant()));
    }

    private PipelineStageKind kind(PipelineRun run, PipelineStageRun stage) {
        return definition(run, stage).map(PipelineStageSnapshot::kind).orElseGet(() -> inferKind(stage));
    }

    private Optional<PipelineStageSnapshot> definition(PipelineRun run, PipelineStageRun stage) {
        try {
            PipelineDefinitionSnapshot snapshot =
                    mapper.readValue(run.definitionSnapshotJson(), PipelineDefinitionSnapshot.class);
            return snapshot.stages().stream()
                    .filter(definition -> definition.stageKey().equals(stage.stageKey()))
                    .findFirst();
        } catch (RuntimeException _) {
            return Optional.empty();
        }
    }

    private PipelineStageKind inferKind(PipelineStageRun stage) {
        try {
            PipelineStageConfig config = mapper.readValue(stage.configJson(), PipelineStageConfig.class);
            return config.buildConfigId() != null
                    ? PipelineStageKind.BUILD
                    : config.scriptId() != null
                            ? PipelineStageKind.SCRIPT
                            : config.upstreamStageKey() != null ? PipelineStageKind.RELEASE : PipelineStageKind.NOTIFY;
        } catch (RuntimeException e) {
            throw new IllegalStateException("invalid stage config", e);
        }
    }

    private PipelineStageConfig config(PipelineStageRun stage) {
        try {
            return mapper.readValue(stage.configJson(), PipelineStageConfig.class);
        } catch (RuntimeException e) {
            throw new IllegalStateException("invalid stage config", e);
        }
    }
}

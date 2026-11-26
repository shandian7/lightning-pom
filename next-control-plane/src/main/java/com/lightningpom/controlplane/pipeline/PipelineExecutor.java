package com.lightningpom.controlplane.pipeline;

import com.lightningpom.controlplane.config.StartupPhases;
import com.lightningpom.controlplane.session.PipelineProgressEvent;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelConfig;
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildArtifact;
import com.lightningpom.core.build.BuildArtifacts;
import com.lightningpom.core.build.BuildConfig;
import com.lightningpom.core.build.BuildConfigStore;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseStore;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.command.CommandRun;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.command.CommandRunStore;
import com.lightningpom.core.pipeline.PipelineApproval;
import com.lightningpom.core.pipeline.PipelineApprovalStatus;
import com.lightningpom.core.pipeline.PipelineApprovalStore;
import com.lightningpom.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.core.pipeline.PipelineJson;
import com.lightningpom.core.pipeline.PipelineNotificationDelivery;
import com.lightningpom.core.pipeline.PipelineNotificationStatus;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageConfig;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineStageRun;
import com.lightningpom.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.core.pipeline.PipelineStageStatus;
import com.lightningpom.core.pipeline.PipelineStageUpstreamArtifact;
import com.lightningpom.core.pipeline.PipelineState;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.pipeline.PipelineTargetKind;
import com.lightningpom.core.pipeline.PipelineValidator;
import com.lightningpom.core.pipeline.StageRefInvalidException;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.CommandOutputSink;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptStore;
import com.lightningpom.core.usecase.RunScriptUseCase;
import com.lightningpom.core.usecase.StartBuildReleaseUseCase;
import com.lightningpom.core.usecase.StartBuildRunUseCase;
import com.lightningpom.protocol.BuildLogChunk;
import com.lightningpom.protocol.BuildLogStream;
import com.lightningpom.protocol.CommandResult;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Persistent linear state machine: one short advancement per tick, never a thread sleeping for a whole run. */
@Component
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
@Order(StartupPhases.PIPELINE)
public class PipelineExecutor implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(PipelineExecutor.class);
    private static final int NOTIFY_ATTEMPTS = 3;
    private static final Duration RETRY_DELAY = Duration.ofSeconds(30);
    private static final Duration APPROVAL_LEASE_GRACE = Duration.ofSeconds(30);
    private static final int DRIVE_LOCK_COUNT = 256;
    private final Object[] driveLocks =
            IntStream.range(0, DRIVE_LOCK_COUNT).mapToObj(index -> new Object()).toArray();

    private final PipelineStore store;
    private final PipelineApprovalStore approvals;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final String instanceId;
    private final Duration lease;
    private final Duration heartbeat;
    private final ObjectMapper mapper = new ObjectMapper();
    private final PipelineExecutionIdentity identity;
    private final PipelineLogSink logs;
    private final PipelineFiles files;
    private final PipelineMetrics metrics;
    private final PipelineCancellationDispatcher cancellations;
    private final PipelineValidator validator;
    private final BuildConfigStore buildConfigs;
    private final GitRepositoryStore repositories;
    private final ScriptStore scripts;
    private final BuildRunStore buildRuns;
    private final BuildGateway buildGateway;
    private final StartBuildRunUseCase startBuild;
    private final RunScriptUseCase startScript;
    private final CommandRunStore commandRuns;
    private final StartBuildReleaseUseCase startRelease;
    private final BuildReleaseStore releases;
    private final AlertChannelStore channels;
    private final AlertChannelCipher channelCipher;
    private final AlertChannelSender channelSender;
    private final AuditRecorder audit;

    public PipelineExecutor(
            PipelineStore store,
            PipelineApprovalStore approvals,
            UnitOfWork unitOfWork,
            Clock clock,
            @Value("${lightningpom.pipeline.instance-id:${random.uuid}}") String instanceId,
            @Value("${lightningpom.pipeline.lease-seconds:90}") Duration lease,
            @Value("${lightningpom.pipeline.heartbeat-seconds:15}") Duration heartbeat,
            PipelineExecutionIdentity identity,
            PipelineLogSink logs,
            PipelineFiles files,
            PipelineMetrics metrics,
            PipelineCancellationDispatcher cancellations,
            PipelineValidator validator,
            BuildConfigStore buildConfigs,
            GitRepositoryStore repositories,
            ScriptStore scripts,
            BuildRunStore buildRuns,
            BuildGateway buildGateway,
            StartBuildRunUseCase startBuild,
            RunScriptUseCase startScript,
            CommandRunStore commandRuns,
            StartBuildReleaseUseCase startRelease,
            BuildReleaseStore releases,
            AlertChannelStore channels,
            AlertChannelCipher channelCipher,
            AlertChannelSender channelSender,
            AuditRecorder audit) {
        this.store = store;
        this.approvals = approvals;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.instanceId = instanceId;
        this.lease = lease == null || lease.isNegative() || lease.isZero() ? Duration.ofSeconds(90) : lease;
        this.heartbeat =
                heartbeat == null || heartbeat.isNegative() || heartbeat.isZero() ? Duration.ofSeconds(15) : heartbeat;
        this.identity = identity;
        this.logs = logs;
        this.files = files;
        this.metrics = metrics;
        this.cancellations = cancellations;
        this.validator = validator;
        this.buildConfigs = buildConfigs;
        this.repositories = repositories;
        this.scripts = scripts;
        this.buildRuns = buildRuns;
        this.buildGateway = buildGateway;
        this.startBuild = startBuild;
        this.startScript = startScript;
        this.commandRuns = commandRuns;
        this.startRelease = startRelease;
        this.releases = releases;
        this.channels = channels;
        this.channelCipher = channelCipher;
        this.channelSender = channelSender;
        this.audit = audit;
    }

    @Override
    public void run(ApplicationArguments args) {
        drive();
    }

    @Scheduled(fixedDelayString = "${lightningpom.pipeline.poll-interval:1s}")
    public void drive() {
        sweep();
    }

    /** Execution results arrive as events; the scheduled sweep remains the lost-event and startup fallback. */
    @EventListener(PipelineProgressEvent.class)
    public void advanceOnExecutionResult(PipelineProgressEvent event) {
        LOG.debug("pipeline execution result {}", event.source());
        sweep();
    }

    private void sweep() {
        Instant now = clock.instant();
        retryNotifications(now);
        long cursor = 0;
        UUID cursorId = null;
        while (true) {
            List<PipelineRun> page = store.activeRuns(cursor, cursorId, 200);
            if (page.isEmpty()) {
                break;
            }
            for (PipelineRun candidate : page) {
                try {
                    driveRun(candidate);
                } catch (RuntimeException e) {
                    LOG.error("pipeline advancement failed for run {}", candidate.id(), e);
                }
            }
            if (page.size() < 200) {
                break;
            }
            PipelineRun last = page.getLast();
            cursor = last.createdAt().toEpochMilli();
            cursorId = last.id();
        }
    }

    private void driveRun(PipelineRun run) {
        if (run == null) {
            return;
        }
        synchronized (driveLocks[Math.floorMod(run.id().hashCode(), DRIVE_LOCK_COUNT)]) {
            driveRunLocked(run);
        }
    }

    private void driveRunLocked(PipelineRun run) {
        run = store.findRun(run.tenantId(), run.id()).orElse(run);
        Instant now = clock.instant();
        if (run.status() == PipelineRunStatus.QUEUED) {
            if (run.leaseExpiresAt() != null && now.isAfter(run.leaseExpiresAt())) {
                return;
            }
            if (!store.claimRun(run.tenantId(), run.id(), run.fencingToken(), instanceId, now.plus(lease), now)) {
                return;
            }
            metrics.queueWaited(Duration.between(run.createdAt(), now));
            run = store.findRun(run.tenantId(), run.id()).orElseThrow();
        }
        if (run.status() != PipelineRunStatus.RUNNING
                && !(run.status() == PipelineRunStatus.PAUSED && run.cancelRequestedAt() != null)) {
            return;
        }
        if (!store.heartbeatRun(run.tenantId(), run.id(), run.fencingToken(), instanceId, now.plus(lease), now)) {
            return;
        }
        if (run.cancelRequestedAt() != null) {
            convergeCancel(run);
            return;
        }

        PipelineDefinitionSnapshot snapshot;
        try {
            snapshot = mapper.readValue(run.definitionSnapshotJson(), PipelineDefinitionSnapshot.class);
        } catch (RuntimeException e) {
            // The row is the record of what the run was; if it cannot be read there is nothing to execute, and
            // the operator needs the parser's reason in the log because the row only keeps the code.
            LOG.warn("pipeline run {} carries an unreadable definition snapshot", run.id(), e);
            finishRun(run, PipelineRunStatus.ABNORMAL, "SNAPSHOT_INVALID", "definition snapshot cannot be read");
            return;
        }
        List<PipelineStageSnapshot> stages = snapshot.stages().stream()
                .sorted(Comparator.comparingInt(PipelineStageSnapshot::positionIndex))
                .toList();
        List<PipelineStageRun> stageRuns = store.stages(run.tenantId(), run.id());
        Map<String, PipelineStageRun> byKey = new LinkedHashMap<>();
        for (PipelineStageRun stage : stageRuns) {
            if (stage.targetKey().isEmpty()) {
                byKey.put(stage.stageKey(), stage);
            }
        }
        for (int index = 0; index < stages.size(); ) {
            PipelineStageSnapshot first = stages.get(index);
            int groupEnd = index + 1;
            if (first.parallelGroup() != null && !first.parallelGroup().isBlank()) {
                while (groupEnd < stages.size()
                        && first.parallelGroup().equals(stages.get(groupEnd).parallelGroup())) {
                    groupEnd++;
                }
            }
            boolean pending = false;
            for (int position = index; position < groupEnd; position++) {
                PipelineStageSnapshot definition = stages.get(position);
                PipelineStageRun stage = byKey.get(definition.stageKey());
                if (stage != null && stage.isTerminal()) {
                    continue;
                }
                if (isScriptFanout(definition)) {
                    driveScriptFanout(run, definition, stageRuns);
                    return;
                }
                pending = true;
                if (stage == null) {
                    createAndStart(run, snapshot, definition, stageRuns);
                    return;
                }
                if (stage.status() == PipelineStageStatus.QUEUED) {
                    if (!store.startStage(
                            run.tenantId(),
                            stage.id(),
                            run.fencingToken(),
                            now,
                            now.plusSeconds(definition.timeoutSeconds()))) {
                        return;
                    }
                } else if (stage.status() == PipelineStageStatus.RUNNING) {
                    observe(run, definition, stage);
                }
            }
            if (pending) {
                return;
            }
            index = groupEnd;
        }
        finishRunSummary(run, snapshot, stageRuns);
    }

    private CommandOutputSink scriptOutputSink(PipelineRun run, PipelineStageRun stage) {
        return new CommandOutputSink() {
            @Override
            public void accept(com.lightningpom.protocol.CommandOutput output) {
                logs.write(
                        run,
                        stage,
                        output.stream() == com.lightningpom.protocol.CommandOutputStream.STDOUT
                                ? BuildLogStream.STDOUT
                                : BuildLogStream.STDERR,
                        output.text());
            }

            @Override
            public void completed(CommandResult result) {
                if (result.outputTruncated() || result.outputStreamIncomplete()) {
                    logs.write(run, stage, BuildLogStream.STDERR, "command output truncated or incomplete\n");
                    store.markLogTruncated(run.tenantId(), stage.id(), run.fencingToken(), clock.instant());
                }
            }
        };
    }

    private boolean isScriptFanout(PipelineStageSnapshot definition) {
        return definition.kind() == PipelineStageKind.SCRIPT
                && definition.config().agentId() == null
                && !definition.config().agentIds().isEmpty();
    }

    private void driveScriptFanout(PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
        List<PipelineStageRun> current = new ArrayList<>(store.stages(run.tenantId(), run.id()));
        PipelineStageRun parent = current.stream()
                .filter(stage -> stage.stageKey().equals(definition.stageKey())
                        && stage.targetKey().isEmpty())
                .findFirst()
                .orElse(null);
        if (parent == null) {
            createScriptFanout(run, definition, current);
            return;
        }
        List<PipelineStageRun> children = current.stream()
                .filter(stage -> stage.stageKey().equals(definition.stageKey())
                        && !stage.targetKey().isEmpty())
                .toList();
        for (UUID agentId : definition.config().agentIds()) {
            String targetKey = agentId.toString();
            if (children.stream().anyMatch(child -> child.targetKey().equals(targetKey))) {
                continue;
            }
            PipelineStageSnapshot childDefinition = scriptFanoutDefinition(definition, agentId);
            PipelineStageRun child = stage(
                    run,
                    childDefinition,
                    fanoutResolvedJson(childDefinition),
                    PipelineTargetKind.AGENT,
                    agentId,
                    targetKey);
            unitOfWork.run(() -> {
                store.createStage(child, run.fencingToken());
                if (!store.startStage(
                        run.tenantId(),
                        child.id(),
                        run.fencingToken(),
                        clock.instant(),
                        clock.instant().plusSeconds(definition.timeoutSeconds()))) {
                    throw new IllegalStateException("fan-out child could not start under the current lease");
                }
            });
            children.add(child);
        }
        for (PipelineStageRun child : children) {
            if (child.status() == PipelineStageStatus.QUEUED) {
                store.startStage(
                        run.tenantId(),
                        child.id(),
                        run.fencingToken(),
                        clock.instant(),
                        clock.instant().plusSeconds(definition.timeoutSeconds()));
            }
        }
        for (PipelineStageRun child : children) {
            if (child.status() == PipelineStageStatus.RUNNING) {
                observe(run, scriptFanoutDefinition(definition, child.targetId()), child);
            }
        }
        if (children.stream().allMatch(PipelineStageRun::isTerminal)) {
            finishStage(run, definition, parent, fanoutStatus(children), fanoutError(children), null, null);
        }
    }

    private void createScriptFanout(
            PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
        PipelineStageRun parent = stage(run, definition, fanoutResolvedJson(definition), null, null, "");
        List<PipelineStageRun> children = definition.config().agentIds().stream()
                .map(agentId -> {
                    PipelineStageSnapshot childDefinition = scriptFanoutDefinition(definition, agentId);
                    return stage(
                            run,
                            childDefinition,
                            fanoutResolvedJson(childDefinition),
                            PipelineTargetKind.AGENT,
                            agentId,
                            agentId.toString());
                })
                .toList();
        Instant now = clock.instant();
        unitOfWork.run(() -> {
            store.createStage(parent, run.fencingToken());
            store.startStage(
                    run.tenantId(), parent.id(), run.fencingToken(), now, now.plusSeconds(definition.timeoutSeconds()));
            for (PipelineStageRun child : children) {
                store.createStage(child, run.fencingToken());
                store.startStage(
                        run.tenantId(),
                        child.id(),
                        run.fencingToken(),
                        now,
                        now.plusSeconds(definition.timeoutSeconds()));
            }
        });
        for (PipelineStageRun child : children) {
            execute(
                    run,
                    scriptFanoutDefinition(definition, child.targetId()),
                    child,
                    new Resolved(
                            child.resolvedConfigJson(),
                            child.targetKind(),
                            child.targetId(),
                            null,
                            null,
                            null,
                            List.of()),
                    false);
        }
    }

    private PipelineStageSnapshot scriptFanoutDefinition(PipelineStageSnapshot definition, UUID agentId) {
        PipelineStageConfig config = PipelineStageConfig.script(
                definition.config().scriptId(),
                agentId,
                definition.config().variables(),
                definition.config().secretRefs(),
                definition.config().environment());
        return new PipelineStageSnapshot(
                definition.stageKey(),
                definition.kind(),
                definition.positionIndex(),
                definition.configVersion(),
                config,
                definition.failurePolicy(),
                definition.runIf(),
                definition.timeoutSeconds(),
                definition.enabled(),
                definition.parallelGroup());
    }

    private String fanoutResolvedJson(PipelineStageSnapshot definition) {
        Map<String, Object> resolved = new LinkedHashMap<>();
        resolved.put("scriptId", definition.config().scriptId().toString());
        resolved.put(
                "agentId",
                definition.config().agentId() == null
                        ? null
                        : definition.config().agentId().toString());
        resolved.put(
                "agentIds",
                definition.config().agentIds().stream().map(UUID::toString).toList());
        resolved.put("timeoutSeconds", definition.timeoutSeconds());
        resolved.put(
                "environmentKeys",
                definition.config().environment().keySet().stream().sorted().toList());
        resolved.put("secretRefs", definition.config().secretRefs());
        return writeJson(resolved);
    }

    private PipelineStageStatus fanoutStatus(List<PipelineStageRun> children) {
        if (children.stream().anyMatch(child -> child.status() == PipelineStageStatus.ABNORMAL)) {
            return PipelineStageStatus.ABNORMAL;
        }
        if (children.stream().anyMatch(child -> child.status() == PipelineStageStatus.FAILED)) {
            return PipelineStageStatus.FAILED;
        }
        if (children.stream().allMatch(child -> child.status() == PipelineStageStatus.CANCELLED)) {
            return PipelineStageStatus.CANCELLED;
        }
        if (children.stream()
                .allMatch(child -> child.status() == PipelineStageStatus.SUCCEEDED
                        || child.status() == PipelineStageStatus.SKIPPED)) {
            return PipelineStageStatus.SUCCEEDED;
        }
        return PipelineStageStatus.RUNNING;
    }

    private String fanoutError(List<PipelineStageRun> children) {
        if (children.stream().anyMatch(child -> child.status() == PipelineStageStatus.ABNORMAL)) {
            return "SCRIPT_FANOUT_ABNORMAL";
        }
        return children.stream().anyMatch(child -> child.status() == PipelineStageStatus.FAILED)
                ? "SCRIPT_FANOUT_FAILED"
                : null;
    }

    private void createAndStart(
            PipelineRun run,
            PipelineDefinitionSnapshot snapshot,
            PipelineStageSnapshot definition,
            List<PipelineStageRun> existing) {
        Instant now = clock.instant();
        boolean failureLike = PipelineState.failureLike(existing);
        List<PipelineStageRun> blocking = existing;
        if (definition.parallelGroup() != null && !definition.parallelGroup().isBlank()) {
            blocking = existing.stream()
                    .filter(stage -> snapshot.stages().stream()
                            .noneMatch(peer -> peer.stageKey().equals(stage.stageKey())
                                    && definition.parallelGroup().equals(peer.parallelGroup())))
                    .toList();
        }
        boolean stoppedByFailure = PipelineState.stoppedByFailure(snapshot.stages(), blocking);
        if (!PipelineState.eligible(definition, failureLike, stoppedByFailure, false)) {
            PipelineStageRun skipped = stage(run, definition, "{}", null, null);
            unitOfWork.run(() -> {
                store.createStage(skipped, run.fencingToken());
                store.finishStage(
                        run.tenantId(),
                        run.id(),
                        skipped.id(),
                        run.fencingToken(),
                        PipelineStageStatus.SKIPPED,
                        null,
                        null,
                        failureLike ? "PREVIOUS_FAILED" : "RUN_IF_NOT_MET",
                        now);
            });
            driveRun(run);
            return;
        }
        Map<String, PipelineStageSnapshot> prior = new LinkedHashMap<>();
        for (PipelineStageSnapshot candidate : snapshot.stages()) {
            if (candidate.positionIndex() < definition.positionIndex()) {
                prior.put(candidate.stageKey(), candidate);
            }
        }
        TenantId tenant = TenantId.parse(run.tenantId().toString());
        try {
            validator.validateRuntimeReferences(tenant, definition, prior);
        } catch (StageRefInvalidException e) {
            failStageCreation(run, definition, "REFERENCE_GONE", e);
            return;
        }
        Resolved resolved;
        try {
            resolved = resolve(run, definition, existing);
        } catch (UpstreamNotBuiltException | IllegalStateException | StageRefInvalidException e) {
            String code = e instanceof UpstreamNotBuiltException
                    ? "UPSTREAM_NOT_BUILT"
                    : e instanceof StageRefInvalidException ? "STAGE_CONFIG_INVALID" : "REFERENCE_GONE";
            failStageCreation(run, definition, code, e);
            return;
        }
        PipelineStageRun created = stage(run, definition, resolved.json(), resolved.targetKind(), resolved.targetId());
        unitOfWork.run(() -> {
            store.createStage(created, run.fencingToken());
            if (!store.startStage(
                    run.tenantId(),
                    created.id(),
                    run.fencingToken(),
                    now,
                    now.plusSeconds(definition.timeoutSeconds()))) {
                throw new IllegalStateException("stage could not be started under the current lease");
            }
        });
        execute(run, definition, created, resolved);
    }

    private void failStageCreation(
            PipelineRun run, PipelineStageSnapshot definition, String code, RuntimeException failure) {
        Instant now = clock.instant();
        PipelineStageRun failed = stage(run, definition, "{}", null, null);
        unitOfWork.run(() -> {
            store.createStage(failed, run.fencingToken());
            store.finishStage(
                    run.tenantId(),
                    run.id(),
                    failed.id(),
                    run.fencingToken(),
                    PipelineStageStatus.FAILED,
                    code,
                    bounded(failure.getMessage()),
                    null,
                    now);
        });
        driveRun(run);
    }

    private void execute(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage, Resolved resolved) {
        execute(run, definition, stage, resolved, true);
    }

    private void execute(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun stage,
            Resolved resolved,
            boolean advance) {
        TenantId tenant = TenantId.parse(run.tenantId().toString());
        try {
            switch (definition.kind()) {
                case BUILD -> {
                    BuildRun build = identity.run(
                            run,
                            () -> startBuild.start(
                                    identity.principal(run),
                                    tenant,
                                    definition.config().buildConfigId(),
                                    null,
                                    clock.instant()));
                    link(
                            run,
                            stage,
                            build.id(),
                            null,
                            null,
                            null,
                            null,
                            build.runnerId().value(),
                            null);
                }
                case SCRIPT -> {
                    RunScriptUseCase.AsyncScriptRun script = identity.run(
                            run,
                            () -> startScript.startTracked(
                                    identity.principal(run),
                                    definition.config().scriptId(),
                                    new AgentId(definition.config().agentId()),
                                    definition.config().variables(),
                                    definition.config().secretRefs(),
                                    (long) definition.timeoutSeconds() * 1000,
                                    definition.config().environment(),
                                    clock.instant(),
                                    this::drive,
                                    scriptOutputSink(run, stage)));
                    link(
                            run,
                            stage,
                            null,
                            null,
                            script.scriptRunId(),
                            script.commandRun().id(),
                            null,
                            null,
                            null);
                }
                case RELEASE -> {
                    List<UUID> batchIds = new ArrayList<>();
                    for (ReleaseSource source : resolved.releaseSources()) {
                        List<StartBuildReleaseUseCase.Target> targets = definition.config().targets().stream()
                                .filter(target -> target.upstreamStageKey() == null
                                        ? resolved.releaseSources().size() == 1
                                        : source.upstreamStageKey().equals(target.upstreamStageKey()))
                                .map(target -> new StartBuildReleaseUseCase.Target(
                                        target.agentId(), target.rootId(), target.path(), target.replaceExisting()))
                                .toList();
                        if (targets.isEmpty()) {
                            throw new StageRefInvalidException("each release upstream needs at least one target");
                        }
                        BuildReleaseBatch batch = identity.run(
                                run,
                                () -> startRelease.start(
                                        identity.principal(run),
                                        tenant,
                                        source.configId(),
                                        source.buildRunId(),
                                        new StartBuildReleaseUseCase.Request(
                                                targets,
                                                definition.config().preScriptId(),
                                                definition.config().postScriptId()),
                                        clock.instant()));
                        batchIds.add(batch.id());
                    }
                    link(run, stage, null, batchIds.getFirst(), null, null, null, null, resolved.upstreamStageRunId());
                    unitOfWork.run(() -> {
                        store.setReleaseBatchIds(
                                run.tenantId(), stage.id(), run.fencingToken(), batchIds, clock.instant());
                        for (ReleaseSource source : resolved.releaseSources()) {
                            store.createUpstreamArtifact(
                                    new PipelineStageUpstreamArtifact(
                                            UUID.randomUUID(),
                                            run.tenantId(),
                                            run.id(),
                                            stage.id(),
                                            source.upstreamStageRunId(),
                                            source.artifacts().getFirst().id(),
                                            clock.instant()),
                                    run.fencingToken());
                        }
                    });
                }
                case NOTIFY -> {
                    PipelineNotificationDelivery delivery = new PipelineNotificationDelivery(
                            UUID.randomUUID(),
                            run.tenantId(),
                            stage.id(),
                            definition.config().channelId(),
                            null,
                            PipelineNotificationStatus.PENDING,
                            0,
                            clock.instant(),
                            null,
                            null,
                            clock.instant(),
                            clock.instant());
                    unitOfWork.run(() -> {
                        store.createNotification(delivery, run.fencingToken());
                        store.linkStage(
                                run.tenantId(),
                                stage.id(),
                                run.fencingToken(),
                                null,
                                null,
                                null,
                                null,
                                delivery.id(),
                                null,
                                null,
                                clock.instant());
                    });
                    Instant claimUntil = clock.instant().plus(RETRY_DELAY);
                    if (store.claimNotification(
                            run.tenantId(), delivery.id(), delivery.nextAttemptAt(), claimUntil, run.fencingToken())) {
                        attemptNotification(
                                run,
                                store.findStage(run.tenantId(), stage.id()).orElseThrow(),
                                claimUntil,
                                delivery.attempts());
                    }
                }
                case APPROVAL -> {
                    Instant now = clock.instant();
                    Instant deadline = now.plusSeconds(definition.config().approvalTimeoutSeconds());
                    PipelineApproval approval = new PipelineApproval(
                            UUID.randomUUID(),
                            run.tenantId(),
                            stage.id(),
                            PipelineApprovalStatus.PENDING,
                            now,
                            deadline,
                            definition.config().approverIds(),
                            null,
                            null,
                            null);
                    unitOfWork.run(() -> {
                        approvals.create(approval, run.fencingToken());
                        if (!store.pauseForApproval(
                                run.tenantId(),
                                run.id(),
                                stage.id(),
                                run.fencingToken(),
                                deadline,
                                deadline.plus(APPROVAL_LEASE_GRACE),
                                now)) {
                            throw new IllegalStateException("approval stage could not pause under the current lease");
                        }
                    });
                    logs.write(
                            run,
                            stage,
                            BuildLogStream.STDOUT,
                            "waiting for approvers deadline=" + deadline.toEpochMilli());
                }
            }
        } catch (RuntimeException e) {
            finishStage(
                    run,
                    definition,
                    stage,
                    PipelineStageStatus.FAILED,
                    "STAGE_SUBMIT_FAILED",
                    bounded(e.getMessage()),
                    null);
        }
        if (advance) {
            driveRun(run);
        }
    }

    private void observe(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
        TenantId tenant = TenantId.parse(run.tenantId().toString());
        switch (definition.kind()) {
            case BUILD -> observeBuild(run, definition, stage);
            case SCRIPT -> observeScript(run, definition, stage, tenant);
            case RELEASE -> observeRelease(run, definition, stage, tenant);
            case NOTIFY -> observeNotification(run, definition, stage);
            case APPROVAL -> {
                if (approvals.find(run.tenantId(), stage.id()).isEmpty()) {
                    execute(run, definition, stage, resolve(run, definition, store.stages(run.tenantId(), run.id())));
                }
            }
        }
    }

    private void observeBuild(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
        if (stage.buildRunId() == null) {
            return;
        }
        for (BuildLogChunk chunk : buildGateway.chunks(stage.buildRunId().toString(), stage.buildLogCursor(), 200)) {
            if (chunk.sequence() <= stage.buildLogCursor()) {
                continue;
            }
            logs.write(run, stage, chunk.stream(), chunk.text());
            store.updateBuildLogCursor(
                    run.tenantId(), stage.id(), run.fencingToken(), chunk.sequence(), clock.instant());
            stage = withBuildCursor(stage, chunk.sequence());
        }
        BuildRun build = buildRuns
                .find(TenantId.parse(run.tenantId().toString()), stage.buildRunId())
                .orElse(null);
        if (build == null || !build.isTerminal()) {
            return;
        }
        if (build.status() == BuildRunStatus.UP_TO_DATE) {
            finishStage(run, definition, stage, PipelineStageStatus.SKIPPED, null, null, "UP_TO_DATE");
        } else if (build.status() == BuildRunStatus.CANCELLED) {
            if (run.cancelRequestedAt() == null) {
                finishStage(
                        run, definition, stage, PipelineStageStatus.CANCELLED, null, null, "CANCELLED_BEFORE_START");
            }
        } else if (build.status() == BuildRunStatus.FAILED) {
            finishStage(run, definition, stage, PipelineStageStatus.FAILED, build.failureReason(), null, null);
        } else {
            try {
                indexArtifact(run, stage, build);
                finishStage(run, definition, stage, PipelineStageStatus.SUCCEEDED, null, null, null);
            } catch (RuntimeException | IOException e) {
                finishStage(
                        run,
                        definition,
                        stage,
                        PipelineStageStatus.FAILED,
                        "ARTIFACT_UNAVAILABLE",
                        bounded(e.getMessage()),
                        null);
            }
        }
    }

    private void observeScript(
            PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage, TenantId tenant) {
        if (stage.commandRunId() == null) {
            return;
        }
        CommandRun command = commandRuns.find(tenant, stage.commandRunId()).orElse(null);
        if (command == null || !command.status().isTerminal()) {
            return;
        }
        logs.write(
                run,
                stage,
                BuildLogStream.STDOUT,
                "command=" + command.commandId()
                        + " stdoutBytes=" + command.stdoutBytes() + " stderrBytes=" + command.stderrBytes()
                        + " exit=" + command.exitCode() + " status=" + command.status() + "\n");
        if (command.status() == CommandRunStatus.SUCCEEDED) {
            finishStage(run, definition, stage, PipelineStageStatus.SUCCEEDED, null, null, null);
        } else if (command.status() == CommandRunStatus.ABORTED) {
            if (run.cancelRequestedAt() == null) {
                finishStage(
                        run, definition, stage, PipelineStageStatus.CANCELLED, null, null, "CANCELLED_BEFORE_START");
            }
        } else {
            finishStage(
                    run,
                    definition,
                    stage,
                    PipelineStageStatus.FAILED,
                    command.status() == CommandRunStatus.TIMED_OUT ? "TIMEOUT" : command.failureReason(),
                    null,
                    null);
        }
    }

    private void observeRelease(
            PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage, TenantId tenant) {
        List<UUID> batchIds = store.releaseBatchIds(run.tenantId(), stage.id());
        if (batchIds.isEmpty() && stage.releaseBatchId() != null) {
            batchIds = List.of(stage.releaseBatchId());
        }
        if (batchIds.isEmpty()) {
            return;
        }
        List<BuildReleaseBatch> batches = new ArrayList<>();
        for (UUID batchId : batchIds) {
            BuildReleaseBatch batch = releases.findBatch(tenant, batchId).orElse(null);
            if (batch == null || !batch.status().isTerminal()) {
                return;
            }
            batches.add(batch);
        }
        PipelineStageStatus status;
        String failureReason = null;
        String failureDetail = null;
        if (batches.stream().anyMatch(batch -> batch.status() == BuildReleaseBatchStatus.FAILED)) {
            status = PipelineStageStatus.FAILED;
            BuildReleaseBatch failed = batches.stream()
                    .filter(batch -> batch.status() == BuildReleaseBatchStatus.FAILED)
                    .findFirst()
                    .orElseThrow();
            failureReason = failed.failureReason();
            failureDetail = failed.failureDetail();
        } else if (batches.stream().anyMatch(batch -> batch.status() == BuildReleaseBatchStatus.PARTIAL)) {
            status = PipelineStageStatus.PARTIAL;
        } else if (batches.stream().allMatch(batch -> batch.status() == BuildReleaseBatchStatus.CANCELLED)) {
            status = PipelineStageStatus.CANCELLED;
        } else if (batches.stream().anyMatch(batch -> batch.status() == BuildReleaseBatchStatus.CANCELLED)) {
            status = PipelineStageStatus.CANCELLED;
        } else {
            status = PipelineStageStatus.SUCCEEDED;
        }
        for (BuildReleaseBatch batch : batches) {
            logs.write(
                    run,
                    stage,
                    BuildLogStream.STDOUT,
                    "release=" + batch.id() + " status=" + batch.status() + " succeeded=" + batch.succeededCount()
                            + " failed=" + batch.failedCount() + "\n");
        }
        finishStage(run, definition, stage, status, failureReason, failureDetail, null);
    }

    private void observeNotification(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
        PipelineNotificationDelivery delivery = store.notification(run.tenantId(), stage.notificationDeliveryId())
                .orElse(null);
        if (delivery == null) {
            return;
        }
        if (delivery.status() == PipelineNotificationStatus.SENT) {
            finishStage(run, definition, stage, PipelineStageStatus.SUCCEEDED, null, null, null);
        } else if (delivery.status() == PipelineNotificationStatus.DEAD) {
            finishStage(run, definition, stage, PipelineStageStatus.SUCCEEDED, null, null, "NOTIFY_DELIVERY_DEAD");
        } else if (delivery.status() == PipelineNotificationStatus.CANCELLED) {
            finishStage(run, definition, stage, PipelineStageStatus.CANCELLED, null, null, "CANCELLED_BEFORE_START");
        }
    }

    private void retryNotifications(Instant now) {
        for (PipelineNotificationDelivery delivery : store.dueNotifications(now, 100)) {
            PipelineStageRun stage =
                    store.findStage(delivery.tenantId(), delivery.stageRunId()).orElse(null);
            PipelineRun run = stage == null
                    ? null
                    : store.findRun(delivery.tenantId(), stage.runId()).orElse(null);
            if (run == null || stage == null) {
                continue;
            }
            if (run.cancelRequestedAt() != null) {
                cancellations.dispatch(run);
                continue;
            }
            // The due list is read by every instance; the claim is what makes the send single. A lost claim is
            // not an error: the winner is doing the same work on the same row.
            Instant claimUntil = now.plus(RETRY_DELAY);
            if (!store.claimNotification(
                    delivery.tenantId(), delivery.id(), delivery.nextAttemptAt(), claimUntil, run.fencingToken())) {
                continue;
            }
            PipelineStageSnapshot definition = definition(run, stage);
            if (definition != null) {
                attemptNotification(run, stage, claimUntil, delivery.attempts());
            }
        }
    }

    private void attemptNotification(
            PipelineRun run, PipelineStageRun stage, Instant claimUntil, int expectedAttempts) {
        PipelineStageSnapshot definition = definition(run, stage);
        if (definition == null) {
            return;
        }
        PipelineNotificationDelivery delivery = store.notification(run.tenantId(), stage.notificationDeliveryId())
                .orElse(null);
        if (delivery == null
                || delivery.status() != PipelineNotificationStatus.PENDING
                || delivery.sendStartedAt() != null
                || delivery.nextAttemptAt() == null
                || !delivery.nextAttemptAt().equals(claimUntil)
                || delivery.attempts() != expectedAttempts) {
            return;
        }
        AlertChannel channel = channels.find(
                        TenantId.parse(run.tenantId().toString()),
                        definition.config().channelId())
                .orElse(null);
        if (channel == null || !channel.enabled()) {
            dead(run, stage, delivery, "NOTIFY_SUBMIT_FAILED", claimUntil, expectedAttempts);
            finishStage(run, definition, stage, PipelineStageStatus.FAILED, "NOTIFY_SUBMIT_FAILED", null, null);
            return;
        }
        AlertChannelConfig channelConfig;
        String body;
        try {
            channelConfig = channelCipher.open(channel.config());
            body = notificationBody(run, definition);
        } catch (RuntimeException e) {
            dead(run, stage, delivery, bounded(e.getMessage()), claimUntil, expectedAttempts);
            finishStage(run, definition, stage, PipelineStageStatus.FAILED, "NOTIFY_SUBMIT_FAILED", null, null);
            return;
        }
        int attempts = delivery.attempts() + 1;
        Instant startedAt = clock.instant();
        if (!store.markNotificationSendStarted(
                run.tenantId(), delivery.id(), claimUntil, expectedAttempts, startedAt, run.fencingToken())) {
            return;
        }
        try {
            AlertChannelSender.Delivery result = channelSender.send(
                    channel, channelConfig, "[LightningPom] Pipeline " + run.runNo(), body, startedAt);
            PipelineNotificationStatus status =
                    result.sent() ? PipelineNotificationStatus.SENT : PipelineNotificationStatus.DEAD;
            PipelineNotificationDelivery updated = new PipelineNotificationDelivery(
                    delivery.id(),
                    delivery.tenantId(),
                    delivery.stageRunId(),
                    delivery.channelId(),
                    startedAt,
                    status,
                    attempts,
                    null,
                    clock.instant(),
                    result.detail(),
                    delivery.createdAt(),
                    clock.instant());
            boolean written = unitOfWork.run(() -> store.updateNotification(
                            updated, run.fencingToken(), claimUntil, expectedAttempts)
                    || store.updateNotificationAfterCancel(updated, run.fencingToken(), claimUntil, expectedAttempts));
            if (!written) {
                return;
            }
            PipelineRun current = store.findRun(run.tenantId(), run.id()).orElse(null);
            if (current != null && !current.isTerminal()) {
                logs.write(
                        run,
                        stage,
                        BuildLogStream.STDOUT,
                        "notification=" + status + " attempt=" + attempts + " detail=" + result.detail() + "\n");
            }
            driveRun(run);
        } catch (RuntimeException e) {
            PipelineRun current = store.findRun(run.tenantId(), run.id()).orElse(null);
            boolean cancelRequested = current != null && current.cancelRequestedAt() != null;
            boolean retry = !cancelRequested && attempts < NOTIFY_ATTEMPTS;
            PipelineNotificationDelivery updated = new PipelineNotificationDelivery(
                    delivery.id(),
                    delivery.tenantId(),
                    delivery.stageRunId(),
                    delivery.channelId(),
                    retry ? null : startedAt,
                    retry ? PipelineNotificationStatus.PENDING : PipelineNotificationStatus.DEAD,
                    attempts,
                    retry ? clock.instant().plus(RETRY_DELAY) : null,
                    clock.instant(),
                    bounded(e.getMessage()),
                    delivery.createdAt(),
                    clock.instant());
            boolean written = unitOfWork.run(() -> cancelRequested
                    ? store.updateNotificationAfterCancel(updated, run.fencingToken(), claimUntil, expectedAttempts)
                    : store.updateNotification(updated, run.fencingToken(), claimUntil, expectedAttempts));
            if (written && !retry) {
                driveRun(run);
            }
        }
    }

    private void dead(
            PipelineRun run,
            PipelineStageRun stage,
            PipelineNotificationDelivery delivery,
            String reason,
            Instant claimUntil,
            int expectedAttempts) {
        PipelineNotificationDelivery updated = new PipelineNotificationDelivery(
                delivery.id(),
                delivery.tenantId(),
                delivery.stageRunId(),
                delivery.channelId(),
                delivery.sendStartedAt(),
                PipelineNotificationStatus.DEAD,
                delivery.attempts() + 1,
                null,
                clock.instant(),
                reason,
                delivery.createdAt(),
                clock.instant());
        unitOfWork.run(() -> store.updateNotification(updated, run.fencingToken(), claimUntil, expectedAttempts));
    }

    private String notificationBody(PipelineRun run, PipelineStageSnapshot definition) {
        String failed = store.stages(run.tenantId(), run.id()).stream()
                .filter(stage -> stage.status() == PipelineStageStatus.FAILED)
                .map(PipelineStageRun::stageKey)
                .findFirst()
                .orElse("");
        String body = "pipeline=" + definitionSnapshotName(run) + "\nrunNo=" + run.runNo()
                + "\nstatus=" + PipelineState.summarize(store.stages(run.tenantId(), run.id()), false)
                + "\nfailedStage=" + failed + "\n";
        return body.length() > 4096 ? body.substring(0, 4096) : body;
    }

    private String definitionSnapshotName(PipelineRun run) {
        try {
            return mapper.readValue(run.definitionSnapshotJson(), PipelineDefinitionSnapshot.class)
                    .name();
        } catch (RuntimeException e) {
            return run.id().toString();
        }
    }

    private void indexArtifact(PipelineRun run, PipelineStageRun stage, BuildRun build) throws IOException {
        if (store.artifacts(run.tenantId(), run.id()).stream()
                .anyMatch(index -> index.stageRunId().equals(stage.id()))) {
            return;
        }
        TenantId tenant = TenantId.parse(run.tenantId().toString());
        BuildConfig config = buildConfigs.find(tenant, build.configId()).orElseThrow();
        long bytes = 0;
        int count = 0;
        final String sha256;
        try (PipelineFiles.ManifestFile manifest = files.openManifest(
                files.runner(run.tenantId(), build.runnerId().value()),
                BuildArtifacts.manifestPath(build.configId().toString(), build.buildNo()))) {
            sha256 = manifest.sha256();
            try (java.io.BufferedReader reader =
                    java.nio.file.Files.newBufferedReader(manifest.path(), java.nio.charset.StandardCharsets.UTF_8)) {
                boolean sized = BuildArtifacts.isSizedHeader(reader.readLine());
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) {
                        continue;
                    }
                    BuildArtifact artifact = BuildArtifacts.parseEntry(line.trim(), sized);
                    count++;
                    // A v1 manifest has no byte counts; UNKNOWN_SIZE is -1 and must not make the total smaller.
                    bytes += Math.max(0, artifact.sizeBytes());
                }
            }
        }
        if (count < 1 || count > BuildArtifacts.MAX_ARTIFACTS) {
            throw new IllegalArgumentException("the artifact manifest names " + count + " artifacts; 1 to "
                    + BuildArtifacts.MAX_ARTIFACTS + " are accepted");
        }
        PipelineArtifactIndex index = new PipelineArtifactIndex(
                UUID.randomUUID(),
                run.tenantId(),
                run.id(),
                stage.id(),
                build.id(),
                build.configId(),
                build.buildNo(),
                build.runnerId().value(),
                "artifacts/" + BuildArtifacts.runDirectory(build.configId().toString(), build.buildNo()),
                BuildArtifacts.manifestPath(build.configId().toString(), build.buildNo()),
                sha256,
                count,
                bytes,
                clock.instant().plus(Duration.ofDays(config.retentionDays())),
                clock.instant());
        try {
            unitOfWork.run(() -> store.createArtifact(index, run.fencingToken()));
        } catch (DataAccessException conflict) {
            if (store.artifacts(run.tenantId(), run.id()).stream()
                    .anyMatch(existing -> existing.stageRunId().equals(stage.id()))) {
                return;
            }
            throw conflict;
        }
    }

    private Resolved resolve(PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
        TenantId tenant = TenantId.parse(run.tenantId().toString());
        PipelineStageConfig config = definition.config();
        Map<String, Object> resolved = new LinkedHashMap<>();
        PipelineTargetKind targetKind = null;
        UUID targetId = null;
        UUID upstreamStageRunId = null;
        UUID buildRunId = null;
        UUID configId = null;
        List<ReleaseSource> releaseSources = new ArrayList<>();
        switch (definition.kind()) {
            case BUILD -> {
                BuildConfig build = buildConfigs
                        .find(tenant, config.buildConfigId())
                        .orElseThrow(() -> new IllegalStateException("build configuration is gone"));
                GitRepository repository = repositories
                        .find(tenant, build.repositoryId())
                        .orElseThrow(() -> new IllegalStateException("repository is gone"));
                resolved.put("buildConfigId", build.id().toString());
                resolved.put("repositoryId", repository.id().toString());
                resolved.put("ref", build.branch());
                resolved.put("svnDepth", repository.svnDepth());
                resolved.put(
                        "commandSummary",
                        build.type() + " commandChars="
                                + (build.buildCommand() == null
                                        ? 0
                                        : build.buildCommand().length()));
                resolved.put("artifactPaths", build.artifactPaths());
                resolved.put("environmentKeys", List.of());
                resolved.put("secretRefs", Map.of());
                resolved.put("timeoutSeconds", definition.timeoutSeconds());
                targetKind = PipelineTargetKind.RUNNER;
            }
            case SCRIPT -> {
                var script = scripts.find(tenant, config.scriptId())
                        .orElseThrow(() -> new IllegalStateException("script is gone"));
                resolved.put("scriptId", script.id().toString());
                resolved.put("agentId", config.agentId().toString());
                resolved.put("kind", script.kind() == ScriptKind.ARGV ? "ARGV" : "SHELL");
                resolved.put("timeoutSeconds", definition.timeoutSeconds());
                resolved.put(
                        "environmentKeys",
                        config.environment().keySet().stream().sorted().toList());
                resolved.put("secretRefs", config.secretRefs());
                targetKind = PipelineTargetKind.AGENT;
                targetId = config.agentId();
            }
            case RELEASE -> {
                for (String upstreamKey : config.upstreams()) {
                    PipelineStageRun upstream = existing.stream()
                            .filter(stage -> stage.stageKey().equals(upstreamKey))
                            .findFirst()
                            .orElseThrow(() -> new IllegalStateException("upstream stage did not run"));
                    if (upstream.status() != PipelineStageStatus.SUCCEEDED || upstream.buildRunId() == null) {
                        throw new UpstreamNotBuiltException();
                    }
                    List<PipelineArtifactIndex> artifacts = store.artifacts(run.tenantId(), run.id()).stream()
                            .filter(index -> index.stageRunId().equals(upstream.id()))
                            .toList();
                    if (artifacts.isEmpty()) {
                        throw new UpstreamNotBuiltException();
                    }
                    UUID upstreamConfigId = buildConfigs
                            .find(tenant, upstreamBuildConfig(run, upstream))
                            .orElseThrow()
                            .id();
                    releaseSources.add(new ReleaseSource(
                            upstreamKey, upstream.id(), upstream.buildRunId(), upstreamConfigId, artifacts));
                }
                resolved.put("upstreamStageKeys", config.upstreams());
                resolved.put(
                        "buildRuns",
                        releaseSources.stream()
                                .map(source -> source.buildRunId().toString())
                                .toList());
                resolved.put(
                        "artifactRoots",
                        releaseSources.stream()
                                .flatMap(source -> source.artifacts().stream())
                                .map(PipelineArtifactIndex::artifactRoot)
                                .toList());
                resolved.put("targets", config.targets());
                resolved.put("preScriptId", config.preScriptId());
                resolved.put("postScriptId", config.postScriptId());
                ReleaseSource first = releaseSources.getFirst();
                upstreamStageRunId = first.upstreamStageRunId();
                buildRunId = first.buildRunId();
                configId = first.configId();
            }
            case NOTIFY -> {
                resolved.put("channelId", config.channelId().toString());
                resolved.put("templateId", config.templateId());
                resolved.put("variables", config.variables());
                resolved.put(
                        "deliveryFailureAffectsRun", definitionSnapshot(run).deliveryFailureAffectsRun());
                targetKind = PipelineTargetKind.CHANNEL;
                targetId = config.channelId();
            }
            case APPROVAL -> {
                resolved.put(
                        "approverIds",
                        config.approverIds().stream().map(UUID::toString).toList());
                resolved.put("timeoutSeconds", config.approvalTimeoutSeconds());
                resolved.put("timeoutAction", config.approvalTimeoutAction());
            }
        }
        return new Resolved(
                writeJson(resolved), targetKind, targetId, upstreamStageRunId, buildRunId, configId, releaseSources);
    }

    private UUID upstreamBuildConfig(PipelineRun run, PipelineStageRun upstream) {
        PipelineStageSnapshot definition = definition(run, upstream);
        return definition == null ? null : definition.config().buildConfigId();
    }

    private PipelineStageSnapshot definition(PipelineRun run, PipelineStageRun stage) {
        return definitionSnapshot(run).stages().stream()
                .filter(definition -> definition.stageKey().equals(stage.stageKey()))
                .findFirst()
                .orElse(null);
    }

    private PipelineDefinitionSnapshot definitionSnapshot(PipelineRun run) {
        try {
            return mapper.readValue(run.definitionSnapshotJson(), PipelineDefinitionSnapshot.class);
        } catch (RuntimeException e) {
            throw new IllegalStateException("definition snapshot is invalid", e);
        }
    }

    private PipelineStageRun stage(
            PipelineRun run,
            PipelineStageSnapshot definition,
            String resolvedJson,
            PipelineTargetKind targetKind,
            UUID targetId) {
        return stage(run, definition, resolvedJson, targetKind, targetId, "");
    }

    private PipelineStageRun stage(
            PipelineRun run,
            PipelineStageSnapshot definition,
            String resolvedJson,
            PipelineTargetKind targetKind,
            UUID targetId,
            String targetKey) {
        Instant now = clock.instant();
        return new PipelineStageRun(
                UUID.randomUUID(),
                run.tenantId(),
                run.id(),
                null,
                definition.stageKey(),
                1,
                targetKey,
                targetKind,
                targetId,
                PipelineStageStatus.QUEUED,
                definition.configVersion(),
                PipelineJson.writeConfig(definition.config()),
                resolvedJson,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                1,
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
                null,
                null,
                now,
                now);
    }

    private void link(
            PipelineRun run,
            PipelineStageRun stage,
            UUID buildRunId,
            UUID releaseBatchId,
            UUID scriptRunId,
            UUID commandRunId,
            UUID notificationDeliveryId,
            UUID runnerId,
            UUID upstreamStageRunId) {
        unitOfWork.run(() -> store.linkStage(
                run.tenantId(),
                stage.id(),
                run.fencingToken(),
                buildRunId,
                releaseBatchId,
                scriptRunId,
                commandRunId,
                notificationDeliveryId,
                runnerId,
                upstreamStageRunId,
                clock.instant()));
    }

    private void finishStage(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun stage,
            PipelineStageStatus status,
            String code,
            String message,
            String reason) {
        if (stage.isTerminal()) {
            return;
        }
        Instant now = clock.instant();
        boolean written = unitOfWork.run(() -> store.finishStage(
                run.tenantId(), run.id(), stage.id(), run.fencingToken(), status, code, message, reason, now));
        if (written) {
            logs.write(
                    run,
                    stage,
                    BuildLogStream.STDOUT,
                    "stage=" + status + " reason=" + reason + " errorCode=" + code + "\n");
            if (stage.startedAt() != null) {
                metrics.stageFinished(definition.kind(), status, Duration.between(stage.startedAt(), now));
            }
            driveRun(run);
        }
    }

    private void finishRunSummary(PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> stages) {
        PipelineRunStatus status = PipelineState.summarize(stages, false);
        String errorCode = null;
        String errorMessage = null;
        if (snapshot.deliveryFailureAffectsRun()
                && (status == PipelineRunStatus.SUCCEEDED || status == PipelineRunStatus.PARTIAL)) {
            for (PipelineStageRun stage : stages) {
                PipelineStageSnapshot definition = snapshot.stages().stream()
                        .filter(item -> item.stageKey().equals(stage.stageKey()))
                        .findFirst()
                        .orElse(null);
                if (definition == null
                        || definition.kind() != PipelineStageKind.NOTIFY
                        || stage.notificationDeliveryId() == null) {
                    continue;
                }
                PipelineNotificationDelivery delivery = store.notification(
                                run.tenantId(), stage.notificationDeliveryId())
                        .orElse(null);
                if (delivery != null && delivery.status() == PipelineNotificationStatus.DEAD) {
                    status = PipelineRunStatus.FAILED;
                    errorCode = "NOTIFY_DELIVERY_TIMEOUT".equals(delivery.lastError())
                            ? "NOTIFY_DELIVERY_TIMEOUT"
                            : "NOTIFY_DELIVERY_DEAD";
                    errorMessage = delivery.lastError();
                    break;
                }
            }
        }
        finishRun(run, status, errorCode, errorMessage);
    }

    /**
     * Brings a cancelled run to a verdict without waiting for a deadline that would call it {@code ABNORMAL}.
     *
     * <p>Three kinds of stage can be in the way, and each has its own move. A stage the executor never created
     * gets a {@code CANCELLED} row so the timeline accounts for every configured stage. A stage created but not
     * started has no process to stop and is finished here - the dispatcher only speaks to RUNNING work, so
     * leaving it would stall the run forever. A RUNNING stage without a stop token appeared after the cancel
     * transaction read the rows (the executor started it in the same tick), and is given a token here so the
     * dispatcher can reach it on the dispatch below.
     *
     * <p>Only when every row is terminal does the run get its verdict, and that verdict is {@code ABNORMAL}
     * whenever a descendant could not be confirmed - the same rule as everywhere else.
     */
    private void convergeCancel(PipelineRun run) {
        PipelineDefinitionSnapshot snapshot;
        try {
            snapshot = definitionSnapshot(run);
        } catch (RuntimeException e) {
            finishRun(run, PipelineRunStatus.ABNORMAL, "SNAPSHOT_INVALID", "definition snapshot cannot be read");
            return;
        }
        List<PipelineStageRun> stages = new ArrayList<>(store.stages(run.tenantId(), run.id()));
        for (PipelineStageSnapshot definition : snapshot.stages()) {
            if (stages.stream().noneMatch(stage -> stage.stageKey().equals(definition.stageKey()))) {
                PipelineStageRun cancelled = stage(run, definition, "{}", null, null);
                unitOfWork.run(() -> {
                    store.createStage(cancelled, run.fencingToken());
                    store.finishStage(
                            run.tenantId(),
                            run.id(),
                            cancelled.id(),
                            run.fencingToken(),
                            PipelineStageStatus.CANCELLED,
                            null,
                            null,
                            "CANCELLED_BEFORE_START",
                            clock.instant());
                });
                stages.add(cancelled);
            }
        }
        for (PipelineStageRun stage : stages) {
            if (stage.isTerminal()) {
                continue;
            }
            if (stage.status() == PipelineStageStatus.QUEUED
                    || stage.status() == PipelineStageStatus.WAITING_APPROVAL) {
                unitOfWork.run(() -> store.finishStage(
                        run.tenantId(),
                        run.id(),
                        stage.id(),
                        run.fencingToken(),
                        PipelineStageStatus.CANCELLED,
                        null,
                        null,
                        "CANCELLED_BEFORE_START",
                        clock.instant()));
            } else if (stage.status() == PipelineStageStatus.RUNNING
                    && stage.cancelRequestedAt() == null
                    && (stage.buildRunId() != null
                            || stage.commandRunId() != null
                            || stage.releaseBatchId() != null
                            || stage.targetKind() == PipelineTargetKind.RUNNER
                            || stage.targetKind() == PipelineTargetKind.CHANNEL)) {
                unitOfWork.run(() -> store.requestStageCancel(
                        run.tenantId(), stage.id(), UUID.randomUUID().toString(), clock.instant()));
            }
        }
        for (PipelineStageRun parent : stages) {
            if (parent.status() != PipelineStageStatus.RUNNING
                    || !parent.targetKey().isEmpty()) {
                continue;
            }
            List<PipelineStageRun> children = stages.stream()
                    .filter(stage -> stage.stageKey().equals(parent.stageKey())
                            && !stage.targetKey().isEmpty())
                    .toList();
            if (children.isEmpty() || !children.stream().allMatch(PipelineStageRun::isTerminal)) {
                continue;
            }
            PipelineStageSnapshot definition = snapshot.stages().stream()
                    .filter(stage -> stage.stageKey().equals(parent.stageKey()))
                    .findFirst()
                    .orElse(null);
            if (definition != null) {
                finishStage(run, definition, parent, fanoutStatus(children), fanoutError(children), null, null);
            }
        }
        cancellations.dispatch(store.findRun(run.tenantId(), run.id()).orElse(run));
        List<PipelineStageRun> after = store.stages(run.tenantId(), run.id());
        if (after.stream().allMatch(PipelineStageRun::isTerminal)) {
            finishRun(run, PipelineState.summarize(after, true), null, null);
        }
    }

    private void finishRun(PipelineRun run, PipelineRunStatus status, String code, String message) {
        if (!PipelineState.canRunTransition(run.status(), status)) {
            return;
        }
        if (unitOfWork.run(() -> store.finishRun(
                run.tenantId(), run.id(), run.fencingToken(), status, code, message, clock.instant()))) {
            metrics.runFinished(status);
        }
    }

    private String writeJson(Object value) {
        final String json;
        try {
            json = mapper.writeValueAsString(value);
        } catch (RuntimeException e) {
            throw new IllegalStateException("cannot encode resolved pipeline config", e);
        }
        // The resolved configuration is written to the stage row and read on every later tick; the ceiling
        // keeps one stage from turning that row into a document the console cannot page through.
        if (json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                > PipelineValidator.MAX_RESOLVED_CONFIG_BYTES) {
            throw new StageRefInvalidException("resolved stage config exceeds 64 KiB");
        }
        return json;
    }

    private PipelineStageRun withBuildCursor(PipelineStageRun stage, long cursor) {
        return new PipelineStageRun(
                stage.id(),
                stage.tenantId(),
                stage.runId(),
                stage.stageDefinitionId(),
                stage.stageKey(),
                stage.attempt(),
                stage.targetKey(),
                stage.targetKind(),
                stage.targetId(),
                stage.status(),
                stage.configVersion(),
                stage.configJson(),
                stage.resolvedConfigJson(),
                stage.upstreamStageRunId(),
                stage.buildRunId(),
                stage.releaseBatchId(),
                stage.scriptRunId(),
                stage.commandRunId(),
                stage.notificationDeliveryId(),
                stage.runnerId(),
                stage.logCursor(),
                stage.logBytes(),
                cursor,
                stage.logTruncated(),
                stage.artifactCount(),
                stage.errorCode(),
                stage.errorMessage(),
                stage.reason(),
                stage.timeoutDeadlineAt(),
                stage.cancelRequestedAt(),
                stage.cancelAckToken(),
                stage.cancelAckAt(),
                stage.cancelAckResult(),
                stage.startedAt(),
                stage.endedAt(),
                stage.createdAt(),
                stage.updatedAt());
    }

    private static String bounded(String message) {
        if (message == null) {
            return null;
        }
        String cleaned = message.replace("\n", " ").replace("\r", " ");
        return cleaned.length() > 512 ? cleaned.substring(0, 512) : cleaned;
    }

    private record Resolved(
            String json,
            PipelineTargetKind targetKind,
            UUID targetId,
            UUID upstreamStageRunId,
            UUID buildRunId,
            UUID configId,
            List<ReleaseSource> releaseSources) {}

    private record ReleaseSource(
            String upstreamStageKey,
            UUID upstreamStageRunId,
            UUID buildRunId,
            UUID configId,
            List<PipelineArtifactIndex> artifacts) {}

    private static final class UpstreamNotBuiltException extends RuntimeException {
        @Override
        public String getMessage() {
            return "UPSTREAM_NOT_BUILT";
        }
    }
}

package com.lightningpom.controlplane.pipeline;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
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
import com.lightningpom.core.pipeline.PipelineApprovalStore;
import com.lightningpom.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.core.pipeline.PipelineNotificationDelivery;
import com.lightningpom.core.pipeline.PipelineNotificationStatus;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineStageConfig;
import com.lightningpom.core.pipeline.PipelineStageRowRole;
import com.lightningpom.core.pipeline.PipelineStageRun;
import com.lightningpom.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.core.pipeline.PipelineStageStatus;
import com.lightningpom.core.pipeline.PipelineStageUpstreamArtifact;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Resolves stage inputs, dispatches stage execution to underlying engines (build, script, release, notify,
 * approval, sub-pipeline), and observes non-terminal stages until completion.
 */
final class PipelineStageDispatcher {

    private static final Duration RETRY_DELAY = Duration.ofSeconds(30);

    interface Host {
        void drive();

        void driveRun(PipelineRun run);

        void startSubPipeline(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage);

        void observeSubPipeline(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage);

        void link(
                PipelineRun run,
                PipelineStageRun stage,
                UUID buildRunId,
                UUID releaseBatchId,
                UUID scriptRunId,
                UUID commandRunId,
                UUID notificationDeliveryId,
                UUID runnerId,
                UUID upstreamStageRunId);

        boolean finishStage(
                PipelineRun run,
                PipelineStageSnapshot definition,
                PipelineStageRun stage,
                PipelineStageStatus status,
                String code,
                String message,
                String reason);

        PipelineStageSnapshot definition(PipelineRun run, PipelineStageRun stage);

        PipelineDefinitionSnapshot definitionSnapshot(PipelineRun run);

        String writeJson(Object value);
    }

    private final PipelineStore store;
    private final PipelineApprovalStore approvals;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final PipelineExecutionIdentity identity;
    private final PipelineLogSink logs;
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
    private final PipelineNotificationDispatcher notifications;
    private final PipelineArtifactCollector artifactCollector;
    private final PipelineApprovalGate approvalGate;
    private final Host host;

    PipelineStageDispatcher(
            PipelineStore store,
            PipelineApprovalStore approvals,
            UnitOfWork unitOfWork,
            Clock clock,
            PipelineExecutionIdentity identity,
            PipelineLogSink logs,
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
            PipelineNotificationDispatcher notifications,
            PipelineArtifactCollector artifactCollector,
            PipelineApprovalGate approvalGate,
            Host host) {
        this.store = store;
        this.approvals = approvals;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.identity = identity;
        this.logs = logs;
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
        this.notifications = notifications;
        this.artifactCollector = artifactCollector;
        this.approvalGate = approvalGate;
        this.host = host;
    }

    void execute(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun stage,
            PipelineExecutor.Resolved resolved) {
        execute(run, definition, stage, resolved, true);
    }

    void execute(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun stage,
            PipelineExecutor.Resolved resolved,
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
                    host.link(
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
                                    host::drive,
                                    scriptOutputSink(run, stage)));
                    host.link(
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
                    for (PipelineExecutor.ReleaseSource source : resolved.releaseSources()) {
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
                    host.link(
                            run,
                            stage,
                            null,
                            batchIds.getFirst(),
                            null,
                            null,
                            null,
                            null,
                            resolved.upstreamStageRunId());
                    unitOfWork.run(() -> {
                        store.setReleaseBatchIds(
                                run.tenantId(), stage.id(), run.fencingToken(), batchIds, clock.instant());
                        for (PipelineExecutor.ReleaseSource source : resolved.releaseSources()) {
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
                        notifications.attemptClaimed(
                                run,
                                store.findStage(run.tenantId(), stage.id()).orElseThrow(),
                                claimUntil,
                                delivery.attempts());
                    }
                }
                case PIPELINE -> host.startSubPipeline(run, definition, stage);
                case APPROVAL -> approvalGate.createWait(run, definition, stage);
            }
        } catch (RuntimeException e) {
            host.finishStage(
                    run,
                    definition,
                    stage,
                    PipelineStageStatus.FAILED,
                    "STAGE_SUBMIT_FAILED",
                    PipelineExecutor.bounded(e.getMessage()),
                    null);
        }
        if (advance) {
            host.driveRun(run);
        }
    }

    void observe(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
        TenantId tenant = TenantId.parse(run.tenantId().toString());
        switch (definition.kind()) {
            case BUILD -> observeBuild(run, definition, stage);
            case SCRIPT -> observeScript(run, definition, stage, tenant);
            case RELEASE -> observeRelease(run, definition, stage, tenant);
            case NOTIFY -> notifications.observe(run, definition, stage);
            case PIPELINE -> host.observeSubPipeline(run, definition, stage);
            case APPROVAL -> {
                if (approvals.find(run.tenantId(), stage.id()).isEmpty()) {
                    execute(run, definition, stage, resolve(run, definition, store.stages(run.tenantId(), run.id())));
                }
            }
        }
    }

    PipelineExecutor.Resolved resolveGraph(
            PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
        try {
            return resolve(run, definition, existing);
        } catch (RuntimeException failure) {
            throw new PipelineExecutor.ReferenceGoneException(failure);
        }
    }

    PipelineExecutor.Resolved resolve(
            PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
        TenantId tenant = TenantId.parse(run.tenantId().toString());
        PipelineStageConfig config = definition.config();
        Map<String, Object> resolved = new LinkedHashMap<>();
        PipelineTargetKind targetKind = null;
        UUID targetId = null;
        UUID upstreamStageRunId = null;
        UUID buildRunId = null;
        UUID configId = null;
        List<PipelineExecutor.ReleaseSource> releaseSources = new ArrayList<>();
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
                    int sourcesBefore = releaseSources.size();
                    PipelineStageRun upstream = existing.stream()
                            .filter(stage -> stage.stageKey().equals(upstreamKey))
                            .findFirst()
                            .orElseThrow(() -> new IllegalStateException("upstream stage did not run"));
                    List<PipelineStageRun> sourceStages = new ArrayList<>();
                    if (run.execution().definitionFormatVersion() == 2
                            && upstream.rowRole() == PipelineStageRowRole.AGGREGATE) {
                        List<PipelineStageRun> all = store.stages(run.tenantId(), run.id());
                        List<PipelineStageRun> instances = all.stream()
                                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                                        && upstream.id()
                                                .equals(stage.execution().parentStageRunId()))
                                .toList();
                        if (instances.isEmpty()) {
                            all.stream()
                                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.ATTEMPT
                                            && upstream.id().equals(stage.aggregateStageRunId())
                                            && stage.currentAttempt() == upstream.currentAttempt())
                                    .forEach(sourceStages::add);
                        } else {
                            for (PipelineStageRun instance : instances) {
                                all.stream()
                                        .filter(stage -> stage.rowRole() == PipelineStageRowRole.ATTEMPT
                                                && instance.id().equals(stage.aggregateStageRunId())
                                                && stage.currentAttempt() == instance.currentAttempt())
                                        .forEach(sourceStages::add);
                            }
                        }
                    } else {
                        sourceStages.add(upstream);
                    }
                    if (sourceStages.isEmpty()) {
                        throw new PipelineExecutor.UpstreamNotBuiltException();
                    }
                    for (PipelineStageRun sourceStage : sourceStages) {
                        if (sourceStage.status() != PipelineStageStatus.SUCCEEDED || sourceStage.buildRunId() == null) {
                            continue;
                        }
                        List<PipelineArtifactIndex> artifacts = store.artifacts(run.tenantId(), run.id()).stream()
                                .filter(index -> index.stageRunId().equals(sourceStage.id()))
                                .toList();
                        if (artifacts.isEmpty()) {
                            continue;
                        }
                        UUID upstreamConfigId = buildConfigs
                                .find(tenant, upstreamBuildConfig(run, sourceStage))
                                .orElseThrow()
                                .id();
                        releaseSources.add(new PipelineExecutor.ReleaseSource(
                                upstreamKey, sourceStage.id(), sourceStage.buildRunId(), upstreamConfigId, artifacts));
                    }
                    if (releaseSources.size() == sourcesBefore) {
                        throw new PipelineExecutor.UpstreamNotBuiltException();
                    }
                }
                if (releaseSources.isEmpty()) {
                    throw new PipelineExecutor.UpstreamNotBuiltException();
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
                PipelineExecutor.ReleaseSource first = releaseSources.getFirst();
                upstreamStageRunId = first.upstreamStageRunId();
                buildRunId = first.buildRunId();
                configId = first.configId();
            }
            case NOTIFY -> {
                resolved.put("channelId", config.channelId().toString());
                resolved.put("templateId", config.templateId());
                resolved.put("variables", config.variables());
                resolved.put(
                        "deliveryFailureAffectsRun",
                        host.definitionSnapshot(run).deliveryFailureAffectsRun());
                targetKind = PipelineTargetKind.CHANNEL;
                targetId = config.channelId();
            }
            case PIPELINE -> {
                PipelineSubPipeline pipeline = definition.orchestration().pipeline();
                resolved.put("definitionId", pipeline.definitionId());
                resolved.put("version", pipeline.version());
                resolved.put("mode", pipeline.mode().name());
                resolved.put("cancelChildren", pipeline.cancelChildren());
            }
            case APPROVAL -> {
                resolved.put(
                        "approverIds",
                        config.approverIds().stream().map(UUID::toString).toList());
                resolved.put("timeoutSeconds", config.approvalTimeoutSeconds());
                resolved.put("timeoutAction", config.approvalTimeoutAction());
            }
        }
        return new PipelineExecutor.Resolved(
                host.writeJson(resolved),
                targetKind,
                targetId,
                upstreamStageRunId,
                buildRunId,
                configId,
                releaseSources);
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
            host.finishStage(run, definition, stage, PipelineStageStatus.SKIPPED, null, null, "UP_TO_DATE");
        } else if (build.status() == BuildRunStatus.CANCELLED) {
            if (run.cancelRequestedAt() == null) {
                host.finishStage(
                        run, definition, stage, PipelineStageStatus.CANCELLED, null, null, "CANCELLED_BEFORE_START");
            }
        } else if (build.status() == BuildRunStatus.FAILED) {
            host.finishStage(run, definition, stage, PipelineStageStatus.FAILED, build.failureReason(), null, null);
        } else {
            try {
                artifactCollector.index(run, stage, build);
                host.finishStage(run, definition, stage, PipelineStageStatus.SUCCEEDED, null, null, null);
            } catch (RuntimeException | IOException e) {
                host.finishStage(
                        run,
                        definition,
                        stage,
                        PipelineStageStatus.FAILED,
                        "ARTIFACT_UNAVAILABLE",
                        PipelineExecutor.bounded(e.getMessage()),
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
            host.finishStage(run, definition, stage, PipelineStageStatus.SUCCEEDED, null, null, null);
        } else if (command.status() == CommandRunStatus.ABORTED) {
            if (run.cancelRequestedAt() == null) {
                host.finishStage(
                        run, definition, stage, PipelineStageStatus.CANCELLED, null, null, "CANCELLED_BEFORE_START");
            }
        } else {
            host.finishStage(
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
        host.finishStage(run, definition, stage, status, failureReason, failureDetail, null);
    }

    private UUID upstreamBuildConfig(PipelineRun run, PipelineStageRun upstream) {
        PipelineStageSnapshot definition = host.definition(run, upstream);
        return definition == null ? null : definition.config().buildConfigId();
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
                stage.updatedAt(),
                stage.execution());
    }
}

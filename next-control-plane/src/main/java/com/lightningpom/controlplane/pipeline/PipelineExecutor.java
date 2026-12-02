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
import com.lightningpom.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.core.pipeline.PipelineApproval;
import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.pipeline.PipelineApprovalStatus;
import com.lightningpom.core.pipeline.PipelineApprovalStore;
import com.lightningpom.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.core.pipeline.PipelineChildRunResolver;
import com.lightningpom.core.pipeline.PipelineCompiledExpression;
import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineConcurrencyPolicy;
import com.lightningpom.core.pipeline.PipelineConditionInvalidException;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineCrossTenantArtifactLink;
import com.lightningpom.core.pipeline.PipelineCrossTenantArtifactLinkStore;
import com.lightningpom.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.core.pipeline.PipelineCrossTenantRunLinkStore;
import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineDefinition;
import com.lightningpom.core.pipeline.PipelineDefinitionRevisionStore;
import com.lightningpom.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.core.pipeline.PipelineDisabledException;
import com.lightningpom.core.pipeline.PipelineExecutionMode;
import com.lightningpom.core.pipeline.PipelineExpressionCompiler;
import com.lightningpom.core.pipeline.PipelineExpressionEvaluator;
import com.lightningpom.core.pipeline.PipelineExpressionScope;
import com.lightningpom.core.pipeline.PipelineExpressionType;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineGrantExpiredException;
import com.lightningpom.core.pipeline.PipelineGrantInvalidException;
import com.lightningpom.core.pipeline.PipelineGrantRequiredException;
import com.lightningpom.core.pipeline.PipelineGraphPlanner;
import com.lightningpom.core.pipeline.PipelineInstancePlan;
import com.lightningpom.core.pipeline.PipelineInstancePlanner;
import com.lightningpom.core.pipeline.PipelineInstanceSpec;
import com.lightningpom.core.pipeline.PipelineJson;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineMatrix;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineNotificationDelivery;
import com.lightningpom.core.pipeline.PipelineNotificationStatus;
import com.lightningpom.core.pipeline.PipelineOutput;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineQueueAudit;
import com.lightningpom.core.pipeline.PipelineQueueItem;
import com.lightningpom.core.pipeline.PipelineQueueState;
import com.lightningpom.core.pipeline.PipelineRepeat;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageConfig;
import com.lightningpom.core.pipeline.PipelineStageExecution;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineStageRowRole;
import com.lightningpom.core.pipeline.PipelineStageRun;
import com.lightningpom.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.core.pipeline.PipelineStageStatus;
import com.lightningpom.core.pipeline.PipelineStageUpstreamArtifact;
import com.lightningpom.core.pipeline.PipelineStartResult;
import com.lightningpom.core.pipeline.PipelineState;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import com.lightningpom.core.pipeline.PipelineSubPipelineCallResolver;
import com.lightningpom.core.pipeline.PipelineSubPipelineResolver;
import com.lightningpom.core.pipeline.PipelineSubRunEvent;
import com.lightningpom.core.pipeline.PipelineSubRunEventStore;
import com.lightningpom.core.pipeline.PipelineTargetKind;
import com.lightningpom.core.pipeline.PipelineValidator;
import com.lightningpom.core.pipeline.StageRefInvalidException;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.CommandOutputSink;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptStore;
import com.lightningpom.core.usecase.RunPipelineUseCase;
import com.lightningpom.core.usecase.RunScriptUseCase;
import com.lightningpom.core.usecase.StartBuildReleaseUseCase;
import com.lightningpom.core.usecase.StartBuildRunUseCase;
import com.lightningpom.protocol.BuildLogChunk;
import com.lightningpom.protocol.BuildLogStream;
import com.lightningpom.protocol.CommandResult;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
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
    private PipelineDefinitionRevisionStore revisionStore;
    private PipelineSubRunEventStore subRunEvents;
    private RunPipelineUseCase runPipelines;
    private PipelineSubPipelineCallResolver callResolver;
    private PipelineCrossTenantRunLinkStore crossTenantRuns;
    private PipelineCrossTenantArtifactLinkStore crossTenantArtifacts;
    private PipelineChildRunResolver childRuns;
    private PipelineChainOutbox chainOutbox;
    private PipelineFeatures features = PipelineFeatures.disabled();
    private Duration expressionTimeout = Duration.ofMillis(100);
    private PipelineAdmissionStore admission;
    private Duration queueAging = Duration.ofSeconds(300);
    private int queueMaxDepth = 1000;
    private ObservationRegistry observations;

    @Autowired
    void configureGraph(
            PipelineFeatures features,
            @Value("${lightningpom.pipeline.expression.timeout-millis:100}") Duration expressionTimeout) {
        this.features = features == null ? PipelineFeatures.disabled() : features;
        this.expressionTimeout =
                expressionTimeout == null || expressionTimeout.isNegative() || expressionTimeout.isZero()
                        ? Duration.ofMillis(100)
                        : expressionTimeout;
    }

    @Autowired(required = false)
    void configureComposition(
            PipelineDefinitionRevisionStore revisionStore,
            PipelineSubRunEventStore subRunEvents,
            RunPipelineUseCase runPipelines) {
        this.revisionStore = revisionStore;
        this.subRunEvents = subRunEvents;
        this.runPipelines = runPipelines;
    }

    @Autowired(required = false)
    void configureCrossTenant(
            PipelineSubPipelineCallResolver callResolver,
            PipelineCrossTenantRunLinkStore crossTenantRuns,
            PipelineCrossTenantArtifactLinkStore crossTenantArtifacts) {
        this.callResolver = callResolver;
        this.crossTenantRuns = crossTenantRuns;
        this.crossTenantArtifacts = crossTenantArtifacts;
        this.childRuns = new PipelineChildRunResolver(crossTenantRuns);
    }

    @Autowired(required = false)
    void configureObservations(ObservationRegistry observations) {
        this.observations = observations;
    }

    @Autowired(required = false)
    void configureChains(PipelineChainOutbox chainOutbox) {
        this.chainOutbox = chainOutbox;
    }

    @Autowired(required = false)
    void configureAdmission(
            PipelineAdmissionStore admission,
            @Value("${lightningpom.pipeline.queue.aging-seconds:300}") Duration queueAging,
            @Value("${lightningpom.pipeline.queue.max-depth:1000}") int queueMaxDepth) {
        this.admission = admission;
        this.queueAging = queueAging == null || queueAging.isNegative() || queueAging.isZero()
                ? Duration.ofSeconds(300)
                : queueAging;
        this.queueMaxDepth = queueMaxDepth < 1 ? 1000 : queueMaxDepth;
    }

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
        Instant started = clock.instant();
        try {
            sweep();
        } finally {
            metrics.schedulerTick(Duration.between(started, clock.instant()));
        }
    }

    /** Execution results arrive as events; the scheduled sweep remains the lost-event and startup fallback. */
    @EventListener(PipelineProgressEvent.class)
    public void advanceOnExecutionResult(PipelineProgressEvent event) {
        LOG.debug("pipeline execution result {}", event.source());
        sweep();
    }

    private void sweep() {
        Instant now = clock.instant();
        replaySubRunEvents(now);
        retryNotifications(now);
        List<PipelineRun> queued = store.queuedRuns(now, 1000);
        if (admission != null) {
            queued.sort(this::compareQueuedRuns);
        }
        for (PipelineRun candidate : queued) {
            driveCandidate(candidate);
        }
        replayCrossTenantLinks(now);
        long cursor = 0;
        UUID cursorId = null;
        while (true) {
            List<PipelineRun> page = store.activeRuns(cursor, cursorId, 200);
            if (page.isEmpty()) {
                break;
            }
            for (PipelineRun candidate : page) {
                driveCandidate(candidate);
            }
            if (page.size() < 200) {
                break;
            }
            PipelineRun last = page.getLast();
            cursor = last.createdAt().toEpochMilli();
            cursorId = last.id();
        }
    }

    private void driveCandidate(PipelineRun candidate) {
        try {
            driveRun(candidate);
        } catch (RuntimeException e) {
            LOG.error("pipeline advancement failed for run {}", candidate.id(), e);
        }
    }

    private int compareQueuedRuns(PipelineRun left, PipelineRun right) {
        int byPriority =
                Integer.compare(effectivePriority(left, clock.instant()), effectivePriority(right, clock.instant()));
        if (byPriority != 0) {
            return byPriority;
        }
        int byWeight = Integer.compare(tenantWeight(left.tenantId()), tenantWeight(right.tenantId()));
        if (byWeight != 0) {
            return byWeight;
        }
        int byTime = Long.compare(
                left.execution().queuedAt() == null
                        ? left.createdAt().toEpochMilli()
                        : left.execution().queuedAt().toEpochMilli(),
                right.execution().queuedAt() == null
                        ? right.createdAt().toEpochMilli()
                        : right.execution().queuedAt().toEpochMilli());
        return byTime != 0 ? byTime : left.id().compareTo(right.id());
    }

    private int effectivePriority(PipelineRun run, Instant now) {
        Instant queuedAt = run.execution().queuedAt() == null
                ? run.createdAt()
                : run.execution().queuedAt();
        long agingSteps = Math.max(0, Duration.between(queuedAt, now).getSeconds() / queueAging.getSeconds());
        return run.execution().priority() - (int) Math.min(9, agingSteps);
    }

    private int tenantWeight(UUID tenantId) {
        return admission
                .findPolicy(tenantId, PipelineConcurrencyPolicy.Scope.TENANT, tenantId.toString())
                .map(PipelineConcurrencyPolicy::weight)
                .orElse(1);
    }

    private Admission runAdmission(PipelineRun run) {
        if (admission == null) {
            return Admission.ADMIT;
        }
        PipelineQueueItem item = admission
                .findQueueItemForSubject(run.tenantId(), PipelineQueueItem.SubjectType.RUN, run.id())
                .orElse(null);
        if (item != null && item.state() == PipelineQueueItem.State.ADMITTED) {
            return Admission.ADMIT;
        }
        PipelineConcurrencyPolicy tenant = admission
                .findPolicyForUpdate(
                        run.tenantId(),
                        PipelineConcurrencyPolicy.Scope.TENANT,
                        run.tenantId().toString())
                .orElseGet(() -> PipelineConcurrencyPolicy.defaults(
                        run.tenantId(),
                        PipelineConcurrencyPolicy.Scope.TENANT,
                        run.tenantId().toString()));
        PipelineConcurrencyPolicy global = admission
                .findPolicyForUpdate(
                        PipelineConcurrencyPolicy.GLOBAL_TENANT, PipelineConcurrencyPolicy.Scope.GLOBAL, "*")
                .orElseGet(() -> PipelineConcurrencyPolicy.defaults(
                        PipelineConcurrencyPolicy.GLOBAL_TENANT, PipelineConcurrencyPolicy.Scope.GLOBAL, "*"));
        PipelineConcurrencyPolicy definition = admission
                .findPolicyForUpdate(
                        run.tenantId(),
                        PipelineConcurrencyPolicy.Scope.DEFINITION,
                        run.definitionId().toString())
                .orElse(null);
        PipelineConcurrency concurrency = runConcurrency(run);
        boolean keyLimited = concurrency != null
                && store.countActiveRunsByKey(run.tenantId(), run.execution().concurrencyKey())
                        >= concurrency.maxActiveRuns();
        boolean definitionLimited = definition != null
                && store.countActiveRunsByDefinition(run.tenantId(), run.definitionId()) >= definition.maxActiveRuns();
        if (keyLimited
                || definitionLimited
                || store.countActiveRuns(run.tenantId()) >= tenant.maxActiveRuns()
                || store.countAllActiveRuns() >= global.maxActiveRuns()) {
            PipelineConcurrency.OnLimit onLimit =
                    concurrency == null ? PipelineConcurrency.OnLimit.QUEUE : concurrency.onLimit();
            return switch (onLimit) {
                case QUEUE -> Admission.WAIT;
                case SKIP -> Admission.SKIP;
                case FAIL -> Admission.FAIL;
            };
        }
        return Admission.ADMIT;
    }

    private PipelineConcurrency runConcurrency(PipelineRun run) {
        try {
            PipelineDefinitionSnapshot snapshot =
                    mapper.readValue(run.definitionSnapshotJson(), PipelineDefinitionSnapshot.class);
            return snapshot.options().concurrency();
        } catch (RuntimeException invalid) {
            LOG.warn(
                    "pipeline run {} carries an unreadable concurrency snapshot; using conservative defaults",
                    run.id(),
                    invalid);
            return null;
        }
    }

    private int queueTtlSeconds(PipelineRun run) {
        PipelineConcurrency concurrency = runConcurrency(run);
        return concurrency == null ? 3600 : concurrency.queueTtlSeconds();
    }

    private int stageHolderLimit(PipelineRun run) {
        PipelineConcurrency concurrency = runConcurrency(run);
        return concurrency == null ? 1 : concurrency.maxActiveStages();
    }

    private void auditQueue(PipelineRun run, PipelineQueueItem item, String action, String reason, Instant now) {
        PipelineQueueAudit.record(audit, new TenantId(run.tenantId()), item, action, reason, now);
    }

    private boolean stageCapacityAvailable(PipelineRun run) {
        if (admission == null) {
            return true;
        }
        PipelineConcurrencyPolicy tenant = admission
                .findPolicyForUpdate(
                        run.tenantId(),
                        PipelineConcurrencyPolicy.Scope.TENANT,
                        run.tenantId().toString())
                .orElseGet(() -> PipelineConcurrencyPolicy.defaults(
                        run.tenantId(),
                        PipelineConcurrencyPolicy.Scope.TENANT,
                        run.tenantId().toString()));
        PipelineConcurrencyPolicy global = admission
                .findPolicyForUpdate(
                        PipelineConcurrencyPolicy.GLOBAL_TENANT, PipelineConcurrencyPolicy.Scope.GLOBAL, "*")
                .orElseGet(() -> PipelineConcurrencyPolicy.defaults(
                        PipelineConcurrencyPolicy.GLOBAL_TENANT, PipelineConcurrencyPolicy.Scope.GLOBAL, "*"));
        PipelineConcurrencyPolicy definition = admission
                .findPolicyForUpdate(
                        run.tenantId(),
                        PipelineConcurrencyPolicy.Scope.DEFINITION,
                        run.definitionId().toString())
                .orElse(null);
        return store.countActiveStages(run.tenantId()) < tenant.maxActiveStages()
                && store.countAllActiveStages() < global.maxActiveStages()
                && (definition == null
                        || store.countActiveStagesByDefinition(run.tenantId(), run.definitionId())
                                < definition.maxActiveStages());
    }

    private PipelineQueueItem stageQueueItem(PipelineStageRun stage) {
        return admission == null
                ? null
                : admission
                        .findQueueItemForSubject(stage.tenantId(), PipelineQueueItem.SubjectType.STAGE, stage.id())
                        .orElse(null);
    }

    private boolean stageManuallyAdmitted(PipelineStageRun stage) {
        PipelineQueueItem item = stageQueueItem(stage);
        return item != null && item.state() == PipelineQueueItem.State.ADMITTED;
    }

    private void ensureStageQueueItem(PipelineRun run, PipelineStageRun stage, Instant now) {
        if (admission == null || stageQueueItem(stage) != null) {
            return;
        }
        String key = stage.execution().concurrencyKey() == null
                        || stage.execution().concurrencyKey().isBlank()
                ? "stage:" + stage.stageKey()
                : stage.execution().concurrencyKey();
        Instant expiresAt = stage.execution().queueExpiresAt() == null
                ? now.plusSeconds(queueTtlSeconds(run))
                : stage.execution().queueExpiresAt();
        admission.createQueueItem(new PipelineQueueItem(
                UUID.randomUUID(),
                run.tenantId(),
                PipelineQueueItem.SubjectType.STAGE,
                stage.id(),
                run.id(),
                stage.id(),
                key,
                stage.execution().priority(),
                PipelineQueueItem.State.WAITING,
                now,
                expiresAt,
                null,
                null,
                now,
                now));
    }

    private boolean admitStageQueueItem(PipelineStageRun stage, Instant now) {
        if (admission == null) {
            return true;
        }
        PipelineQueueItem item = stageQueueItem(stage);
        if (item == null || item.state() == PipelineQueueItem.State.ADMITTED) {
            return true;
        }
        String token = UUID.randomUUID().toString();
        return admission.claimQueueItem(stage.tenantId(), item.id(), token, now.plusSeconds(30), now)
                && admission.admitQueueItem(stage.tenantId(), item.id(), token, now);
    }

    private enum Admission {
        ADMIT,
        WAIT,
        SKIP,
        FAIL
    }

    private record AdmissionClaim(Admission decision, boolean claimed) {}

    private void driveRun(PipelineRun run) {
        if (run == null) {
            return;
        }
        try (MDC.MDCCloseable tenant =
                        MDC.putCloseable("tenantId", run.tenantId().toString());
                MDC.MDCCloseable runId = MDC.putCloseable("runId", run.id().toString())) {
            synchronized (driveLocks[Math.floorMod(run.id().hashCode(), DRIVE_LOCK_COUNT)]) {
                driveRunLocked(run);
            }
        }
    }

    private void driveRunLocked(PipelineRun run) {
        run = store.findRun(run.tenantId(), run.id()).orElse(run);
        Instant now = clock.instant();
        if (run.status() == PipelineRunStatus.QUEUED) {
            PipelineRun queuedRun = run;
            if (run.execution().definitionFormatVersion() == 2
                    && run.execution().queueExpiresAt() != null
                    && !now.isBefore(run.execution().queueExpiresAt())) {
                if (admission != null) {
                    PipelineQueueItem item = admission
                            .findQueueItemForSubject(
                                    queuedRun.tenantId(), PipelineQueueItem.SubjectType.RUN, queuedRun.id())
                            .orElse(null);
                    if (item != null && admission.expireQueueItem(queuedRun.tenantId(), item.id(), now)) {
                        auditQueue(queuedRun, item, "pipeline.queue.expire", "QUEUE_EXPIRED", now);
                    }
                }
                finishRun(run, PipelineRunStatus.CANCELLED, "QUEUE_EXPIRED", "run admission queue expired");
                return;
            }
            if (run.leaseExpiresAt() != null && now.isAfter(run.leaseExpiresAt())) {
                return;
            }
            AdmissionClaim claim = unitOfWork.run(() -> {
                if (admission != null) {
                    admission.lockAdmission(queuedRun.tenantId());
                }
                Admission decision = runAdmission(queuedRun);
                if (decision != Admission.ADMIT) {
                    return new AdmissionClaim(decision, false);
                }
                PipelineQueueItem admittedItem = null;
                if (admission != null) {
                    PipelineQueueItem item = admission
                            .findQueueItemForSubject(
                                    queuedRun.tenantId(), PipelineQueueItem.SubjectType.RUN, queuedRun.id())
                            .orElse(null);
                    if (item != null && item.state() != PipelineQueueItem.State.ADMITTED) {
                        String token = UUID.randomUUID().toString();
                        if (!admission.claimQueueItem(queuedRun.tenantId(), item.id(), token, now.plusSeconds(30), now)
                                || !admission.admitQueueItem(queuedRun.tenantId(), item.id(), token, now)) {
                            return new AdmissionClaim(Admission.WAIT, false);
                        }
                        admittedItem = item;
                    }
                }
                boolean claimed = store.claimRun(
                        queuedRun.tenantId(),
                        queuedRun.id(),
                        queuedRun.fencingToken(),
                        instanceId,
                        now.plus(lease),
                        now);
                if (claimed && admittedItem != null) {
                    auditQueue(queuedRun, admittedItem, "pipeline.queue.admit", "ADMITTED", now);
                }
                return new AdmissionClaim(claimed ? Admission.ADMIT : Admission.WAIT, claimed);
            });
            if (claim.decision() == Admission.WAIT || !claim.claimed()) {
                return;
            }
            if (claim.decision() == Admission.SKIP) {
                finishRun(run, PipelineRunStatus.CANCELLED, "QUEUE_SKIPPED", "run skipped by concurrency policy");
                return;
            }
            if (claim.decision() == Admission.FAIL) {
                finishRun(run, PipelineRunStatus.FAILED, "PIPELINE_CONCURRENCY_LIMIT", "run admission limit reached");
                return;
            }
            metrics.queueWaited(Duration.between(run.createdAt(), now));
            if (admission != null) {
                metrics.queueDepth(run.tenantId(), admission.countWaitingQueueItems(run.tenantId()));
                recordRunConcurrency(run);
            }
            run = store.findRun(run.tenantId(), run.id()).orElseThrow();
        }
        if (run.status() != PipelineRunStatus.RUNNING
                && run.status() != PipelineRunStatus.CANCELLING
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
        int formatVersion = snapshot.options().formatVersion();
        if (formatVersion != 1 && formatVersion != 2) {
            finishRun(
                    run,
                    PipelineRunStatus.ABNORMAL,
                    "UNSUPPORTED_FORMAT",
                    "unsupported pipeline formatVersion " + formatVersion);
            return;
        }
        if (run.execution().executionMode() == PipelineExecutionMode.DRY_RUN
                || snapshot.executionMode() == PipelineExecutionMode.DRY_RUN) {
            driveDryRun(run, snapshot);
            return;
        }
        if (formatVersion == 2) {
            if (run.cancelRequestedAt() == null
                    && !now.isBefore(
                            run.createdAt().plusSeconds(snapshot.options().runTimeoutSeconds()))) {
                store.requestRunTimeout(run.tenantId(), run.id(), now.plusSeconds(1), now);
                run = store.findRun(run.tenantId(), run.id()).orElse(run);
                convergeGraphCancel(run, "RUN_TIMEOUT", "pipeline run deadline elapsed", "CANCELLED_BY_RUN_TIMEOUT");
                return;
            }
            driveGraphRun(run, snapshot, now);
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

    private void driveDryRun(PipelineRun run, PipelineDefinitionSnapshot snapshot) {
        for (PipelineStageSnapshot definition : snapshot.stages()) {
            createGraphTerminal(run, definition, PipelineStageStatus.SKIPPED, null, null, "DRY_RUN");
        }
        finishRun(run, PipelineRunStatus.SUCCEEDED, null, null);
    }

    private void driveGraphRun(PipelineRun run, PipelineDefinitionSnapshot snapshot, Instant now) {
        List<PipelineStageRun> stageRuns = store.stages(run.tenantId(), run.id());
        expireGraphQueues(run, stageRuns, now);
        stageRuns = store.stages(run.tenantId(), run.id());
        if (scheduleTimedOutGraphRetries(run, snapshot, stageRuns, now)) {
            return;
        }
        rollupGraphInstances(run, snapshot, stageRuns, now);
        stageRuns = store.stages(run.tenantId(), run.id());
        if (admitGraphQueue(run, snapshot, stageRuns, now)) {
            return;
        }
        for (PipelineStageRun attempt : stageRuns) {
            if (attempt.rowRole() == PipelineStageRowRole.ATTEMPT && attempt.status() == PipelineStageStatus.RUNNING) {
                PipelineStageSnapshot definition = definition(snapshot, attempt.stageKey());
                if (definition != null) {
                    observe(run, definition, attempt);
                }
            }
        }
        stageRuns = store.stages(run.tenantId(), run.id());
        rollupGraphInstances(run, snapshot, stageRuns, now);
        stageRuns = store.stages(run.tenantId(), run.id());
        if (advanceGraphLoops(run, snapshot, stageRuns, now)) {
            driveRun(run);
            return;
        }
        if (startDueGraphInstanceRetries(run, snapshot, stageRuns, now)) {
            driveRun(run);
            return;
        }
        List<PipelineStageRun> aggregates = stageRuns.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && stage.execution().parentStageRunId() == null)
                .toList();
        Map<String, Map<String, Object>> outputs = graphOutputs(aggregates);
        Map<String, Object> parameters = graphParameters(run);
        PipelineGraphPlanner.Plan plan = PipelineGraphPlanner.plan(
                snapshot,
                aggregates,
                outputs,
                parameters,
                run.id(),
                run.triggerSource(),
                run.execution().chainDepth(),
                now,
                java.time.ZoneId.systemDefault(),
                features,
                expressionTimeout);
        metrics.readyStages(plan.ready().size());
        if (!plan.dependencyActions().isEmpty()
                && applyDependencyActions(run, snapshot, plan.dependencyActions(), now)) {
            driveRun(run);
            return;
        }
        for (PipelineGraphPlanner.Failure failure : plan.failures()) {
            createGraphTerminal(
                    run, failure.definition(), PipelineStageStatus.FAILED, failure.code(), failure.message(), null);
        }
        for (PipelineGraphPlanner.Skip skip : plan.skipped()) {
            createGraphTerminal(run, skip.definition(), PipelineStageStatus.SKIPPED, null, null, skip.reason());
        }
        if (!plan.failures().isEmpty() || !plan.skipped().isEmpty()) {
            driveRun(run);
            return;
        }
        if (!plan.ready().isEmpty()) {
            // Start the whole ready wave, not one stage per tick. canStartGraphStage still enforces
            // maxParallelStages/maxParallelInstances and the per-key admission rules, so the wave stops at
            // the configured width; the rest stays ready for the next tick.
            for (PipelineGraphPlanner.Ready ready : plan.ready()) {
                stageRuns = store.stages(run.tenantId(), run.id());
                long runningKeys = stageRuns.stream()
                        .filter(stage -> stage.rowRole() == PipelineStageRowRole.ATTEMPT
                                && stage.status() == PipelineStageStatus.RUNNING)
                        .map(PipelineStageRun::stageKey)
                        .distinct()
                        .count();
                boolean alreadyCreated = stageRuns.stream()
                        .anyMatch(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                                && stage.stageKey().equals(ready.definition().stageKey()));
                if (ready.attempt() == 1 && alreadyCreated) {
                    continue;
                }
                boolean pipelineBarrier = ready.definition().kind() == PipelineStageKind.APPROVAL
                        && ready.definition().orchestration().approval() != null
                        && ready.definition().orchestration().approval().scope()
                                == PipelineApprovalPolicy.Scope.PIPELINE;
                if (pipelineBarrier && runningKeys > 0) {
                    return;
                }
                aggregates = stageRuns.stream()
                        .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                                && stage.execution().parentStageRunId() == null)
                        .toList();
                if (ready.attempt() > 1) {
                    if (isGraphInstanceStage(ready.definition())) {
                        restartGraphInstanceStage(run, snapshot, ready, aggregates, stageRuns, now);
                    } else {
                        startGraphRetry(run, snapshot, ready, aggregates, stageRuns, now);
                    }
                } else {
                    createGraphStage(run, snapshot, ready, aggregates, stageRuns, now);
                }
                if (pipelineBarrier) {
                    return;
                }
            }
            return;
        }
        if (aggregates.stream().allMatch(PipelineStageRun::isTerminal)
                && aggregates.size() == snapshot.stages().size()) {
            finishRunSummary(run, snapshot, aggregates);
        } else if (plan.stalled()) {
            metrics.graphBlocked("GRAPH_STALLED");
            finishRun(run, PipelineRunStatus.ABNORMAL, "GRAPH_STALLED", "graph has no runnable or waiting stage");
        }
    }

    private void expireGraphQueues(PipelineRun run, List<PipelineStageRun> stageRuns, Instant now) {
        for (PipelineStageRun attempt : stageRuns) {
            if (attempt.rowRole() == PipelineStageRowRole.ATTEMPT
                    && attempt.status() == PipelineStageStatus.QUEUED
                    && attempt.execution().queueExpiresAt() != null
                    && !now.isBefore(attempt.execution().queueExpiresAt())) {
                if (admission != null) {
                    PipelineQueueItem item = admission
                            .findQueueItemForSubject(
                                    attempt.tenantId(), PipelineQueueItem.SubjectType.STAGE, attempt.id())
                            .orElse(null);
                    if (item != null && admission.expireQueueItem(attempt.tenantId(), item.id(), now)) {
                        auditQueue(run, item, "pipeline.queue.expire", "QUEUE_EXPIRED", now);
                    }
                }
                finishStage(
                        run,
                        definition(run, attempt),
                        attempt,
                        PipelineStageStatus.CANCELLED,
                        "QUEUE_EXPIRED",
                        "stage admission queue expired",
                        "QUEUE_EXPIRED");
            }
        }
    }

    private boolean scheduleTimedOutGraphRetries(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> stageRuns, Instant now) {
        boolean scheduled = false;
        for (PipelineStageRun aggregate : stageRuns) {
            if (aggregate.rowRole() != PipelineStageRowRole.AGGREGATE
                    || aggregate.status() != PipelineStageStatus.FAILED
                    || !"TIMEOUT".equals(aggregate.errorCode())
                    || aggregate.nextRetryAt() != null) {
                continue;
            }
            PipelineStageSnapshot definition = definition(snapshot, aggregate.stageKey());
            PipelineStageRun attempt = stageRuns.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.ATTEMPT
                            && aggregate.id().equals(stage.aggregateStageRunId())
                            && stage.currentAttempt() == aggregate.currentAttempt())
                    .findFirst()
                    .orElse(null);
            if (definition == null
                    || attempt == null
                    || !shouldRetryGraph(run, definition, attempt, PipelineStageStatus.FAILED, "TIMEOUT")) {
                continue;
            }
            store.updateStageAggregate(
                    run.tenantId(),
                    aggregate.id(),
                    PipelineStageStatus.QUEUED,
                    null,
                    null,
                    null,
                    aggregate.currentAttempt(),
                    now.plus(retryDelay(definition, aggregate.currentAttempt())),
                    "TIMEOUT",
                    aggregate.execution().outputsJson(),
                    null,
                    now);
            scheduled = true;
        }
        return scheduled;
    }

    private boolean admitGraphQueue(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> stageRuns, Instant now) {
        List<PipelineStageRun> queued = stageRuns.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && stage.status() == PipelineStageStatus.QUEUED)
                .sorted(Comparator.comparingInt(
                                (PipelineStageRun stage) -> stage.execution().priority())
                        .thenComparing(stage -> stage.execution().queuedAt() == null
                                ? stage.createdAt()
                                : stage.execution().queuedAt())
                        .thenComparing(PipelineStageRun::id))
                .toList();
        List<PipelineStageRun> aggregates = stageRuns.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && stage.execution().parentStageRunId() == null)
                .toList();
        Set<UUID> starting = new HashSet<>();
        boolean started = false;
        for (PipelineStageRun aggregate : queued) {
            if (aggregate.nextRetryAt() != null) {
                continue;
            }
            PipelineStageRun attempt = stageRuns.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.ATTEMPT
                            && aggregate.id().equals(stage.aggregateStageRunId())
                            && stage.currentAttempt() == aggregate.currentAttempt())
                    .findFirst()
                    .orElse(null);
            PipelineStageSnapshot definition = definition(snapshot, aggregate.stageKey());
            if (attempt == null || definition == null) {
                continue;
            }
            PipelineStageSnapshot attemptDefinition = instanceDefinition(definition, attempt);
            if (!stageManuallyAdmitted(attempt)
                    && !canStartGraphStage(run, snapshot, attemptDefinition, stageRuns, starting, attempt)) {
                continue;
            }
            Resolved resolved;
            try {
                resolved = resolveGraph(run, attemptDefinition, aggregates);
            } catch (ReferenceGoneException failure) {
                finishStage(
                        run,
                        attemptDefinition,
                        attempt,
                        PipelineStageStatus.FAILED,
                        "REFERENCE_GONE",
                        bounded(failure.getMessage()),
                        null);
                started = true;
                continue;
            }
            startGraphAttempt(run, attemptDefinition, aggregate, attempt, resolved, stageRuns, now, false);
            starting.add(attempt.id());
            started = true;
        }
        return started;
    }

    private void createGraphStage(
            PipelineRun run,
            PipelineDefinitionSnapshot snapshot,
            PipelineGraphPlanner.Ready ready,
            List<PipelineStageRun> aggregates,
            List<PipelineStageRun> stageRuns,
            Instant now) {
        PipelineStageSnapshot definition = ready.definition();
        if (isGraphInstanceStage(definition)) {
            createGraphInstanceStage(run, snapshot, ready, stageRuns, now);
            return;
        }
        if (definition.orchestration().concurrencyKey() != null
                && !definition.orchestration().concurrencyKey().isBlank()
                && graphConcurrencyKey(run, definition) == null) {
            metrics.expressionError();
            createGraphTerminal(
                    run,
                    definition,
                    PipelineStageStatus.FAILED,
                    "EXPRESSION_ERROR",
                    "stage concurrency key could not be resolved",
                    null);
            driveRun(run);
            return;
        }
        Resolved resolved;
        try {
            resolved = resolveGraph(run, definition, aggregates);
        } catch (ReferenceGoneException failure) {
            createGraphTerminal(
                    run, definition, PipelineStageStatus.FAILED, "REFERENCE_GONE", bounded(failure.getMessage()), null);
            driveRun(run);
            return;
        }
        PipelineStageRun aggregate = graphAggregate(run, definition, PipelineStageStatus.QUEUED, null, null, null, now);
        PipelineStageRun attempt = graphAttempt(run, definition, aggregate, resolved, 1, now);
        unitOfWork.run(() -> {
            store.createStage(aggregate, run.fencingToken());
            store.createStage(attempt, run.fencingToken());
            store.setStageGraphState(run.tenantId(), aggregate.id(), ready.conditionResult(), ready.joinResult(), now);
        });
        startGraphAttempt(run, definition, aggregate, attempt, resolved, stageRuns, now);
    }

    private boolean isGraphInstanceStage(PipelineStageSnapshot definition) {
        return definition.orchestration().matrix() != null
                || definition.orchestration().repeat() != null
                || (definition.kind() == PipelineStageKind.SCRIPT
                        && definition.config().agentId() == null
                        && !definition.config().agentIds().isEmpty());
    }

    private void createGraphInstanceStage(
            PipelineRun run,
            PipelineDefinitionSnapshot snapshot,
            PipelineGraphPlanner.Ready ready,
            List<PipelineStageRun> stageRuns,
            Instant now) {
        PipelineStageSnapshot definition = ready.definition();
        PipelineInstancePlan plan;
        try {
            plan = PipelineInstancePlanner.initial(definition, instanceEnvironment(run, snapshot, definition));
        } catch (PipelineLimitExceededException failure) {
            createGraphTerminal(
                    run,
                    definition,
                    PipelineStageStatus.FAILED,
                    "PIPELINE_LIMIT_EXCEEDED",
                    bounded(failure.getMessage()),
                    null);
            driveRun(run);
            return;
        } catch (PipelineConditionInvalidException | PipelineDagDisabledException failure) {
            metrics.expressionError();
            createGraphTerminal(
                    run,
                    definition,
                    PipelineStageStatus.FAILED,
                    "EXPRESSION_ERROR",
                    bounded(failure.getMessage()),
                    null);
            driveRun(run);
            return;
        }
        long existingInstances = stageRuns.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && stage.execution().parentStageRunId() != null)
                .count();
        if (existingInstances + plan.instances().size() > 500) {
            createGraphTerminal(
                    run,
                    definition,
                    PipelineStageStatus.FAILED,
                    "PIPELINE_LIMIT_EXCEEDED",
                    "run instance expansion exceeds 500",
                    null);
            driveRun(run);
            return;
        }
        metrics.matrixInstances(definition.stageKey(), plan.instances().size());
        String planJson;
        try {
            planJson = mapper.writeValueAsString(plan);
        } catch (JacksonException failure) {
            throw new IllegalStateException("instance plan cannot be serialized", failure);
        }
        PipelineStageRun parent =
                graphAggregate(run, definition, PipelineStageStatus.QUEUED, null, null, null, planJson, now);
        List<PipelineStageRun> aggregates = stageRuns.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && stage.execution().parentStageRunId() == null)
                .toList();
        List<PipelineStageRun> createdAggregates = new ArrayList<>();
        List<PipelineStageRun> createdAttempts = new ArrayList<>();
        for (PipelineInstanceSpec spec : plan.instances()) {
            PipelineStageSnapshot instanceDefinition = instanceDefinition(definition, spec);
            Resolved resolved;
            try {
                resolved = resolveGraph(run, instanceDefinition, aggregates);
            } catch (ReferenceGoneException failure) {
                PipelineStageRun failed = graphInstanceAggregate(
                        run,
                        instanceDefinition,
                        parent,
                        spec,
                        PipelineStageStatus.FAILED,
                        "REFERENCE_GONE",
                        bounded(failure.getMessage()),
                        null,
                        now);
                createdAggregates.add(failed);
                continue;
            }
            PipelineStageRun aggregate = graphInstanceAggregate(
                    run, instanceDefinition, parent, spec, PipelineStageStatus.QUEUED, null, null, null, now);
            PipelineStageRun attempt = graphInstanceAttempt(run, instanceDefinition, aggregate, spec, resolved, 1, now);
            createdAggregates.add(aggregate);
            createdAttempts.add(attempt);
        }
        unitOfWork.run(() -> {
            store.createStage(parent, run.fencingToken());
            store.setStageGraphState(run.tenantId(), parent.id(), ready.conditionResult(), ready.joinResult(), now);
            for (PipelineStageRun aggregate : createdAggregates) {
                store.createStage(aggregate, run.fencingToken());
            }
            for (PipelineStageRun attempt : createdAttempts) {
                store.createStage(attempt, run.fencingToken());
            }
        });
        driveRun(run);
    }

    private PipelineInstancePlanner.Environment instanceEnvironment(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, PipelineStageSnapshot stage) {
        Map<String, PipelineStageSnapshot> definitions = new LinkedHashMap<>();
        snapshot.stages().forEach(definition -> definitions.put(definition.stageKey(), definition));
        List<PipelineStageRun> rows = store.stages(run.tenantId(), run.id());
        Map<String, PipelineStageRun> topLevel = new HashMap<>();
        rows.stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE
                        && row.execution().parentStageRunId() == null)
                .forEach(row -> topLevel.put(row.stageKey(), row));
        Map<String, Map<String, Object>> outputs = new HashMap<>();
        Map<String, String> statuses = new HashMap<>();
        Map<String, Integer> attempts = new HashMap<>();
        topLevel.forEach((key, row) -> {
            outputs.put(key, readJsonMap(row.execution().outputsJson()));
            statuses.put(key, row.status().name());
            attempts.put(key, row.currentAttempt());
        });
        Map<String, PipelineParameter> parameters = new LinkedHashMap<>();
        snapshot.options().parameters().forEach(parameter -> parameters.put(parameter.name(), parameter));
        return new PipelineInstancePlanner.Environment(
                parameters,
                graphParameters(run),
                definitions,
                ancestorKeys(snapshot, stage.stageKey()),
                outputs,
                statuses,
                attempts,
                run.id(),
                run.triggerSource(),
                run.execution().chainDepth(),
                clock.instant(),
                java.time.ZoneId.systemDefault(),
                features,
                expressionTimeout);
    }

    private PipelineStageSnapshot instanceDefinition(PipelineStageSnapshot definition, PipelineInstanceSpec spec) {
        return spec.targetKey().isEmpty() ? definition : scriptTargetDefinition(definition, spec.targetKey());
    }

    private PipelineStageSnapshot instanceDefinition(PipelineStageSnapshot definition, PipelineStageRun attempt) {
        return attempt.targetKey().isEmpty() ? definition : scriptTargetDefinition(definition, attempt.targetKey());
    }

    private PipelineStageSnapshot scriptTargetDefinition(PipelineStageSnapshot definition, String targetKey) {
        if (definition.kind() != PipelineStageKind.SCRIPT || targetKey.isEmpty()) {
            return definition;
        }
        PipelineStageConfig config = PipelineStageConfig.script(
                definition.config().scriptId(),
                UUID.fromString(targetKey),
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
                definition.parallelGroup(),
                definition.dependsOn(),
                definition.orchestration());
    }

    private PipelineStageRun graphInstanceAggregate(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun parent,
            PipelineInstanceSpec spec,
            PipelineStageStatus status,
            String code,
            String message,
            String reason,
            Instant now) {
        PipelineStageExecution execution = new PipelineStageExecution(
                spec.instanceKey(),
                spec.instanceIndex(),
                instanceValuesJson(spec),
                definition.orchestration().retry() == null
                        ? 1
                        : definition.orchestration().retry().maxAttempts(),
                1,
                null,
                null,
                PipelineStageRowRole.AGGREGATE,
                null,
                parent.id(),
                null,
                null,
                null,
                "{}",
                graphConcurrencyKey(run, definition, spec.matrixValues(), repeatValues(spec)),
                PipelineQueueState.WAITING,
                run.execution().priority(),
                now,
                now.plusSeconds(queueTtlSeconds(run)),
                null,
                null);
        return new PipelineStageRun(
                UUID.randomUUID(),
                run.tenantId(),
                run.id(),
                null,
                definition.stageKey(),
                0,
                spec.targetKey(),
                null,
                null,
                status,
                definition.configVersion(),
                PipelineJson.writeConfig(definition.config()),
                "{}",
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
                code,
                message,
                reason,
                null,
                null,
                null,
                null,
                null,
                null,
                status.isTerminal() ? now : null,
                now,
                now,
                execution);
    }

    private PipelineStageRun graphInstanceAttempt(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun aggregate,
            PipelineInstanceSpec spec,
            Resolved resolved,
            int attempt,
            Instant now) {
        PipelineStageExecution execution = new PipelineStageExecution(
                spec.instanceKey(),
                spec.instanceIndex(),
                instanceValuesJson(spec),
                aggregate.execution().maxAttempts(),
                attempt,
                null,
                null,
                PipelineStageRowRole.ATTEMPT,
                aggregate.id(),
                aggregate.execution().parentStageRunId(),
                null,
                null,
                null,
                "{}",
                graphConcurrencyKey(run, definition, spec.matrixValues(), repeatValues(spec)),
                PipelineQueueState.WAITING,
                run.execution().priority(),
                now,
                now.plusSeconds(queueTtlSeconds(run)),
                null,
                null);
        return stageAttempt(run, definition, spec.targetKey(), resolved, attempt, now, execution);
    }

    private PipelineStageRun stageAttempt(
            PipelineRun run,
            PipelineStageSnapshot definition,
            String targetKey,
            Resolved resolved,
            int attempt,
            Instant now,
            PipelineStageExecution execution) {
        return new PipelineStageRun(
                UUID.randomUUID(),
                run.tenantId(),
                run.id(),
                null,
                definition.stageKey(),
                attempt,
                targetKey,
                resolved.targetKind(),
                resolved.targetId(),
                PipelineStageStatus.QUEUED,
                definition.configVersion(),
                PipelineJson.writeConfig(definition.config()),
                resolved.json(),
                resolved.upstreamStageRunId(),
                resolved.buildRunId(),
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
                now,
                execution);
    }

    private Map<String, Object> instanceMatrixValues(PipelineStageRun stage) {
        Object values = readJsonMap(stage.execution().matrixValuesJson()).get("matrix");
        if (!(values instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }

    private Map<String, Object> repeatValues(PipelineInstanceSpec spec) {
        Map<String, Object> repeat = new LinkedHashMap<>();
        repeat.put("index", spec.repeatIndex());
        repeat.put("item", spec.repeatItem());
        repeat.put("outputs", List.of());
        return repeat;
    }

    private Map<String, Object> instanceRepeatValues(PipelineStageRun stage) {
        Map<String, Object> values = readJsonMap(stage.execution().matrixValuesJson());
        Map<String, Object> repeat = new LinkedHashMap<>();
        repeat.put("index", values.getOrDefault("repeatIndex", 0));
        repeat.put("item", values.get("repeatItem"));
        repeat.put("outputs", List.of());
        return repeat;
    }

    private String instanceValuesJson(PipelineInstanceSpec spec) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("matrix", spec.matrixValues());
        values.put("repeatIndex", spec.repeatIndex());
        values.put("repeatItem", spec.repeatItem());
        values.put("targetKey", spec.targetKey());
        try {
            return mapper.writeValueAsString(values);
        } catch (JacksonException failure) {
            throw new IllegalStateException("instance values cannot be serialized", failure);
        }
    }

    private void rollupGraphInstances(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> rows, Instant now) {
        for (PipelineStageRun parent : rows) {
            if (parent.rowRole() != PipelineStageRowRole.AGGREGATE
                    || parent.execution().parentStageRunId() != null
                    || parent.isTerminal()) {
                continue;
            }
            PipelineStageSnapshot definition = definition(snapshot, parent.stageKey());
            if (definition == null) {
                continue;
            }
            List<PipelineStageRun> children = rows.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                            && parent.id().equals(stage.execution().parentStageRunId()))
                    .sorted(Comparator.comparingInt(stage -> stage.execution().instanceIndex()))
                    .toList();
            if (children.isEmpty()) {
                if (definition.orchestration().repeat() != null) {
                    boolean whileLoop = definition.orchestration().repeat().mode() == PipelineRepeat.Mode.WHILE;
                    store.updateStageAggregate(
                            run.tenantId(),
                            parent.id(),
                            whileLoop ? PipelineStageStatus.RUNNING : PipelineStageStatus.SKIPPED,
                            null,
                            null,
                            whileLoop ? null : "LOOP_NOT_RUN",
                            1,
                            null,
                            null,
                            "{}",
                            whileLoop ? null : now,
                            now);
                }
                continue;
            }
            if (enforceInstanceFailureThreshold(run, definition, children, now)) {
                continue;
            }
            if (children.stream().anyMatch(stage -> !stage.isTerminal())) {
                if (parent.status() != PipelineStageStatus.RUNNING) {
                    store.updateStageAggregate(
                            run.tenantId(),
                            parent.id(),
                            PipelineStageStatus.RUNNING,
                            null,
                            null,
                            null,
                            children.stream()
                                    .mapToInt(PipelineStageRun::currentAttempt)
                                    .max()
                                    .orElse(1),
                            null,
                            parent.execution().lastFailureCode(),
                            parent.execution().outputsJson(),
                            null,
                            now);
                }
                continue;
            }
            if (definition.orchestration().repeat() != null
                    && definition.orchestration().repeat().mode() == PipelineRepeat.Mode.WHILE
                    && !readInstancePlan(parent).complete()) {
                store.updateStageAggregate(
                        run.tenantId(),
                        parent.id(),
                        PipelineStageStatus.RUNNING,
                        null,
                        null,
                        null,
                        children.stream()
                                .mapToInt(PipelineStageRun::currentAttempt)
                                .max()
                                .orElse(1),
                        null,
                        parent.execution().lastFailureCode(),
                        parent.execution().outputsJson(),
                        null,
                        now);
                continue;
            }
            PipelineStageStatus status = aggregateInstanceStatus(definition, children);
            long existingOutputBytes = rows.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                            && stage.execution().parentStageRunId() == null
                            && !stage.id().equals(parent.id()))
                    .mapToLong(stage ->
                            stage.execution().outputsJson().getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                    .sum();
            String outputs = aggregateInstanceOutputs(definition, children, existingOutputBytes);
            String code = null;
            String message = null;
            String reason = null;
            if (status == PipelineStageStatus.SUCCEEDED && outputs == null) {
                status = PipelineStageStatus.FAILED;
                code = "OUTPUT_INVALID";
                message = "instance output aggregation failed";
            } else if (status == PipelineStageStatus.SKIPPED) {
                reason = "LOOP_NOT_RUN";
            }
            store.updateStageAggregate(
                    run.tenantId(),
                    parent.id(),
                    status,
                    code,
                    message,
                    reason,
                    children.stream()
                            .mapToInt(PipelineStageRun::currentAttempt)
                            .max()
                            .orElse(1),
                    null,
                    code,
                    outputs == null ? parent.execution().outputsJson() : outputs,
                    now,
                    now);
        }
    }

    private boolean enforceInstanceFailureThreshold(
            PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> children, Instant now) {
        PipelineMatrix matrix = definition.orchestration().matrix();
        PipelineRepeat repeat = definition.orchestration().repeat();
        PipelineMatrix.FailureMode mode = matrix != null
                ? matrix.failureMode()
                : repeat != null ? repeat.failureMode() : PipelineMatrix.FailureMode.ALL;
        Integer maxFailures = matrix != null ? matrix.maxFailures() : repeat != null ? repeat.maxFailures() : null;
        if (maxFailures == null && mode == PipelineMatrix.FailureMode.ALL) {
            maxFailures = 1;
        }
        if (maxFailures == null) {
            return false;
        }
        long failures = children.stream()
                .filter(stage ->
                        stage.status() == PipelineStageStatus.FAILED || stage.status() == PipelineStageStatus.PARTIAL)
                .count();
        if (failures < maxFailures) {
            return false;
        }
        boolean changed = false;
        List<PipelineStageRun> rows = store.stages(run.tenantId(), run.id());
        for (PipelineStageRun child : children) {
            if (child.isTerminal()) {
                continue;
            }
            PipelineStageRun attempt = rows.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.ATTEMPT
                            && child.id().equals(stage.aggregateStageRunId())
                            && stage.currentAttempt() == child.currentAttempt())
                    .findFirst()
                    .orElse(null);
            if (attempt != null && attempt.status() == PipelineStageStatus.RUNNING) {
                changed |= store.requestStageCancel(
                        run.tenantId(), attempt.id(), UUID.randomUUID().toString(), now);
            } else if (attempt != null && attempt.status() == PipelineStageStatus.QUEUED) {
                changed |= store.finishStage(
                        run.tenantId(),
                        run.id(),
                        attempt.id(),
                        run.fencingToken(),
                        PipelineStageStatus.CANCELLED,
                        null,
                        null,
                        "INSTANCE_FAILURE_LIMIT",
                        now);
            } else if (attempt == null) {
                changed |= store.updateStageAggregate(
                        run.tenantId(),
                        child.id(),
                        PipelineStageStatus.CANCELLED,
                        null,
                        null,
                        "INSTANCE_FAILURE_LIMIT",
                        child.currentAttempt(),
                        null,
                        child.execution().lastFailureCode(),
                        child.execution().outputsJson(),
                        now,
                        now);
            }
        }
        if (changed) {
            cancellations.dispatch(store.findRun(run.tenantId(), run.id()).orElse(run));
        }
        return changed;
    }

    private static PipelineStageStatus aggregateInstanceStatus(
            PipelineStageSnapshot definition, List<PipelineStageRun> children) {
        if (children.stream().anyMatch(stage -> stage.status() == PipelineStageStatus.ABNORMAL)) {
            return PipelineStageStatus.ABNORMAL;
        }
        PipelineMatrix matrix = definition.orchestration().matrix();
        PipelineRepeat repeat = definition.orchestration().repeat();
        PipelineMatrix.FailureMode mode = matrix != null
                ? matrix.failureMode()
                : repeat != null ? repeat.failureMode() : PipelineMatrix.FailureMode.ALL;
        long successes = children.stream()
                .filter(stage -> stage.status() == PipelineStageStatus.SUCCEEDED)
                .count();
        if (mode == PipelineMatrix.FailureMode.ANY && successes >= 1) {
            return PipelineStageStatus.SUCCEEDED;
        }
        if (mode == PipelineMatrix.FailureMode.QUORUM) {
            int quorum = matrix != null ? matrix.quorum() : repeat.maxFailures() == null ? 1 : repeat.maxFailures();
            if (successes >= quorum) {
                return PipelineStageStatus.SUCCEEDED;
            }
        }
        if (children.stream().anyMatch(stage -> stage.status() == PipelineStageStatus.FAILED)) {
            return PipelineStageStatus.FAILED;
        }
        if (children.stream().anyMatch(stage -> stage.status() == PipelineStageStatus.PARTIAL)) {
            return PipelineStageStatus.PARTIAL;
        }
        if (children.stream().allMatch(stage -> stage.status() == PipelineStageStatus.CANCELLED)) {
            return PipelineStageStatus.CANCELLED;
        }
        if (children.stream().allMatch(stage -> stage.status() == PipelineStageStatus.SKIPPED)) {
            return PipelineStageStatus.SKIPPED;
        }
        return PipelineStageStatus.SUCCEEDED;
    }

    private String aggregateInstanceOutputs(
            PipelineStageSnapshot definition, List<PipelineStageRun> children, long existingOutputBytes) {
        if (definition.orchestration().outputs().isEmpty()) {
            return "{}";
        }
        Map<String, Object> result = new LinkedHashMap<>();
        long total = existingOutputBytes;
        for (PipelineOutput output : definition.orchestration().outputs()) {
            List<Map<String, Object>> values = children.stream()
                    .filter(stage -> stage.status() == PipelineStageStatus.SUCCEEDED)
                    .map(stage -> readJsonMap(stage.execution().outputsJson()))
                    .filter(map -> map.get(output.name()) != null)
                    .toList();
            PipelineMatrix.Collect collect = effectiveCollect(definition, output);
            Object value = switch (collect) {
                case LIST -> values.stream().map(map -> map.get(output.name())).toList();
                case MAP -> {
                    Map<String, Object> map = new LinkedHashMap<>();
                    for (int index = 0; index < children.size(); index++) {
                        PipelineStageRun child = children.get(index);
                        if (child.status() == PipelineStageStatus.SUCCEEDED
                                && readJsonMap(child.execution().outputsJson()).get(output.name()) != null) {
                            map.put(
                                    child.execution().instanceKey(),
                                    readJsonMap(child.execution().outputsJson()).get(output.name()));
                        }
                    }
                    yield Collections.unmodifiableMap(map);
                }
                case FIRST -> values.isEmpty() ? null : values.getFirst().get(output.name());
            };
            if (value == null) {
                return null;
            }
            if (collect == PipelineMatrix.Collect.FIRST && !matchesOutputType(output.type(), value)) {
                return null;
            }
            if (collect != PipelineMatrix.Collect.FIRST && output.type() != PipelineParameter.Type.JSON) {
                return null;
            }
            String json = writeJson(value);
            long bytes = json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if (bytes > 64 * 1024 || total + bytes > 1024 * 1024) {
                return null;
            }
            total += bytes;
            result.put(output.name(), value);
        }
        return writeJson(result);
    }

    private PipelineMatrix.Collect effectiveCollect(PipelineStageSnapshot definition, PipelineOutput output) {
        if (output.collect() == PipelineMatrix.Collect.FIRST || output.collect() == PipelineMatrix.Collect.MAP) {
            return output.collect();
        }
        PipelineRepeat repeat = definition.orchestration().repeat();
        if (repeat != null && repeat.collect() != null) {
            String selected = repeat.collect().startsWith("outputs.")
                    ? repeat.collect().substring("outputs.".length())
                    : repeat.collect();
            if (selected.equals(output.name())) {
                return PipelineMatrix.Collect.LIST;
            }
        }
        PipelineMatrix matrix = definition.orchestration().matrix();
        return matrix == null ? PipelineMatrix.Collect.LIST : matrix.collect();
    }

    private boolean advanceGraphLoops(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> rows, Instant now) {
        boolean changed = false;
        for (PipelineStageRun parent : rows) {
            if (parent.rowRole() != PipelineStageRowRole.AGGREGATE
                    || parent.execution().parentStageRunId() != null
                    || parent.isTerminal()) {
                continue;
            }
            PipelineStageSnapshot definition = definition(snapshot, parent.stageKey());
            PipelineRepeat repeat =
                    definition == null ? null : definition.orchestration().repeat();
            if (repeat == null || repeat.mode() != PipelineRepeat.Mode.WHILE) {
                continue;
            }
            PipelineInstancePlan plan = readInstancePlan(parent);
            if (plan.complete()) {
                continue;
            }
            List<PipelineStageRun> children = rows.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                            && parent.id().equals(stage.execution().parentStageRunId()))
                    .toList();
            if (children.stream().anyMatch(stage -> !stage.isTerminal())) {
                continue;
            }
            Map<String, Map<String, Object>> outputs = new HashMap<>();
            children.forEach(child -> outputs.put(
                    child.execution().instanceKey(),
                    readJsonMap(child.execution().outputsJson())));
            int nextIndex = plan.instances().stream()
                            .mapToInt(PipelineInstanceSpec::instanceIndex)
                            .max()
                            .orElse(-1)
                    + 1;
            Optional<PipelineInstanceSpec> next = PipelineInstancePlanner.nextWhile(
                    definition,
                    plan,
                    plan.instances(),
                    outputs,
                    nextIndex,
                    instanceEnvironment(run, snapshot, definition));
            long runInstances = rows.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                            && stage.execution().parentStageRunId() != null)
                    .count();
            if (next.isPresent() && runInstances >= 500) {
                store.updateStageAggregate(
                        run.tenantId(),
                        parent.id(),
                        PipelineStageStatus.FAILED,
                        "PIPELINE_LIMIT_EXCEEDED",
                        "run instance expansion exceeds 500",
                        null,
                        parent.currentAttempt(),
                        null,
                        null,
                        parent.execution().outputsJson(),
                        now,
                        now);
                changed = true;
                continue;
            }
            if (next.isPresent()) {
                createGraphInstanceRows(run, parent, definition, List.of(next.orElseThrow()), now);
                plan = new PipelineInstancePlan(plan.bases(), append(plan.instances(), next.orElseThrow()), false);
                store.setStageInstancePlan(run.tenantId(), parent.id(), writeInstancePlan(plan), now);
                changed = true;
                continue;
            }
            List<PipelineInstanceSpec> skipped = new ArrayList<>();
            for (PipelineInstanceSpec base : plan.bases()) {
                int last = plan.instances().stream()
                        .filter(spec -> spec.baseKey().equals(base.baseKey()))
                        .mapToInt(PipelineInstanceSpec::repeatIndex)
                        .max()
                        .orElse(-1);
                for (int index = last + 1; index < repeat.maxIterations(); index++) {
                    skipped.add(PipelineInstancePlanner.skipped(
                            base, plan.instances().size() + skipped.size(), index, null));
                }
            }
            if (plan.instances().size() + skipped.size() > 100 || runInstances + skipped.size() > 500) {
                store.updateStageAggregate(
                        run.tenantId(),
                        parent.id(),
                        PipelineStageStatus.FAILED,
                        "PIPELINE_LIMIT_EXCEEDED",
                        "loop expansion exceeds the stage or run instance limit",
                        null,
                        parent.currentAttempt(),
                        null,
                        null,
                        parent.execution().outputsJson(),
                        now,
                        now);
                changed = true;
                continue;
            }
            if (!skipped.isEmpty()) {
                createSkippedGraphInstances(run, parent, definition, skipped, now);
            }
            plan = new PipelineInstancePlan(plan.bases(), append(plan.instances(), skipped), true);
            store.setStageInstancePlan(run.tenantId(), parent.id(), writeInstancePlan(plan), now);
            changed = true;
        }
        return changed;
    }

    private boolean startDueGraphInstanceRetries(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> rows, Instant now) {
        boolean changed = false;
        for (PipelineStageRun aggregate : rows) {
            if (aggregate.rowRole() != PipelineStageRowRole.AGGREGATE
                    || aggregate.execution().parentStageRunId() == null
                    || aggregate.status() != PipelineStageStatus.QUEUED
                    || aggregate.nextRetryAt() == null
                    || now.isBefore(aggregate.nextRetryAt())) {
                continue;
            }
            PipelineStageRun parent = rows.stream()
                    .filter(stage -> stage.id().equals(aggregate.execution().parentStageRunId()))
                    .findFirst()
                    .orElse(null);
            PipelineStageSnapshot definition = definition(snapshot, aggregate.stageKey());
            if (parent == null || definition == null) {
                continue;
            }
            PipelineInstancePlan plan = readInstancePlan(parent);
            PipelineInstanceSpec spec = plan.instances().stream()
                    .filter(item ->
                            item.instanceKey().equals(aggregate.execution().instanceKey()))
                    .findFirst()
                    .orElse(null);
            if (spec == null) {
                continue;
            }
            PipelineStageSnapshot attemptDefinition = instanceDefinition(definition, spec);
            Resolved resolved;
            try {
                resolved = resolveGraph(run, attemptDefinition, topLevelAggregates(rows));
            } catch (ReferenceGoneException failure) {
                store.updateStageAggregate(
                        run.tenantId(),
                        aggregate.id(),
                        PipelineStageStatus.FAILED,
                        "REFERENCE_GONE",
                        bounded(failure.getMessage()),
                        null,
                        aggregate.currentAttempt(),
                        null,
                        "REFERENCE_GONE",
                        aggregate.execution().outputsJson(),
                        now,
                        now);
                changed = true;
                continue;
            }
            int attempt = aggregate.currentAttempt() + 1;
            PipelineStageRun row =
                    graphInstanceAttempt(run, attemptDefinition, aggregate, spec, resolved, attempt, now);
            unitOfWork.run(() -> {
                store.createStage(row, run.fencingToken());
                store.updateStageAggregate(
                        run.tenantId(),
                        aggregate.id(),
                        PipelineStageStatus.QUEUED,
                        null,
                        null,
                        null,
                        attempt,
                        null,
                        aggregate.execution().lastFailureCode(),
                        aggregate.execution().outputsJson(),
                        null,
                        now);
            });
            changed = true;
        }
        return changed;
    }

    private void createGraphInstanceRows(
            PipelineRun run,
            PipelineStageRun parent,
            PipelineStageSnapshot definition,
            List<PipelineInstanceSpec> specs,
            Instant now) {
        List<PipelineStageRun> aggregates = new ArrayList<>();
        List<PipelineStageRun> attempts = new ArrayList<>();
        for (PipelineInstanceSpec spec : specs) {
            PipelineStageSnapshot instanceDefinition = instanceDefinition(definition, spec);
            Resolved resolved;
            try {
                resolved = resolveGraph(
                        run, instanceDefinition, topLevelAggregates(store.stages(run.tenantId(), run.id())));
            } catch (ReferenceGoneException failure) {
                aggregates.add(graphInstanceAggregate(
                        run,
                        instanceDefinition,
                        parent,
                        spec,
                        PipelineStageStatus.FAILED,
                        "REFERENCE_GONE",
                        bounded(failure.getMessage()),
                        null,
                        now));
                continue;
            }
            PipelineStageRun aggregate = graphInstanceAggregate(
                    run, instanceDefinition, parent, spec, PipelineStageStatus.QUEUED, null, null, null, now);
            aggregates.add(aggregate);
            attempts.add(graphInstanceAttempt(run, instanceDefinition, aggregate, spec, resolved, 1, now));
        }
        unitOfWork.run(() -> {
            for (PipelineStageRun aggregate : aggregates) {
                store.createStage(aggregate, run.fencingToken());
            }
            for (PipelineStageRun attempt : attempts) {
                store.createStage(attempt, run.fencingToken());
            }
        });
        if (definition.orchestration().repeat() != null) {
            for (PipelineInstanceSpec ignored : specs) {
                metrics.loopIteration(definition.stageKey());
            }
        }
    }

    private void createSkippedGraphInstances(
            PipelineRun run,
            PipelineStageRun parent,
            PipelineStageSnapshot definition,
            List<PipelineInstanceSpec> specs,
            Instant now) {
        unitOfWork.run(() -> {
            for (PipelineInstanceSpec spec : specs) {
                store.createStage(
                        graphInstanceAggregate(
                                run,
                                definition,
                                parent,
                                spec,
                                PipelineStageStatus.SKIPPED,
                                null,
                                null,
                                "LOOP_NOT_RUN",
                                now),
                        run.fencingToken());
            }
        });
    }

    private List<PipelineStageRun> topLevelAggregates(List<PipelineStageRun> rows) {
        return rows.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && stage.execution().parentStageRunId() == null)
                .toList();
    }

    private PipelineInstancePlan readInstancePlan(PipelineStageRun parent) {
        try {
            return mapper.readValue(parent.execution().matrixValuesJson(), PipelineInstancePlan.class);
        } catch (JacksonException failure) {
            throw new IllegalStateException("stored pipeline instance plan is invalid", failure);
        }
    }

    private String writeInstancePlan(PipelineInstancePlan plan) {
        try {
            return mapper.writeValueAsString(plan);
        } catch (JacksonException failure) {
            throw new IllegalStateException("pipeline instance plan cannot be serialized", failure);
        }
    }

    private static List<PipelineInstanceSpec> append(List<PipelineInstanceSpec> values, PipelineInstanceSpec value) {
        List<PipelineInstanceSpec> result = new ArrayList<>(values);
        result.add(value);
        return List.copyOf(result);
    }

    private static List<PipelineInstanceSpec> append(
            List<PipelineInstanceSpec> values, List<PipelineInstanceSpec> additions) {
        List<PipelineInstanceSpec> result = new ArrayList<>(values);
        result.addAll(additions);
        return List.copyOf(result);
    }

    private void restartGraphInstanceStage(
            PipelineRun run,
            PipelineDefinitionSnapshot snapshot,
            PipelineGraphPlanner.Ready ready,
            List<PipelineStageRun> aggregates,
            List<PipelineStageRun> rows,
            Instant now) {
        PipelineStageRun parent = aggregates.stream()
                .filter(stage -> stage.stageKey().equals(ready.definition().stageKey()))
                .findFirst()
                .orElseThrow();
        PipelineInstancePlan plan = readInstancePlan(parent);
        List<PipelineStageRun> attempts = new ArrayList<>();
        Map<UUID, Integer> attemptNumbers = new HashMap<>();
        for (PipelineInstanceSpec spec : plan.instances()) {
            PipelineStageRun aggregate = rows.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                            && parent.id().equals(stage.execution().parentStageRunId())
                            && spec.instanceKey().equals(stage.execution().instanceKey()))
                    .findFirst()
                    .orElse(null);
            if (aggregate == null) {
                continue;
            }
            PipelineStageSnapshot definition = instanceDefinition(ready.definition(), spec);
            Resolved resolved;
            try {
                resolved = resolveGraph(run, definition, aggregates);
            } catch (ReferenceGoneException failure) {
                store.updateStageAggregate(
                        run.tenantId(),
                        aggregate.id(),
                        PipelineStageStatus.FAILED,
                        "REFERENCE_GONE",
                        bounded(failure.getMessage()),
                        null,
                        aggregate.currentAttempt() + 1,
                        null,
                        "REFERENCE_GONE",
                        "{}",
                        now,
                        now);
                continue;
            }
            int attempt = aggregate.currentAttempt() + 1;
            attempts.add(graphInstanceAttempt(run, definition, aggregate, spec, resolved, attempt, now));
            attemptNumbers.put(aggregate.id(), attempt);
        }
        unitOfWork.run(() -> {
            for (PipelineStageRun attempt : attempts) {
                store.createStage(attempt, run.fencingToken());
                store.updateStageAggregate(
                        run.tenantId(),
                        attempt.aggregateStageRunId(),
                        PipelineStageStatus.QUEUED,
                        null,
                        null,
                        null,
                        attemptNumbers.get(attempt.aggregateStageRunId()),
                        null,
                        null,
                        "{}",
                        null,
                        now);
            }
            store.updateStageAggregate(
                    run.tenantId(),
                    parent.id(),
                    PipelineStageStatus.RUNNING,
                    null,
                    null,
                    null,
                    ready.attempt(),
                    null,
                    null,
                    "{}",
                    null,
                    now);
            store.setStageInstancePlan(
                    run.tenantId(),
                    parent.id(),
                    writeInstancePlan(new PipelineInstancePlan(plan.bases(), plan.instances(), false)),
                    now);
        });
        driveRun(run);
    }

    private void startGraphRetry(
            PipelineRun run,
            PipelineDefinitionSnapshot snapshot,
            PipelineGraphPlanner.Ready ready,
            List<PipelineStageRun> aggregates,
            List<PipelineStageRun> stageRuns,
            Instant now) {
        PipelineStageRun aggregate = aggregates.stream()
                .filter(stage -> stage.stageKey().equals(ready.definition().stageKey()))
                .findFirst()
                .orElseThrow();
        Resolved resolved;
        try {
            resolved = resolve(run, ready.definition(), aggregates);
        } catch (RuntimeException failure) {
            finishStage(
                    run,
                    ready.definition(),
                    aggregate,
                    PipelineStageStatus.FAILED,
                    "REFERENCE_GONE",
                    bounded(failure.getMessage()),
                    null);
            return;
        }
        PipelineStageRun attempt = graphAttempt(run, ready.definition(), aggregate, resolved, ready.attempt(), now);
        unitOfWork.run(() -> {
            store.createStage(attempt, run.fencingToken());
            store.updateStageAggregate(
                    run.tenantId(),
                    aggregate.id(),
                    PipelineStageStatus.QUEUED,
                    null,
                    null,
                    null,
                    ready.attempt(),
                    null,
                    aggregate.execution().lastFailureCode(),
                    aggregate.execution().outputsJson(),
                    null,
                    now);
        });
        startGraphAttempt(run, ready.definition(), aggregate, attempt, resolved, stageRuns, now);
    }

    private void startGraphAttempt(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun aggregate,
            PipelineStageRun attempt,
            Resolved resolved,
            List<PipelineStageRun> stageRuns,
            Instant now) {
        startGraphAttempt(run, definition, aggregate, attempt, resolved, stageRuns, now, true);
    }

    private void startGraphAttempt(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun aggregate,
            PipelineStageRun attempt,
            Resolved resolved,
            List<PipelineStageRun> stageRuns,
            Instant now,
            boolean advance) {
        PipelineQueueItem priorQueueItem = stageQueueItem(attempt);
        boolean manuallyAdmitted = priorQueueItem != null && priorQueueItem.state() == PipelineQueueItem.State.ADMITTED;
        boolean capacityAvailable = manuallyAdmitted
                || canStartGraphStage(run, definitionSnapshot(run), definition, stageRuns, Set.of(), attempt);
        if (!capacityAvailable) {
            applyStageLimitPolicy(run, definition, aggregate, attempt, now);
            return;
        }
        String lockKey = attempt.execution().concurrencyKey() == null
                        || attempt.execution().concurrencyKey().isBlank()
                ? "stage:" + attempt.stageKey()
                : attempt.execution().concurrencyKey();
        boolean started = unitOfWork.run(() -> {
            if (admission != null) {
                admission.lockAdmission(run.tenantId());
                if (!manuallyAdmitted && !stageCapacityAvailable(run)) {
                    return false;
                }
                ensureStageQueueItem(run, attempt, now);
            }
            PipelineQueueItem queueItem = stageQueueItem(attempt);
            boolean automaticAdmission = queueItem != null && queueItem.state() != PipelineQueueItem.State.ADMITTED;
            if (!admitStageQueueItem(attempt, now)) {
                return false;
            }
            if (admission != null
                    && lockKey != null
                    && !lockKey.isBlank()
                    && !admission.acquireResourceLock(
                            run.tenantId(),
                            lockKey,
                            PipelineQueueItem.SubjectType.STAGE,
                            attempt.id(),
                            stageHolderLimit(run),
                            now)) {
                return false;
            }
            if (!store.startStage(
                    run.tenantId(),
                    attempt.id(),
                    run.fencingToken(),
                    now,
                    now.plusSeconds(definition.timeoutSeconds()))) {
                if (admission != null && lockKey != null && !lockKey.isBlank()) {
                    admission.releaseResourceLock(run.tenantId(), lockKey, attempt.id(), now);
                }
                throw new IllegalStateException("graph attempt could not start under the current lease");
            }
            store.updateStageAggregate(
                    run.tenantId(),
                    aggregate.id(),
                    PipelineStageStatus.RUNNING,
                    null,
                    null,
                    null,
                    attempt.currentAttempt(),
                    null,
                    aggregate.execution().lastFailureCode(),
                    aggregate.execution().outputsJson(),
                    null,
                    now);
            if (automaticAdmission && queueItem != null) {
                auditQueue(run, queueItem, "pipeline.queue.admit", "ADMITTED", now);
            }
            return true;
        });
        if (!started) {
            applyStageLimitPolicy(run, definition, aggregate, attempt, now);
            return;
        }
        if (priorQueueItem != null && priorQueueItem.state() != PipelineQueueItem.State.ADMITTED) {
            metrics.queueWaited(Duration.between(priorQueueItem.queuedAt(), now));
        }
        try (MDC.MDCCloseable stageRunId =
                        MDC.putCloseable("stageRunId", attempt.id().toString());
                MDC.MDCCloseable attemptNo = MDC.putCloseable("attempt", Integer.toString(attempt.currentAttempt()));
                MDC.MDCCloseable instanceKey =
                        MDC.putCloseable("instanceKey", attempt.execution().instanceKey())) {
            executeObserved(run, definition, attempt, resolved, advance);
        }
        if (advance) {
            driveRun(run);
        }
    }

    private void executeObserved(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun attempt,
            Resolved resolved,
            boolean advance) {
        if (observations == null) {
            execute(run, definition, attempt, resolved, advance);
            return;
        }
        Observation observation = Observation.createNotStarted("pipeline.stage", observations)
                .lowCardinalityKeyValue("kind", definition.kind().name())
                .lowCardinalityKeyValue("stage", definition.stageKey())
                .lowCardinalityKeyValue("attempt", Integer.toString(attempt.currentAttempt()));
        /*
         * Start explicitly before opening the scope. Relying on openScope() to start a not-started observation
         * leaves the meter handler without its Timer.Sample in some nested-observation paths, and onStop then
         * fails the whole sweep with "Context does not have an entry for key [Timer$Sample]" - which stopped a
         * retried stage from ever being advanced.
         */
        observation.start();
        try (Observation.Scope scope = observation.openScope()) {
            execute(run, definition, attempt, resolved, advance);
        } finally {
            observation.stop();
        }
    }

    private void applyStageLimitPolicy(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun aggregate,
            PipelineStageRun attempt,
            Instant now) {
        PipelineConcurrency concurrency = runConcurrency(run);
        PipelineConcurrency.OnLimit onLimit =
                concurrency == null ? PipelineConcurrency.OnLimit.QUEUE : concurrency.onLimit();
        if (onLimit == PipelineConcurrency.OnLimit.SKIP) {
            finishStage(run, definition, attempt, PipelineStageStatus.SKIPPED, null, null, "QUEUE_SKIPPED");
        } else if (onLimit == PipelineConcurrency.OnLimit.FAIL) {
            finishStage(
                    run,
                    definition,
                    attempt,
                    PipelineStageStatus.FAILED,
                    "PIPELINE_CONCURRENCY_LIMIT",
                    "stage admission limit reached",
                    "PIPELINE_CONCURRENCY_LIMIT");
        } else {
            queueGraphAttempt(run, aggregate, attempt, now);
        }
    }

    private void queueGraphAttempt(PipelineRun run, PipelineStageRun aggregate, PipelineStageRun attempt, Instant now) {
        boolean queued = unitOfWork.run(() -> {
            if (admission != null) {
                admission.lockAdmission(run.tenantId());
                if (admission.countWaitingQueueItems(run.tenantId()) >= queueMaxDepth) {
                    return false;
                }
            }
            ensureStageQueueItem(run, attempt, now);
            store.queueStage(
                    run.tenantId(),
                    attempt.id(),
                    PipelineQueueState.WAITING,
                    now,
                    now.plusSeconds(queueTtlSeconds(run)),
                    UUID.randomUUID().toString(),
                    now.plusSeconds(30),
                    now);
            store.updateStageAggregate(
                    run.tenantId(),
                    aggregate.id(),
                    PipelineStageStatus.QUEUED,
                    null,
                    null,
                    null,
                    attempt.currentAttempt(),
                    null,
                    aggregate.execution().lastFailureCode(),
                    aggregate.execution().outputsJson(),
                    null,
                    now);
            return true;
        });
        if (!queued) {
            finishStage(
                    run,
                    definition(run, attempt),
                    attempt,
                    PipelineStageStatus.FAILED,
                    "PIPELINE_QUEUE_FULL",
                    "tenant pipeline queue is full",
                    "PIPELINE_QUEUE_FULL");
            return;
        }
        if (admission != null) {
            metrics.queueDepth(run.tenantId(), admission.countWaitingQueueItems(run.tenantId()));
        }
    }

    private boolean canStartGraphStage(
            PipelineRun run,
            PipelineDefinitionSnapshot snapshot,
            PipelineStageSnapshot definition,
            List<PipelineStageRun> stageRuns) {
        return canStartGraphStage(run, snapshot, definition, stageRuns, Set.of());
    }

    private boolean canStartGraphStage(
            PipelineRun run,
            PipelineDefinitionSnapshot snapshot,
            PipelineStageSnapshot definition,
            List<PipelineStageRun> stageRuns,
            Set<UUID> starting) {
        return canStartGraphStage(run, snapshot, definition, stageRuns, starting, null);
    }

    private boolean canStartGraphStage(
            PipelineRun run,
            PipelineDefinitionSnapshot snapshot,
            PipelineStageSnapshot definition,
            List<PipelineStageRun> stageRuns,
            Set<UUID> starting,
            PipelineStageRun instance) {
        List<PipelineStageRun> running = stageRuns.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.ATTEMPT
                        && (stage.status() == PipelineStageStatus.RUNNING || starting.contains(stage.id())))
                .toList();
        long runningKeys =
                running.stream().map(PipelineStageRun::stageKey).distinct().count();
        if (runningKeys >= snapshot.options().maxParallelStages()) {
            return false;
        }
        long runningInstances = running.stream()
                .filter(stage -> stage.execution().parentStageRunId() != null)
                .count();
        if (runningInstances >= snapshot.options().maxParallelInstances()) {
            return false;
        }
        if (definition.orchestration().repeat() != null
                && running.stream()
                                .filter(stage -> stage.stageKey().equals(definition.stageKey()))
                                .count()
                        >= definition.orchestration().repeat().maxParallel()) {
            return false;
        }
        if (!stageCapacityAvailable(run)) {
            return false;
        }
        String key = instance == null
                ? graphConcurrencyKey(run, definition)
                : graphConcurrencyKey(run, definition, instanceMatrixValues(instance), instanceRepeatValues(instance));
        if (key != null) {
            return running.stream()
                    .noneMatch(stage -> key.equals(stage.execution().concurrencyKey()));
        }
        return true;
    }

    private boolean applyDependencyActions(
            PipelineRun run,
            PipelineDefinitionSnapshot snapshot,
            List<PipelineGraphPlanner.DependencyAction> actions,
            Instant now) {
        for (PipelineGraphPlanner.DependencyAction action : actions) {
            PipelineStageSnapshot definition = action.definition();
            List<PipelineStageRun> rows = store.stages(run.tenantId(), run.id());
            PipelineStageRun aggregate = rows.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                            && stage.stageKey().equals(definition.stageKey())
                            && stage.execution().parentStageRunId() == null)
                    .findFirst()
                    .orElse(null);
            if (aggregate == null) {
                createGraphTerminal(
                        run,
                        definition,
                        action.cancel() ? PipelineStageStatus.CANCELLED : PipelineStageStatus.SKIPPED,
                        null,
                        null,
                        action.reason());
                return true;
            }
            if (aggregate.isTerminal()) {
                continue;
            }
            PipelineStageRun attempt = rows.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.ATTEMPT
                            && aggregate.id().equals(stage.aggregateStageRunId())
                            && stage.currentAttempt() == aggregate.currentAttempt())
                    .findFirst()
                    .orElse(null);
            if (attempt != null && attempt.status() == PipelineStageStatus.RUNNING && action.cancel()) {
                if (store.requestStageCancel(
                        run.tenantId(), attempt.id(), UUID.randomUUID().toString(), now)) {
                    cancellations.dispatch(
                            store.findRun(run.tenantId(), run.id()).orElse(run));
                    return true;
                }
            } else if (attempt != null
                    && (attempt.status() == PipelineStageStatus.QUEUED
                            || attempt.status() == PipelineStageStatus.WAITING_APPROVAL)) {
                PipelineStageStatus status =
                        action.cancel() ? PipelineStageStatus.CANCELLED : PipelineStageStatus.SKIPPED;
                finishStage(run, definition, attempt, status, null, null, action.reason());
                return true;
            } else if (attempt == null) {
                PipelineStageStatus status =
                        action.cancel() ? PipelineStageStatus.CANCELLED : PipelineStageStatus.SKIPPED;
                if (store.updateStageAggregate(
                        run.tenantId(),
                        aggregate.id(),
                        status,
                        null,
                        null,
                        action.reason(),
                        aggregate.currentAttempt(),
                        null,
                        aggregate.execution().lastFailureCode(),
                        aggregate.execution().outputsJson(),
                        now,
                        now)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void createGraphTerminal(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageStatus status,
            String code,
            String message,
            String reason) {
        List<PipelineStageRun> rows = store.stages(run.tenantId(), run.id());
        PipelineStageRun existing = rows.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && stage.execution().parentStageRunId() == null
                        && stage.stageKey().equals(definition.stageKey()))
                .findFirst()
                .orElse(null);
        if (existing != null) {
            if (existing.status() == PipelineStageStatus.PENDING) {
                store.updateStageAggregate(
                        run.tenantId(),
                        existing.id(),
                        status,
                        code,
                        message,
                        reason,
                        existing.currentAttempt(),
                        null,
                        code,
                        "{}",
                        clock.instant(),
                        clock.instant());
            }
            return;
        }
        Instant now = clock.instant();
        PipelineStageRun aggregate = graphAggregate(run, definition, status, code, message, reason, now);
        unitOfWork.run(() -> store.createStage(aggregate, run.fencingToken()));
    }

    private PipelineStageRun graphAggregate(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageStatus status,
            String code,
            String message,
            String reason,
            Instant now) {
        return graphAggregate(run, definition, status, code, message, reason, "{}", now);
    }

    private PipelineStageRun graphAggregate(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageStatus status,
            String code,
            String message,
            String reason,
            String matrixValuesJson,
            Instant now) {
        return new PipelineStageRun(
                UUID.randomUUID(),
                run.tenantId(),
                run.id(),
                null,
                definition.stageKey(),
                0,
                "",
                null,
                null,
                status,
                definition.configVersion(),
                PipelineJson.writeConfig(definition.config()),
                "{}",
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
                code,
                message,
                reason,
                null,
                null,
                null,
                null,
                null,
                null,
                status.isTerminal() ? now : null,
                now,
                now,
                PipelineStageExecution.aggregate(
                        definition.orchestration().retry() == null
                                ? 1
                                : definition.orchestration().retry().maxAttempts(),
                        graphConcurrencyKey(run, definition),
                        matrixValuesJson));
    }

    private PipelineStageRun graphAttempt(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun aggregate,
            Resolved resolved,
            int attempt,
            Instant now) {
        PipelineStageExecution execution = new PipelineStageExecution(
                "",
                0,
                "{}",
                aggregate.execution().maxAttempts(),
                attempt,
                null,
                null,
                PipelineStageRowRole.ATTEMPT,
                aggregate.id(),
                null,
                null,
                null,
                null,
                "{}",
                graphConcurrencyKey(run, definition),
                PipelineQueueState.WAITING,
                run.execution().priority(),
                now,
                now.plusSeconds(queueTtlSeconds(run)),
                null,
                null);
        return stageAttempt(run, definition, "", resolved, attempt, now, execution);
    }

    private Map<String, Object> graphParameters(PipelineRun run) {
        try {
            return mapper.readValue(run.execution().parametersJson(), Map.class);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("stored pipeline parameters are invalid", failure);
        }
    }

    private Map<String, Map<String, Object>> graphOutputs(List<PipelineStageRun> aggregates) {
        Map<String, Map<String, Object>> outputs = new LinkedHashMap<>();
        for (PipelineStageRun aggregate : aggregates) {
            if (aggregate.execution().parentStageRunId() != null) {
                continue;
            }
            try {
                outputs.put(
                        aggregate.stageKey(),
                        mapper.readValue(aggregate.execution().outputsJson(), Map.class));
            } catch (RuntimeException _) {
                outputs.put(aggregate.stageKey(), Map.of());
            }
        }
        return outputs;
    }

    private String graphConcurrencyKey(PipelineRun run, PipelineStageSnapshot definition) {
        return graphConcurrencyKey(run, definition, Map.of(), Map.of());
    }

    private String graphConcurrencyKey(
            PipelineRun run, PipelineStageSnapshot definition, Map<String, Object> matrix, Map<String, Object> repeat) {
        String template = definition.orchestration().concurrencyKey();
        if (template == null || template.isBlank()) {
            return null;
        }
        String key = template;
        Map<String, Object> parameters = graphParameters(run);
        for (Map.Entry<String, Object> entry : parameters.entrySet()) {
            key = key.replace("${params." + entry.getKey() + "}", String.valueOf(entry.getValue()));
        }
        for (Map.Entry<String, Object> entry : matrix.entrySet()) {
            key = key.replace("${matrix." + entry.getKey() + "}", String.valueOf(entry.getValue()));
        }
        key = key.replace("${repeat.index}", String.valueOf(repeat.getOrDefault("index", 0)));
        if (repeat.get("item") != null) {
            key = key.replace("${repeat.item}", String.valueOf(repeat.get("item")));
        }
        return key.contains("${") ? null : key;
    }

    private PipelineStageSnapshot definition(PipelineDefinitionSnapshot snapshot, String stageKey) {
        return snapshot.stages().stream()
                .filter(definition -> definition.stageKey().equals(stageKey))
                .findFirst()
                .orElse(null);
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
        if (store.stages(run.tenantId(), run.id()).stream()
                .anyMatch(stage -> stage.stageKey().equals(definition.stageKey())
                        && stage.targetKey().isEmpty())) {
            return;
        }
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
                case PIPELINE -> startSubPipeline(run, definition, stage);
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
                    boolean branch = definition.orchestration().approval() != null
                            && definition.orchestration().approval().scope() == PipelineApprovalPolicy.Scope.BRANCH;
                    unitOfWork.run(() -> {
                        approvals.create(approval, run.fencingToken());
                        boolean waiting = branch
                                ? store.waitStageApproval(
                                        run.tenantId(), run.id(), stage.id(), run.fencingToken(), deadline, now)
                                : store.pauseForApproval(
                                        run.tenantId(),
                                        run.id(),
                                        stage.id(),
                                        run.fencingToken(),
                                        deadline,
                                        deadline.plus(APPROVAL_LEASE_GRACE),
                                        now);
                        if (!waiting) {
                            throw new IllegalStateException("approval stage could not wait under the current lease");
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
            case PIPELINE -> observeSubPipeline(run, definition, stage);
            case APPROVAL -> {
                if (approvals.find(run.tenantId(), stage.id()).isEmpty()) {
                    execute(run, definition, stage, resolve(run, definition, store.stages(run.tenantId(), run.id())));
                }
            }
        }
    }

    private void startSubPipeline(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
        PipelineSubPipeline call = definition.orchestration().pipeline();
        if (call == null || runPipelines == null) {
            finishStage(
                    run,
                    definition,
                    stage,
                    PipelineStageStatus.FAILED,
                    "SUBPIPELINE_DISABLED",
                    "sub-pipelines are not configured",
                    null);
            return;
        }
        if (!features.subpipelines()) {
            finishStage(
                    run,
                    definition,
                    stage,
                    PipelineStageStatus.FAILED,
                    "SUBPIPELINE_DISABLED",
                    "sub-pipelines are disabled",
                    null);
            return;
        }
        if (crossTenantRuns != null) {
            PipelineCrossTenantRunLink existing =
                    crossTenantRuns.find(run.tenantId(), run.id(), stage.id()).orElse(null);
            if (existing != null) {
                observeSubPipeline(run, definition, stage);
                return;
            }
        }
        try {
            PipelineSubPipelineCallResolver.ResolvedCall resolved = resolveSubPipelineCall(run, call);
            UUID targetDefinitionId = UUID.fromString(call.definitionId());
            int depth = run.execution().callDepth() + 1;
            DefinitionRef target = new DefinitionRef(resolved.tenant().value(), targetDefinitionId);
            if (depth > 8 || ancestorDefinitions(run).contains(target)) {
                throw new PipelineConditionInvalidException("sub-pipeline cycle or depth limit");
            }
            List<PipelineStageRun> stageRuns = store.stages(run.tenantId(), run.id());
            List<PipelineStageRun> aggregates = stageRuns.stream()
                    .filter(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE)
                    .toList();
            Map<String, Object> parameters = PipelineSubPipelineResolver.parameters(
                    call,
                    definitionSnapshot(run),
                    graphParameters(run),
                    aggregates,
                    graphOutputs(aggregates),
                    ancestorKeys(definitionSnapshot(run), definition.stageKey()),
                    run.id(),
                    run.execution().chainDepth(),
                    run.triggerSource(),
                    run.triggeredBy(),
                    clock.instant(),
                    java.time.ZoneId.systemDefault(),
                    instanceMatrixValues(stage),
                    instanceRepeatValues(stage),
                    expressionTimeout);
            String key = "sub:" + run.id() + ":" + stage.id() + ":"
                    + stage.execution().instanceKey();
            PipelineStartResult started;
            if (resolved.crossTenant()) {
                RunPipelineUseCase.CrossTenantParent parent = new RunPipelineUseCase.CrossTenantParent(
                        run.tenantId(),
                        run.id(),
                        stage.id(),
                        run.definitionId(),
                        resolved.grantId(),
                        stage.execution().instanceKey(),
                        depth,
                        run.execution().chainDepth(),
                        PipelineCrossTenantRunLink.Mode.valueOf(call.mode().name()));
                started = identity.run(
                        run,
                        () -> runPipelines.startCrossTenantSubPipeline(
                                resolved.tenant(),
                                targetDefinitionId,
                                resolved.snapshot(),
                                PipelineJson.writeSnapshot(resolved.snapshot()),
                                parameters,
                                run.execution().priority(),
                                key,
                                parent,
                                clock.instant()));
            } else {
                started = identity.run(
                        run,
                        () -> runPipelines.startSubPipeline(
                                resolved.tenant(),
                                targetDefinitionId,
                                resolved.snapshot(),
                                PipelineJson.writeSnapshot(resolved.snapshot()),
                                parameters,
                                run.execution().priority(),
                                key,
                                run.triggeredBy(),
                                run.id(),
                                run.execution().rootRunId(),
                                stage.id(),
                                depth,
                                run.execution().chainDepth(),
                                clock.instant()));
            }
            boolean cached;
            try {
                cached = store.linkStageSubRun(
                        run.tenantId(),
                        stage.id(),
                        run.fencingToken(),
                        started.run().id(),
                        clock.instant());
            } catch (DataAccessException failure) {
                if (!resolved.crossTenant()) {
                    throw failure;
                }
                LOG.warn(
                        "cross-tenant sub-run cache write failed parentTenant={} parentRun={} stage={} childTenant={} childRun={}",
                        run.tenantId(),
                        run.id(),
                        stage.id(),
                        started.run().tenantId(),
                        started.run().id(),
                        failure);
                cached = false;
            }
            if (!cached && !resolved.crossTenant()) {
                throw new PipelineConflictException("parent stage left its active state", null);
            }
            if (!cached) {
                LOG.warn(
                        "cross-tenant sub-run cache was not linked parentTenant={} parentRun={} stage={} childTenant={} childRun={}",
                        run.tenantId(),
                        run.id(),
                        stage.id(),
                        started.run().tenantId(),
                        started.run().id());
            }
            logs.write(
                    run,
                    stage,
                    BuildLogStream.STDOUT,
                    "sub-run=" + started.run().id() + " childTenant="
                            + started.run().tenantId() + " mode=" + call.mode() + "\n");
            if (call.mode() == PipelineSubPipeline.Mode.ASYNC) {
                if (!resolved.crossTenant()) {
                    ensureSubRunEvent(run, stage, started.run());
                }
                finishStage(run, definition, stage, PipelineStageStatus.SUCCEEDED, null, null, null);
            }
        } catch (RuntimeException failure) {
            finishStage(
                    run,
                    definition,
                    stage,
                    PipelineStageStatus.FAILED,
                    subPipelineSubmitError(failure),
                    bounded(failure.getMessage()),
                    null);
        }
    }

    private void observeSubPipeline(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
        PipelineChildRunResolver.ChildRun childRef = resolveChildRun(run, stage).orElse(null);
        if (childRef == null) {
            execute(run, definition, stage, resolve(run, definition, store.stages(run.tenantId(), run.id())));
            return;
        }
        PipelineRun child = store.findRun(childRef.tenantId(), childRef.runId()).orElse(null);
        if (child == null) {
            finishStage(
                    run,
                    definition,
                    stage,
                    PipelineStageStatus.FAILED,
                    "SUBPIPELINE_RUN_MISSING",
                    "child pipeline run no longer exists",
                    null);
            return;
        }
        PipelineSubPipeline call = definition.orchestration().pipeline();
        if (call.mode() == PipelineSubPipeline.Mode.ASYNC) {
            if (childRef.crossTenant()) {
                finishStage(run, definition, stage, PipelineStageStatus.SUCCEEDED, null, null, null);
            } else {
                ensureSubRunEvent(run, stage, child);
            }
            return;
        }
        if (!child.isTerminal()) {
            return;
        }
        PipelineStageStatus status = switch (child.status()) {
            case SUCCEEDED -> PipelineStageStatus.SUCCEEDED;
            case FAILED -> PipelineStageStatus.FAILED;
            case PARTIAL -> PipelineStageStatus.PARTIAL;
            case CANCELLED -> PipelineStageStatus.CANCELLED;
            case ABNORMAL -> PipelineStageStatus.ABNORMAL;
            default -> PipelineStageStatus.FAILED;
        };
        if (!childRef.crossTenant()) {
            if (child.status() == PipelineRunStatus.SUCCEEDED) {
                try {
                    applyChildMappings(run, definition, stage, child);
                    stage = store.findStage(run.tenantId(), stage.id()).orElseThrow();
                } catch (RuntimeException failure) {
                    finishStage(
                            run,
                            definition,
                            stage,
                            PipelineStageStatus.FAILED,
                            "SUBPIPELINE_OUTPUT_INVALID",
                            bounded(failure.getMessage()),
                            null);
                    return;
                }
            }
            finishStage(
                    run,
                    definition,
                    stage,
                    status,
                    status == PipelineStageStatus.SUCCEEDED ? null : "SUBPIPELINE_" + child.status(),
                    status == PipelineStageStatus.SUCCEEDED ? null : bounded(child.errorMessage()),
                    null);
            return;
        }
        if (child.status() == PipelineRunStatus.SUCCEEDED) {
            String outputs;
            Map<UUID, List<UUID>> artifacts;
            try {
                outputs = mappedOutputs(definition, stage, child);
                artifacts = mappedArtifacts(definition, child);
            } catch (RuntimeException failure) {
                finishCrossTenantSubPipeline(
                        run,
                        definition,
                        stage,
                        childRef,
                        PipelineStageStatus.FAILED,
                        "SUBPIPELINE_OUTPUT_INVALID",
                        bounded(failure.getMessage()),
                        null,
                        Map.of());
                return;
            }
            finishCrossTenantSubPipeline(run, definition, stage, childRef, status, null, null, outputs, artifacts);
            return;
        }
        finishCrossTenantSubPipeline(
                run,
                definition,
                stage,
                childRef,
                status,
                "SUBPIPELINE_" + child.status(),
                bounded(child.errorMessage()),
                null,
                Map.of());
    }

    private void finishCrossTenantSubPipeline(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun stage,
            PipelineChildRunResolver.ChildRun childRef,
            PipelineStageStatus status,
            String errorCode,
            String errorMessage,
            String outputs,
            Map<UUID, List<UUID>> artifacts) {
        unitOfWork.run(() -> {
            PipelineStageRun currentStage = stage;
            if (outputs != null) {
                if (!store.setStageOutputsIfActive(
                        run.tenantId(), run.id(), currentStage.id(), run.fencingToken(), outputs, clock.instant())) {
                    if (store.findStage(run.tenantId(), currentStage.id())
                            .filter(PipelineStageRun::isTerminal)
                            .isPresent()) {
                        crossTenantRuns.markApplied(run.tenantId(), run.id(), currentStage.id(), clock.instant());
                        return null;
                    }
                    throw new PipelineConflictException("parent stage is no longer active", null);
                }
                currentStage =
                        store.findStage(run.tenantId(), currentStage.id()).orElseThrow();
                linkCrossTenantArtifacts(
                        childRef.linkId(),
                        childRef.tenantId(),
                        childRef.runId(),
                        run.tenantId(),
                        run.id(),
                        currentStage.id(),
                        artifacts,
                        clock.instant());
            }
            if (!finishStage(run, definition, currentStage, status, errorCode, errorMessage, null)) {
                if (store.findStage(run.tenantId(), currentStage.id())
                        .filter(PipelineStageRun::isTerminal)
                        .isPresent()) {
                    crossTenantRuns.markApplied(run.tenantId(), run.id(), currentStage.id(), clock.instant());
                    return null;
                }
                throw new PipelineConflictException("parent stage left its active state", null);
            }
            crossTenantRuns.markApplied(run.tenantId(), run.id(), currentStage.id(), clock.instant());
            return null;
        });
    }

    private Optional<PipelineChildRunResolver.ChildRun> resolveChildRun(PipelineRun run, PipelineStageRun stage) {
        if (childRuns != null) {
            return childRuns.resolve(
                    run.tenantId(), run.id(), stage.id(), stage.execution().subRunId());
        }
        return stage.execution().subRunId() == null
                ? Optional.empty()
                : Optional.of(new PipelineChildRunResolver.ChildRun(
                        run.tenantId(), stage.execution().subRunId(), false, null));
    }

    private PipelineSubPipelineCallResolver.ResolvedCall resolveSubPipelineCall(
            PipelineRun run, PipelineSubPipeline call) {
        if (callResolver != null) {
            return callResolver.resolve(
                    TenantId.parse(run.tenantId().toString()),
                    run.definitionId(),
                    UUID.fromString(call.definitionId()),
                    call.version());
        }
        TenantId tenant = TenantId.parse(run.tenantId().toString());
        return new PipelineSubPipelineCallResolver.ResolvedCall(
                tenant, childSnapshot(run.tenantId(), call), null, false);
    }

    private static String subPipelineSubmitError(RuntimeException failure) {
        if (failure instanceof PipelineGrantExpiredException) {
            return "SUBPIPELINE_GRANT_EXPIRED";
        }
        if (failure instanceof PipelineGrantRequiredException || failure instanceof PipelineGrantInvalidException) {
            return "SUBPIPELINE_GRANT_REQUIRED";
        }
        return "SUBPIPELINE_SUBMIT_FAILED";
    }

    private PipelineDefinitionSnapshot childSnapshot(UUID tenantId, PipelineSubPipeline call) {
        UUID definitionId = UUID.fromString(call.definitionId());
        if (call.version() == null) {
            PipelineDefinition definition = store.findDefinition(tenantId, definitionId)
                    .orElseThrow(() -> new PipelineNotFoundException("sub-pipeline definition does not exist"));
            if (!definition.enabled()) {
                throw new PipelineDisabledException("sub-pipeline definition is disabled");
            }
            return PipelineDefinitionSnapshot.ofAll(definition);
        }
        if (revisionStore == null) {
            throw new PipelineFormatUnsupportedException("sub-pipeline revisions are not configured");
        }
        PipelineDefinitionSnapshot snapshot = revisionStore
                .findSnapshot(tenantId, definitionId, call.version().intValue())
                .orElseThrow(() -> new PipelineFormatUnsupportedException("sub-pipeline revision is unavailable"));
        if (!snapshot.enabled()) {
            throw new PipelineDisabledException("sub-pipeline revision is disabled");
        }
        return snapshot;
    }

    private Set<DefinitionRef> ancestorDefinitions(PipelineRun run) {
        Set<DefinitionRef> definitions = new HashSet<>();
        PipelineRun current = run;
        for (int depth = 0; current != null && depth <= 8; depth++) {
            if (!definitions.add(new DefinitionRef(current.tenantId(), current.definitionId()))) {
                break;
            }
            if (current.execution().parentRunId() != null) {
                current = store.findRun(current.tenantId(), current.execution().parentRunId())
                        .orElse(null);
            } else if (crossTenantRuns != null) {
                PipelineCrossTenantRunLink link = crossTenantRuns
                        .findByChild(current.tenantId(), current.id())
                        .orElse(null);
                current = link == null
                        ? null
                        : store.findRun(link.parentTenantId(), link.parentRunId())
                                .orElse(null);
            } else {
                current = null;
            }
        }
        return definitions;
    }

    private record DefinitionRef(UUID tenantId, UUID definitionId) {}

    private Set<String> ancestorKeys(PipelineDefinitionSnapshot snapshot, String stageKey) {
        Map<String, PipelineStageSnapshot> byKey = new HashMap<>();
        snapshot.stages().forEach(stage -> byKey.put(stage.stageKey(), stage));
        Set<String> ancestors = new HashSet<>();
        java.util.ArrayDeque<String> pending = new java.util.ArrayDeque<>();
        PipelineStageSnapshot stage = byKey.get(stageKey);
        if (stage != null) {
            stage.dependsOn().forEach(dependency -> pending.add(dependency.stageKey()));
        }
        while (!pending.isEmpty()) {
            String key = pending.remove();
            if (!ancestors.add(key)) {
                continue;
            }
            PipelineStageSnapshot upstream = byKey.get(key);
            if (upstream != null) {
                upstream.dependsOn().forEach(dependency -> pending.add(dependency.stageKey()));
            }
        }
        return ancestors;
    }

    private void ensureSubRunEvent(PipelineRun parent, PipelineStageRun stage, PipelineRun child) {
        if (subRunEvents == null
                || subRunEvents
                        .find(parent.tenantId(), parent.id(), stage.id(), child.id())
                        .isPresent()) {
            return;
        }
        subRunEvents.create(new PipelineSubRunEvent(
                parent.tenantId(),
                UUID.randomUUID(),
                parent.id(),
                stage.id(),
                child.id(),
                PipelineSubRunEvent.State.PENDING,
                writeJson(Map.of("subRunId", child.id().toString())),
                null,
                null,
                null,
                clock.instant()));
    }

    private void replaySubRunEvents(Instant now) {
        if (subRunEvents == null) {
            return;
        }
        for (PipelineSubRunEvent event : subRunEvents.due(now, 200)) {
            PipelineRun pendingChild =
                    store.findRun(event.tenantId(), event.subRunId()).orElse(null);
            if (pendingChild == null || !pendingChild.isTerminal()) {
                continue;
            }
            String token = UUID.randomUUID().toString();
            if (!subRunEvents.claim(event.tenantId(), event.id(), token, now.plusSeconds(30), now)) {
                continue;
            }
            try {
                PipelineRun child =
                        store.findRun(event.tenantId(), event.subRunId()).orElse(null);
                if (child == null || !child.isTerminal()) {
                    continue;
                }
                PipelineRun parent =
                        store.findRun(event.tenantId(), event.parentRunId()).orElse(null);
                PipelineStageRun stage = parent == null
                        ? null
                        : store.findStage(event.tenantId(), event.parentStageRunId())
                                .orElse(null);
                if (parent == null || stage == null) {
                    subRunEvents.failed(event.tenantId(), event.id(), token, now);
                    continue;
                }
                PipelineStageSnapshot definition = definition(definitionSnapshot(parent), stage.stageKey());
                if (definition == null || definition.orchestration().pipeline() == null) {
                    subRunEvents.failed(event.tenantId(), event.id(), token, now);
                    continue;
                }
                boolean applied = unitOfWork.run(() -> {
                    if (!subRunEvents.applied(event.tenantId(), event.id(), token, now)) {
                        return false;
                    }
                    String outputs = mappedOutputs(definition, stage, child);
                    store.setStageOutputs(event.tenantId(), stage.id(), outputs, now);
                    if (stage.aggregateStageRunId() != null) {
                        store.setStageOutputs(event.tenantId(), stage.aggregateStageRunId(), outputs, now);
                    }
                    mappedArtifacts(definition, child)
                            .forEach((upstreamStageId, artifactIds) ->
                                    artifactIds.forEach(artifactId -> store.createMappedArtifact(
                                            event.tenantId(),
                                            parent.id(),
                                            stage.id(),
                                            upstreamStageId,
                                            artifactId,
                                            now)));
                    return true;
                });
                if (applied) {
                    metrics.subRunFinished(child.status());
                }
            } catch (RuntimeException failure) {
                subRunEvents.failed(event.tenantId(), event.id(), token, now);
                LOG.warn("sub-run event replay failed for {}", event.id(), failure);
            }
        }
    }

    private void replayCrossTenantLinks(Instant now) {
        if (crossTenantRuns == null || crossTenantArtifacts == null) {
            return;
        }
        for (PipelineCrossTenantRunLink link : crossTenantRuns.due(now, 200)) {
            String token = UUID.randomUUID().toString();
            if (!crossTenantRuns.claim(
                    link.parentTenantId(),
                    link.parentRunId(),
                    link.parentStageRunId(),
                    token,
                    now.plusSeconds(30),
                    now)) {
                continue;
            }
            try {
                PipelineRun child = store.findRun(link.childTenantId(), link.childRunId())
                        .orElseThrow(
                                () -> new PipelineConflictException("cross-tenant child run no longer exists", null));
                PipelineRun parent = store.findRun(link.parentTenantId(), link.parentRunId())
                        .orElseThrow(
                                () -> new PipelineConflictException("cross-tenant parent run no longer exists", null));
                PipelineStageRun stage = store.findStage(link.parentTenantId(), link.parentStageRunId())
                        .orElseThrow(() ->
                                new PipelineConflictException("cross-tenant parent stage no longer exists", null));
                PipelineStageSnapshot definition = definition(definitionSnapshot(parent), stage.stageKey());
                if (definition == null || definition.orchestration().pipeline() == null) {
                    throw new PipelineConflictException("cross-tenant parent stage is no longer a sub-pipeline", null);
                }
                boolean applied = unitOfWork.run(() -> {
                    if (!crossTenantRuns.applied(
                            link.parentTenantId(), link.parentRunId(), link.parentStageRunId(), token, now)) {
                        return false;
                    }
                    String outputs = mappedOutputs(definition, stage, child);
                    store.setStageOutputs(link.parentTenantId(), stage.id(), outputs, now);
                    if (stage.aggregateStageRunId() != null) {
                        store.setStageOutputs(link.parentTenantId(), stage.aggregateStageRunId(), outputs, now);
                    }
                    linkCrossTenantArtifacts(
                            link.id(),
                            link.childTenantId(),
                            link.childRunId(),
                            link.parentTenantId(),
                            link.parentRunId(),
                            link.parentStageRunId(),
                            mappedArtifacts(definition, child),
                            now);
                    return true;
                });
                if (applied) {
                    metrics.crossTenantLinkApplied(child.status());
                }
            } catch (RuntimeException failure) {
                String error = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
                if (link.attempts() + 1 >= 8) {
                    if (crossTenantRuns.failed(
                            link.parentTenantId(), link.parentRunId(), link.parentStageRunId(), token, error, now)) {
                        metrics.crossTenantLinkFailed();
                    }
                    LOG.warn("cross-tenant sub-run replay failed permanently for {}", link.id(), failure);
                } else {
                    long delaySeconds = Math.min(300, 1L << Math.min(link.attempts(), 8));
                    if (crossTenantRuns.retry(
                            link.parentTenantId(),
                            link.parentRunId(),
                            link.parentStageRunId(),
                            token,
                            error,
                            now.plusSeconds(delaySeconds),
                            now)) {
                        metrics.crossTenantLinkRetried();
                    }
                    LOG.warn("cross-tenant sub-run replay failed for {}; retry scheduled", link.id(), failure);
                }
            }
        }
    }

    private void applyChildMappings(
            PipelineRun parent, PipelineStageSnapshot definition, PipelineStageRun stage, PipelineRun child) {
        String outputs = mappedOutputs(definition, stage, child);
        Map<UUID, List<UUID>> artifacts = mappedArtifacts(definition, child);
        unitOfWork.run(() -> {
            store.setStageOutputs(parent.tenantId(), stage.id(), outputs, clock.instant());
            artifacts.forEach(
                    (upstreamStageId, artifactIds) -> artifactIds.forEach(artifactId -> store.createMappedArtifact(
                            parent.tenantId(), parent.id(), stage.id(), upstreamStageId, artifactId, clock.instant())));
        });
    }

    private String mappedOutputs(PipelineStageSnapshot definition, PipelineStageRun stage, PipelineRun child) {
        PipelineSubPipeline call = definition.orchestration().pipeline();
        PipelineDefinitionSnapshot childSnapshot = definitionSnapshot(child);
        Map<String, Object> outputs;
        try {
            outputs = mapper.readValue(child.execution().outputsJson(), Map.class);
        } catch (JacksonException _) {
            outputs = Map.of();
        }
        Map<String, Object> mapped = PipelineSubPipelineResolver.outputs(
                call,
                childSnapshot,
                graphParameters(child),
                outputs,
                childArtifacts(child).byStage(),
                child.id(),
                clock.instant(),
                java.time.ZoneId.systemDefault(),
                expressionTimeout);
        for (PipelineOutput output : definition.orchestration().outputs()) {
            if (mapped.containsKey(output.name()) && !matchesOutputType(output.type(), mapped.get(output.name()))) {
                throw new PipelineConditionInvalidException("mapped child output type is invalid: " + output.name());
            }
        }
        return writeJson(mapped);
    }

    private Map<UUID, List<UUID>> mappedArtifacts(PipelineStageSnapshot definition, PipelineRun child) {
        ChildArtifacts childArtifacts = childArtifacts(child);
        Map<String, List<UUID>> mapped = PipelineSubPipelineResolver.artifacts(
                definition.orchestration().pipeline(), childArtifacts.byStage(), expressionTimeout);
        Map<UUID, List<UUID>> links = new HashMap<>();
        for (List<UUID> ids : mapped.values()) {
            for (UUID id : ids) {
                PipelineArtifactIndex artifact = childArtifacts.byId().get(id);
                if (artifact == null) {
                    throw new PipelineConditionInvalidException("mapped artifact does not belong to the child run");
                }
                links.computeIfAbsent(artifact.stageRunId(), _ -> new ArrayList<>())
                        .add(id);
            }
        }
        return links;
    }

    private void linkCrossTenantArtifacts(
            UUID runLinkId,
            UUID childTenantId,
            UUID childRunId,
            UUID parentTenantId,
            UUID parentRunId,
            UUID parentStageRunId,
            Map<UUID, List<UUID>> artifacts,
            Instant now) {
        for (Map.Entry<UUID, List<UUID>> entry : artifacts.entrySet()) {
            for (UUID artifactId : entry.getValue()) {
                crossTenantArtifacts.link(new PipelineCrossTenantArtifactLink(
                        UUID.randomUUID(),
                        runLinkId,
                        parentTenantId,
                        parentRunId,
                        parentStageRunId,
                        childTenantId,
                        childRunId,
                        entry.getKey(),
                        artifactId,
                        now));
            }
        }
    }

    private ChildArtifacts childArtifacts(PipelineRun child) {
        Map<UUID, String> stageKeys = new HashMap<>();
        for (PipelineStageRun stage : store.stages(child.tenantId(), child.id())) {
            stageKeys.put(stage.id(), stage.stageKey());
        }
        Map<String, List<String>> byStage = new HashMap<>();
        Map<UUID, PipelineArtifactIndex> byId = new HashMap<>();
        for (PipelineArtifactIndex artifact : store.artifacts(child.tenantId(), child.id())) {
            byId.put(artifact.id(), artifact);
            byStage.computeIfAbsent(stageKeys.getOrDefault(artifact.stageRunId(), ""), _ -> new ArrayList<>())
                    .add(artifact.id().toString());
        }
        return new ChildArtifacts(byStage, byId);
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
        } catch (RuntimeException _) {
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

    private Resolved resolveGraph(PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
        try {
            return resolve(run, definition, existing);
        } catch (RuntimeException failure) {
            throw new ReferenceGoneException(failure);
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
                        throw new UpstreamNotBuiltException();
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
                        releaseSources.add(new ReleaseSource(
                                upstreamKey, sourceStage.id(), sourceStage.buildRunId(), upstreamConfigId, artifacts));
                    }
                    if (releaseSources.size() == sourcesBefore) {
                        throw new UpstreamNotBuiltException();
                    }
                }
                if (releaseSources.isEmpty()) {
                    throw new UpstreamNotBuiltException();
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

    private boolean finishStage(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun stage,
            PipelineStageStatus status,
            String code,
            String message,
            String reason) {
        if (stage.isTerminal()) {
            return true;
        }
        Instant now = clock.instant();
        boolean graphAttempt =
                run.execution().definitionFormatVersion() == 2 && stage.rowRole() == PipelineStageRowRole.ATTEMPT;
        String outputsJson = graphAttempt && status == PipelineStageStatus.SUCCEEDED
                ? evaluateGraphOutputs(run, definition, stage)
                : stage.execution().outputsJson();
        if (graphAttempt && status == PipelineStageStatus.SUCCEEDED && outputsJson == null) {
            status = PipelineStageStatus.FAILED;
            code = "OUTPUT_INVALID";
            message = "stage output validation failed";
        }
        boolean retry = graphAttempt && shouldRetryGraph(run, definition, stage, status, code);
        Instant nextRetryAt = retry ? now.plus(retryDelay(definition, stage.currentAttempt())) : null;
        PipelineStageStatus finalStatus = status;
        String finalCode = code;
        String finalMessage = message;
        boolean written = unitOfWork.run(() -> {
            boolean finished = store.finishStage(
                    run.tenantId(),
                    run.id(),
                    stage.id(),
                    run.fencingToken(),
                    finalStatus,
                    finalCode,
                    finalMessage,
                    reason,
                    now);
            if (!finished) {
                return false;
            }
            if (admission != null) {
                PipelineQueueItem item = admission
                        .findQueueItemForSubject(stage.tenantId(), PipelineQueueItem.SubjectType.STAGE, stage.id())
                        .orElse(null);
                if (item != null && admission.cancelQueueItem(stage.tenantId(), item.id(), now)) {
                    auditQueue(run, item, "pipeline.queue.cancel", reason, now);
                }
                String lockKey = stage.execution().concurrencyKey() == null
                                || stage.execution().concurrencyKey().isBlank()
                        ? "stage:" + stage.stageKey()
                        : stage.execution().concurrencyKey();
                admission.releaseResourceLock(stage.tenantId(), lockKey, stage.id(), now);
            }
            if (graphAttempt) {
                store.setStageOutputs(run.tenantId(), stage.id(), outputsJson, now);
                if (stage.aggregateStageRunId() != null) {
                    store.updateStageAggregate(
                            run.tenantId(),
                            stage.aggregateStageRunId(),
                            retry ? PipelineStageStatus.QUEUED : finalStatus,
                            retry ? null : finalCode,
                            retry ? null : finalMessage,
                            retry ? null : reason,
                            stage.currentAttempt(),
                            nextRetryAt,
                            retry ? finalCode : stage.execution().lastFailureCode(),
                            outputsJson,
                            retry ? null : now,
                            now);
                }
            }
            return true;
        });
        if (written) {
            if (definition.kind() == PipelineStageKind.APPROVAL && stage.startedAt() != null) {
                metrics.approvalWaited(Duration.between(stage.startedAt(), now));
            }
            if (retry) {
                metrics.retry(definition.kind(), "SCHEDULED");
            }
            if (admission != null) {
                metrics.queueDepth(run.tenantId(), admission.countWaitingQueueItems(run.tenantId()));
                metrics.concurrencyInUse("GLOBAL", store.countAllActiveStages());
            }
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
        return written;
    }

    private boolean shouldRetryGraph(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun attempt,
            PipelineStageStatus status,
            String code) {
        PipelineRetry retry = definition.orchestration().retry();
        if (retry == null
                || attempt.currentAttempt() >= retry.maxAttempts()
                || definition.kind() == PipelineStageKind.APPROVAL
                || definition.kind() == PipelineStageKind.NOTIFY
                || definition.kind() == PipelineStageKind.RELEASE) {
            return false;
        }
        PipelineRetry.On reason = "TIMEOUT".equals(code)
                ? PipelineRetry.On.TIMEOUT
                : status == PipelineStageStatus.ABNORMAL
                        ? PipelineRetry.On.ABNORMAL
                        : status == PipelineStageStatus.FAILED ? PipelineRetry.On.FAILED : null;
        if (reason == null || !retry.retryOn().contains(reason)) {
            return false;
        }
        if (retry.retryIf() == null) {
            return true;
        }
        try {
            PipelineCompiledExpression expression = PipelineExpressionCompiler.compile(
                    retry.retryIf(),
                    graphExpressionScope(
                            run,
                            definitionSnapshot(run),
                            attempt.execution().parentStageRunId() != null,
                            attempt.execution().parentStageRunId() != null));
            Object value = PipelineExpressionEvaluator.evaluate(
                    expression, graphExpressionContext(run, attempt, status), expressionTimeout);
            return value instanceof Boolean bool && bool;
        } catch (RuntimeException failure) {
            LOG.warn("pipeline retry condition failed for stage {}", definition.stageKey(), failure);
            return false;
        }
    }

    private Duration retryDelay(PipelineStageSnapshot definition, int attempt) {
        PipelineRetry retry = definition.orchestration().retry();
        long base = retry.initialDelaySeconds();
        if (retry.backoff() == PipelineRetry.Backoff.EXPONENTIAL) {
            base = Math.min(retry.maxDelaySeconds(), base * (1L << Math.min(attempt - 1, 20)));
        }
        long jitter = Math.round(base * (ThreadLocalRandom.current().nextDouble(0.8, 1.2) - 1));
        return Duration.ofSeconds(Math.max(0, Math.min(retry.maxDelaySeconds(), base + jitter)));
    }

    private String evaluateGraphOutputs(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun attempt) {
        if (definition.kind() == PipelineStageKind.PIPELINE) {
            return attempt.execution().outputsJson();
        }
        if (definition.orchestration().outputs().isEmpty()) {
            return attempt.execution().outputsJson();
        }
        Map<String, Object> values = new LinkedHashMap<>();
        long total = store.stages(run.tenantId(), run.id()).stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && !stage.id().equals(attempt.aggregateStageRunId()))
                .mapToLong(stage ->
                        stage.execution().outputsJson().getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                .sum();
        for (PipelineOutput output : definition.orchestration().outputs()) {
            try {
                String source = output.from();
                String expression =
                        source.startsWith("$") ? "jsonPath(result, " + mapper.writeValueAsString(source) + ")" : source;
                Object value = PipelineExpressionEvaluator.evaluate(
                        PipelineExpressionCompiler.compile(
                                expression,
                                graphExpressionScope(
                                        run,
                                        definitionSnapshot(run),
                                        attempt.execution().parentStageRunId() != null,
                                        attempt.execution().parentStageRunId() != null)),
                        graphExpressionContext(run, attempt, PipelineStageStatus.SUCCEEDED),
                        expressionTimeout);
                if (value == null || !matchesOutputType(output.type(), value)) {
                    throw new PipelineConditionInvalidException("output type is invalid");
                }
                String json = mapper.writeValueAsString(value);
                int bytes = json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
                if (bytes > 64 * 1024 || total + bytes > 1024 * 1024) {
                    throw new PipelineLimitExceededException("output size limit exceeded");
                }
                total += bytes;
                values.put(output.name(), value);
            } catch (RuntimeException failure) {
                LOG.warn("pipeline output evaluation failed for stage {}", definition.stageKey(), failure);
                return null;
            }
        }
        return writeJson(values);
    }

    private boolean matchesOutputType(PipelineParameter.Type type, Object value) {
        return switch (type) {
            case STRING -> value instanceof String;
            case NUMBER -> value instanceof Number;
            case BOOLEAN -> value instanceof Boolean;
            case JSON -> value instanceof Map<?, ?> || value instanceof List<?>;
            case SECRET -> value instanceof String;
        };
    }

    private PipelineExpressionScope graphExpressionScope(PipelineRun run, PipelineDefinitionSnapshot snapshot) {
        return graphExpressionScope(run, snapshot, false, false);
    }

    private PipelineExpressionScope graphExpressionScope(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, boolean matrixContext, boolean repeatContext) {
        Map<String, PipelineExpressionType> parameters = new HashMap<>();
        for (PipelineParameter parameter : snapshot.options().parameters()) {
            parameters.put(
                    parameter.name(),
                    switch (parameter.type()) {
                        case STRING -> PipelineExpressionType.STRING;
                        case NUMBER -> PipelineExpressionType.NUMBER;
                        case BOOLEAN -> PipelineExpressionType.BOOLEAN;
                        case JSON -> PipelineExpressionType.JSON;
                        case SECRET -> PipelineExpressionType.SECRET;
                    });
        }
        Map<String, PipelineExpressionScope.Stage> stages = new HashMap<>();
        for (PipelineStageSnapshot definition : snapshot.stages()) {
            Map<String, PipelineExpressionType> outputs = new HashMap<>();
            for (PipelineOutput output : definition.orchestration().outputs()) {
                outputs.put(output.name(), output.expressionType());
            }
            stages.put(definition.stageKey(), PipelineExpressionScope.Stage.of(outputs));
        }
        return new PipelineExpressionScope(parameters, stages, matrixContext, repeatContext);
    }

    private Map<String, Object> graphExpressionContext(
            PipelineRun run, PipelineStageRun attempt, PipelineStageStatus status) {
        PipelineDefinitionSnapshot snapshot = definitionSnapshot(run);
        List<PipelineStageRun> rows = store.stages(run.tenantId(), run.id());
        Map<String, Object> stages = new HashMap<>();
        for (PipelineStageSnapshot definition : snapshot.stages()) {
            PipelineStageRun row = rows.stream()
                    .filter(item -> item.stageKey().equals(definition.stageKey())
                            && item.rowRole() == PipelineStageRowRole.AGGREGATE
                            && item.execution().parentStageRunId() == null)
                    .findFirst()
                    .orElse(null);
            Map<String, Object> value = new HashMap<>();
            value.put("status", row == null ? "PENDING" : row.status().name());
            value.put("attempt", row == null ? 0 : row.currentAttempt());
            value.put(
                    "outputs",
                    row == null ? Map.of() : readJsonMap(row.execution().outputsJson()));
            stages.put(definition.stageKey(), value);
        }
        Map<String, Object> result = new HashMap<>();
        result.put("status", status.name());
        result.put("attempt", attempt.currentAttempt());
        result.put(
                "buildRunId",
                attempt.buildRunId() == null ? null : attempt.buildRunId().toString());
        result.put(
                "commandRunId",
                attempt.commandRunId() == null ? null : attempt.commandRunId().toString());
        result.put("releaseBatchIds", store.releaseBatchIds(run.tenantId(), attempt.id()));
        Map<String, Object> context = new HashMap<>();
        context.put("params", graphParameters(run));
        context.put("vars", Map.of("trigger", run.triggerSource().name()));
        context.put("stages", stages);
        context.put(
                "run",
                Map.of(
                        "id",
                        run.id().toString(),
                        "trigger",
                        run.triggerSource().name(),
                        "chainDepth",
                        run.execution().chainDepth()));
        context.put(
                "system",
                Map.of(
                        "now",
                        clock.instant().toEpochMilli(),
                        "timezone",
                        java.time.ZoneId.systemDefault().getId()));
        context.put("result", result);
        Map<String, Object> instanceValues = readJsonMap(attempt.execution().matrixValuesJson());
        Map<String, Object> repeat = new LinkedHashMap<>();
        Object repeatIndex = instanceValues.getOrDefault("repeatIndex", 0);
        repeat.put("index", repeatIndex);
        repeat.put("item", instanceValues.get("repeatItem"));
        List<Map<String, Object>> priorOutputs = new ArrayList<>();
        if (attempt.execution().parentStageRunId() != null) {
            int currentIndex = repeatIndex instanceof Number number ? number.intValue() : 0;
            rows.stream()
                    .filter(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE
                            && attempt.execution()
                                    .parentStageRunId()
                                    .equals(row.execution().parentStageRunId())
                            && row.status() == PipelineStageStatus.SUCCEEDED)
                    .sorted(Comparator.comparingInt(row ->
                            readJsonMap(row.execution().matrixValuesJson()).getOrDefault("repeatIndex", 0)
                                            instanceof Number number
                                    ? number.intValue()
                                    : 0))
                    .filter(row -> {
                        Object index =
                                readJsonMap(row.execution().matrixValuesJson()).getOrDefault("repeatIndex", 0);
                        return index instanceof Number number && number.intValue() < currentIndex;
                    })
                    .map(row -> readJsonMap(row.execution().outputsJson()))
                    .forEach(priorOutputs::add);
        }
        repeat.put("outputs", List.copyOf(priorOutputs));
        context.put("matrix", instanceValues.getOrDefault("matrix", Map.of()));
        context.put("repeat", repeat);
        return context;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readJsonMap(String json) {
        try {
            return mapper.readValue(json, Map.class);
        } catch (RuntimeException _) {
            return Map.of();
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
                PipelineStageRun executionStage = stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        ? store.stages(run.tenantId(), run.id()).stream()
                                .filter(item -> item.rowRole() == PipelineStageRowRole.ATTEMPT
                                        && stage.id().equals(item.aggregateStageRunId())
                                        && item.currentAttempt() == stage.currentAttempt())
                                .findFirst()
                                .orElse(stage)
                        : stage;
                if (definition == null
                        || definition.kind() != PipelineStageKind.NOTIFY
                        || executionStage.notificationDeliveryId() == null) {
                    continue;
                }
                PipelineNotificationDelivery delivery = store.notification(
                                run.tenantId(), executionStage.notificationDeliveryId())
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
    private void convergeGraphCancel(PipelineRun run) {
        convergeGraphCancel(run, null, null, "CANCELLED_BEFORE_START");
    }

    private void convergeGraphCancel(PipelineRun run, String code, String message, String cancelReason) {
        PipelineDefinitionSnapshot snapshot;
        try {
            snapshot = definitionSnapshot(run);
        } catch (RuntimeException _) {
            finishRun(run, PipelineRunStatus.ABNORMAL, "SNAPSHOT_INVALID", "definition snapshot cannot be read");
            return;
        }
        List<PipelineStageRun> rows = new ArrayList<>(store.stages(run.tenantId(), run.id()));
        boolean runTimedOut = "RUN_TIMEOUT".equals(run.errorCode())
                || rows.stream().anyMatch(stage -> "CANCELLED_BY_RUN_TIMEOUT".equals(stage.reason()));
        String resolvedReason = runTimedOut ? "CANCELLED_BY_RUN_TIMEOUT" : cancelReason;
        String resolvedCode = runTimedOut ? "RUN_TIMEOUT" : code;
        String resolvedMessage = runTimedOut ? "pipeline run deadline elapsed" : message;
        for (PipelineStageSnapshot definition : snapshot.stages()) {
            if (rows.stream()
                    .noneMatch(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                            && stage.stageKey().equals(definition.stageKey()))) {
                PipelineStageRun cancelled = graphAggregate(
                        run, definition, PipelineStageStatus.CANCELLED, null, null, resolvedReason, clock.instant());
                unitOfWork.run(() -> store.createStage(cancelled, run.fencingToken()));
                rows.add(cancelled);
            }
        }
        for (PipelineStageRun aggregate : rows) {
            if (aggregate.rowRole() != PipelineStageRowRole.AGGREGATE || aggregate.isTerminal()) {
                continue;
            }
            boolean hasInstances = rows.stream()
                    .anyMatch(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                            && aggregate.id().equals(stage.execution().parentStageRunId()));
            if (hasInstances) {
                continue;
            }
            PipelineStageRun attempt = rows.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.ATTEMPT
                            && aggregate.id().equals(stage.aggregateStageRunId())
                            && stage.currentAttempt() == aggregate.currentAttempt())
                    .findFirst()
                    .orElse(null);
            if (attempt == null) {
                store.updateStageAggregate(
                        run.tenantId(),
                        aggregate.id(),
                        PipelineStageStatus.CANCELLED,
                        null,
                        null,
                        resolvedReason,
                        aggregate.currentAttempt(),
                        null,
                        aggregate.execution().lastFailureCode(),
                        aggregate.execution().outputsJson(),
                        clock.instant(),
                        clock.instant());
            } else if (attempt.status() == PipelineStageStatus.QUEUED
                    || attempt.status() == PipelineStageStatus.WAITING_APPROVAL) {
                finishStage(
                        run,
                        definition(snapshot, attempt.stageKey()),
                        attempt,
                        PipelineStageStatus.CANCELLED,
                        null,
                        null,
                        resolvedReason);
            } else if (attempt.status() == PipelineStageStatus.RUNNING && attempt.cancelRequestedAt() == null) {
                store.requestStageCancel(
                        run.tenantId(), attempt.id(), UUID.randomUUID().toString(), clock.instant());
            }
        }
        cancellations.dispatch(store.findRun(run.tenantId(), run.id()).orElse(run));
        List<PipelineStageRun> after = store.stages(run.tenantId(), run.id());
        rollupCancelledGraphInstances(run, snapshot, after);
        after = store.stages(run.tenantId(), run.id());
        if (after.stream().allMatch(PipelineStageRun::isTerminal)) {
            List<PipelineStageRun> aggregates = after.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                            && stage.execution().parentStageRunId() == null)
                    .toList();
            PipelineRunStatus status = PipelineState.summarize(aggregates, true);
            String finalCode = status == PipelineRunStatus.FAILED
                    ? aggregates.stream()
                            .map(PipelineStageRun::errorCode)
                            .filter(java.util.Objects::nonNull)
                            .findFirst()
                            .orElse(resolvedCode)
                    : resolvedCode;
            finishRun(run, status, finalCode, resolvedMessage);
        }
    }

    private void rollupCancelledGraphInstances(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> rows) {
        Instant now = clock.instant();
        for (PipelineStageRun parent : rows) {
            if (parent.rowRole() != PipelineStageRowRole.AGGREGATE
                    || parent.execution().parentStageRunId() != null
                    || parent.isTerminal()) {
                continue;
            }
            List<PipelineStageRun> children = rows.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                            && parent.id().equals(stage.execution().parentStageRunId()))
                    .toList();
            if (children.isEmpty() || children.stream().anyMatch(stage -> !stage.isTerminal())) {
                continue;
            }
            PipelineStageSnapshot definition = definition(snapshot, parent.stageKey());
            PipelineStageStatus status =
                    definition == null ? PipelineStageStatus.CANCELLED : aggregateInstanceStatus(definition, children);
            String outputs = definition == null ? "{}" : aggregateInstanceOutputs(definition, children, 0);
            store.updateStageAggregate(
                    run.tenantId(),
                    parent.id(),
                    status,
                    null,
                    null,
                    null,
                    children.stream()
                            .mapToInt(PipelineStageRun::currentAttempt)
                            .max()
                            .orElse(1),
                    null,
                    null,
                    outputs == null ? "{}" : outputs,
                    now,
                    now);
        }
    }

    private void convergeCancel(PipelineRun run) {
        if (run.execution().definitionFormatVersion() == 2) {
            convergeGraphCancel(run);
            return;
        }
        PipelineDefinitionSnapshot snapshot;
        try {
            snapshot = definitionSnapshot(run);
        } catch (RuntimeException _) {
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
        Instant now = clock.instant();
        boolean finished = unitOfWork.run(() -> {
            if (run.execution().definitionFormatVersion() == 2) {
                store.setRunOutputs(run.tenantId(), run.id(), aggregateRunOutputs(run), now);
            }
            boolean updated = store.finishRun(run.tenantId(), run.id(), run.fencingToken(), status, code, message, now);
            if (updated && admission != null) {
                PipelineQueueItem item = admission
                        .findQueueItemForSubject(run.tenantId(), PipelineQueueItem.SubjectType.RUN, run.id())
                        .orElse(null);
                if (item != null && admission.cancelQueueItem(run.tenantId(), item.id(), now)) {
                    auditQueue(run, item, "pipeline.queue.cancel", code, now);
                }
                admission.releaseResourceLocksForRun(run.tenantId(), run.id(), now);
            }
            if (updated && chainOutbox != null) {
                chainOutbox.enqueue(run.tenantId(), run.id(), now);
            }
            return updated;
        });
        if (finished) {
            metrics.runFinished(status, run.triggerSource());
            if (admission != null) {
                metrics.queueDepth(run.tenantId(), admission.countWaitingQueueItems(run.tenantId()));
                recordRunConcurrency(run);
            }
        }
    }

    private void recordRunConcurrency(PipelineRun run) {
        metrics.concurrencyInUse("GLOBAL", store.countAllActiveRuns());
        metrics.concurrencyInUse("TENANT:" + run.tenantId(), store.countActiveRuns(run.tenantId()));
        metrics.concurrencyInUse(
                "DEFINITION:" + run.definitionId(),
                store.countActiveRunsByDefinition(run.tenantId(), run.definitionId()));
    }

    private String aggregateRunOutputs(PipelineRun run) {
        Map<String, Object> outputs = new LinkedHashMap<>();
        for (PipelineStageRun stage : store.stages(run.tenantId(), run.id())) {
            if (stage.rowRole() != PipelineStageRowRole.AGGREGATE
                    || stage.execution().parentStageRunId() != null) {
                continue;
            }
            for (Map.Entry<String, Object> output :
                    graphOutputs(List.of(stage)).get(stage.stageKey()).entrySet()) {
                if (outputs.putIfAbsent(output.getKey(), output.getValue()) != null) {
                    LOG.warn("pipeline run {} has duplicate output name {}", run.id(), output.getKey());
                }
            }
        }
        try {
            return mapper.writeValueAsString(outputs);
        } catch (JacksonException invalid) {
            throw new IllegalStateException("pipeline run outputs cannot be serialized", invalid);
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
                stage.updatedAt(),
                stage.execution());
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

    private record ChildArtifacts(Map<String, List<String>> byStage, Map<UUID, PipelineArtifactIndex> byId) {}

    private record ReleaseSource(
            String upstreamStageKey,
            UUID upstreamStageRunId,
            UUID buildRunId,
            UUID configId,
            List<PipelineArtifactIndex> artifacts) {}

    private static final class ReferenceGoneException extends RuntimeException {
        private ReferenceGoneException(RuntimeException cause) {
            super(cause.getMessage(), cause);
        }
    }

    private static final class UpstreamNotBuiltException extends RuntimeException {
        @Override
        public String getMessage() {
            return "UPSTREAM_NOT_BUILT";
        }
    }
}

package com.lightningpom.controlplane.pipeline;

import com.lightningpom.controlplane.config.StartupPhases;
import com.lightningpom.controlplane.session.PipelineProgressEvent;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.audit.AuditRecorder;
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
import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.pipeline.PipelineApprovalStore;
import com.lightningpom.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.core.pipeline.PipelineChildRunResolver;
import com.lightningpom.core.pipeline.PipelineCompiledExpression;
import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineConditionInvalidException;
import com.lightningpom.core.pipeline.PipelineConflictException;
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
    private static final int DRIVE_LOCK_COUNT = 256;
    private final Object[] driveLocks =
            IntStream.range(0, DRIVE_LOCK_COUNT).mapToObj(index -> new Object()).toArray();

    private final PipelineStore store;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final PipelineLeaseManager leases;
    private final ObjectMapper mapper = new ObjectMapper();
    private final PipelineLogSink logs;
    private final PipelineMetrics metrics;
    private final PipelineCancellationDispatcher cancellations;
    private final PipelineValidator validator;
    private final PipelineNotificationDispatcher notifications;
    private final PipelineStagePlanner planner;
    private final PipelineScriptFanoutDriver scriptFanouts;
    private final PipelineStageDispatcher stageDispatcher;
    private final PipelineGraphInstanceManager graphInstances;
    private final PipelineSubPipelineCoordinator subPipelines;
    private final PipelineGraphScheduler graphScheduler;
    private PipelineChainOutbox chainOutbox;
    private PipelineFeatures features = PipelineFeatures.disabled();
    private Duration expressionTimeout = Duration.ofMillis(100);
    private PipelineAdmissionStore admission;
    private int queueMaxDepth = 1000;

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
        subPipelines.configureComposition(revisionStore, subRunEvents, runPipelines);
    }

    @Autowired(required = false)
    void configureCrossTenant(
            PipelineSubPipelineCallResolver callResolver,
            PipelineCrossTenantRunLinkStore crossTenantRuns,
            PipelineCrossTenantArtifactLinkStore crossTenantArtifacts) {
        subPipelines.configureCrossTenant(callResolver, crossTenantRuns, crossTenantArtifacts);
    }

    @Autowired(required = false)
    void configureObservations(ObservationRegistry observations) {
        graphScheduler.configureObservations(observations);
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
        Duration queueAging1 = queueAging == null || queueAging.isNegative() || queueAging.isZero()
                ? Duration.ofSeconds(300)
                : queueAging;
        this.queueMaxDepth = queueMaxDepth < 1 ? 1000 : queueMaxDepth;
        planner.configure(admission, queueAging1);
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
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.leases = new PipelineLeaseManager(store, instanceId, lease, heartbeat);
        this.logs = logs;
        this.metrics = metrics;
        this.cancellations = cancellations;
        this.validator = validator;
        PipelineArtifactCollector artifactCollector = new PipelineArtifactCollector(store, files, buildConfigs, unitOfWork, clock);
        this.planner = new PipelineStagePlanner(store, mapper, clock, audit);
        PipelineApprovalGate approvalGate = new PipelineApprovalGate(store, approvals, unitOfWork, clock, logs);
        this.scriptFanouts = new PipelineScriptFanoutDriver(
                store,
                unitOfWork,
                clock,
                new PipelineScriptFanoutDriver.Host() {
                    @Override
                    public PipelineStageRun stage(
                            PipelineRun run,
                            PipelineStageSnapshot definition,
                            String resolvedJson,
                            PipelineTargetKind targetKind,
                            UUID targetId,
                            String targetKey) {
                        return PipelineExecutor.this.stage(
                                run, definition, resolvedJson, targetKind, targetId, targetKey);
                    }

                    @Override
                    public void observe(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
                        PipelineExecutor.this.observe(run, definition, stage);
                    }

                    @Override
                    public void execute(
                            PipelineRun run,
                            PipelineStageSnapshot definition,
                            PipelineStageRun stage,
                            Resolved resolved,
                            boolean graphMode) {
                        PipelineExecutor.this.execute(run, definition, stage, resolved, graphMode);
                    }

                    @Override
                    public boolean finishStage(
                            PipelineRun run,
                            PipelineStageSnapshot definition,
                            PipelineStageRun stage,
                            PipelineStageStatus status,
                            String code,
                            String message,
                            String reason) {
                        return PipelineExecutor.this.finishStage(
                                run, definition, stage, status, code, message, reason);
                    }

                    @Override
                    public String writeJson(Object value) {
                        return PipelineExecutor.this.writeJson(value);
                    }
                });
        this.notifications = new PipelineNotificationDispatcher(
                store,
                channels,
                channelCipher,
                channelSender,
                unitOfWork,
                clock,
                logs,
                cancellations,
                mapper,
                new PipelineNotificationDispatcher.Host() {
                    @Override
                    public PipelineStageSnapshot definition(PipelineRun run, PipelineStageRun stage) {
                        return PipelineExecutor.this.definition(run, stage);
                    }

                    @Override
                    public boolean finishStage(
                            PipelineRun run,
                            PipelineStageSnapshot definition,
                            PipelineStageRun stage,
                            PipelineStageStatus status,
                            String code,
                            String message,
                            String reason) {
                        return PipelineExecutor.this.finishStage(run, definition, stage, status, code, message, reason);
                    }

                    @Override
                    public void driveRun(PipelineRun run) {
                        PipelineExecutor.this.driveRun(run);
                    }
                });
        this.stageDispatcher = new PipelineStageDispatcher(
                store,
                approvals,
                unitOfWork,
                clock,
                identity,
                logs,
                buildConfigs,
                repositories,
                scripts,
                buildRuns,
                buildGateway,
                startBuild,
                startScript,
                commandRuns,
                startRelease,
                releases,
                notifications,
                artifactCollector,
                approvalGate,
                new PipelineStageDispatcher.Host() {
                    @Override
                    public void drive() {
                        PipelineExecutor.this.drive();
                    }

                    @Override
                    public void driveRun(PipelineRun run) {
                        PipelineExecutor.this.driveRun(run);
                    }

                    @Override
                    public void startSubPipeline(
                            PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
                        subPipelines.startSubPipeline(run, definition, stage);
                    }

                    @Override
                    public void observeSubPipeline(
                            PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
                        subPipelines.observeSubPipeline(run, definition, stage);
                    }

                    @Override
                    public void link(
                            PipelineRun run,
                            PipelineStageRun stage,
                            UUID buildRunId,
                            UUID releaseBatchId,
                            UUID scriptRunId,
                            UUID commandRunId,
                            UUID notificationDeliveryId,
                            UUID runnerId,
                            UUID upstreamStageRunId) {
                        PipelineExecutor.this.link(
                                run,
                                stage,
                                buildRunId,
                                releaseBatchId,
                                scriptRunId,
                                commandRunId,
                                notificationDeliveryId,
                                runnerId,
                                upstreamStageRunId);
                    }

                    @Override
                    public boolean finishStage(
                            PipelineRun run,
                            PipelineStageSnapshot definition,
                            PipelineStageRun stage,
                            PipelineStageStatus status,
                            String code,
                            String message,
                            String reason) {
                        return PipelineExecutor.this.finishStage(
                                run, definition, stage, status, code, message, reason);
                    }

                    @Override
                    public PipelineStageSnapshot definition(PipelineRun run, PipelineStageRun stage) {
                        return PipelineExecutor.this.definition(run, stage);
                    }

                    @Override
                    public PipelineDefinitionSnapshot definitionSnapshot(PipelineRun run) {
                        return PipelineExecutor.this.definitionSnapshot(run);
                    }

                    @Override
                    public String writeJson(Object value) {
                        return PipelineExecutor.this.writeJson(value);
                    }
                });
        this.graphInstances = new PipelineGraphInstanceManager(
                store,
                unitOfWork,
                clock,
                mapper,
                metrics,
                cancellations,
                planner,
                new PipelineGraphInstanceManager.Host() {
                    @Override
                    public void driveRun(PipelineRun run) {
                        PipelineExecutor.this.driveRun(run);
                    }

                    @Override
                    public void createGraphTerminal(
                            PipelineRun run,
                            PipelineStageSnapshot definition,
                            PipelineStageStatus status,
                            String code,
                            String message,
                            String reason) {
                        graphScheduler.createGraphTerminal(run, definition, status, code, message, reason);
                    }

                    @Override
                    public PipelineStageRun graphAggregate(
                            PipelineRun run,
                            PipelineStageSnapshot definition,
                            PipelineStageStatus status,
                            String code,
                            String message,
                            String reason,
                            String matrixValuesJson,
                            Instant now) {
                        return graphScheduler.graphAggregate(
                                run, definition, status, code, message, reason, matrixValuesJson, now);
                    }

                    @Override
                    public PipelineStageRun stageAttempt(
                            PipelineRun run,
                            PipelineStageSnapshot definition,
                            String targetKey,
                            Resolved resolved,
                            int attempt,
                            Instant now,
                            PipelineStageExecution execution) {
                        return PipelineExecutor.this.stageAttempt(
                                run, definition, targetKey, resolved, attempt, now, execution);
                    }

                    @Override
                    public Resolved resolveGraph(
                            PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
                        return PipelineExecutor.this.resolveGraph(run, definition, existing);
                    }

                    @Override
                    public Map<String, Object> graphParameters(PipelineRun run) {
                        return graphScheduler.graphParameters(run);
                    }

                    @Override
                    public Set<String> ancestorKeys(PipelineDefinitionSnapshot snapshot, String stageKey) {
                        return PipelineExecutor.this.ancestorKeys(snapshot, stageKey);
                    }

                    @Override
                    public String graphConcurrencyKey(
                            PipelineRun run,
                            PipelineStageSnapshot definition,
                            Map<String, Object> matrixValues,
                            Map<String, Object> repeatValues) {
                        return graphScheduler.graphConcurrencyKey(run, definition, matrixValues, repeatValues);
                    }

                    @Override
                    public PipelineStageSnapshot definition(PipelineDefinitionSnapshot snapshot, String stageKey) {
                        return PipelineExecutor.this.definition(snapshot, stageKey);
                    }

                    @Override
                    public boolean matchesOutputType(PipelineParameter.Type type, Object value) {
                        return graphScheduler.matchesOutputType(type, value);
                    }

                    @Override
                    public Map<String, Object> readJsonMap(String json) {
                        return PipelineExecutor.this.readJsonMap(json);
                    }

                    @Override
                    public String writeJson(Object value) {
                        return PipelineExecutor.this.writeJson(value);
                    }

                    @Override
                    public PipelineFeatures features() {
                        return PipelineExecutor.this.features;
                    }

                    @Override
                    public Duration expressionTimeout() {
                        return PipelineExecutor.this.expressionTimeout;
                    }
                });
        this.subPipelines = new PipelineSubPipelineCoordinator(
                store,
                unitOfWork,
                clock,
                mapper,
                identity,
                logs,
                metrics,
                artifactCollector,
                new PipelineSubPipelineCoordinator.Host() {
                    @Override
                    public void execute(
                            PipelineRun run,
                            PipelineStageSnapshot definition,
                            PipelineStageRun stage,
                            Resolved resolved) {
                        PipelineExecutor.this.execute(run, definition, stage, resolved);
                    }

                    @Override
                    public Resolved resolve(
                            PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
                        return PipelineExecutor.this.resolve(run, definition, existing);
                    }

                    @Override
                    public boolean finishStage(
                            PipelineRun run,
                            PipelineStageSnapshot definition,
                            PipelineStageRun stage,
                            PipelineStageStatus status,
                            String code,
                            String message,
                            String reason) {
                        return PipelineExecutor.this.finishStage(
                                run, definition, stage, status, code, message, reason);
                    }

                    @Override
                    public PipelineStageSnapshot definition(PipelineDefinitionSnapshot snapshot, String stageKey) {
                        return PipelineExecutor.this.definition(snapshot, stageKey);
                    }

                    @Override
                    public PipelineDefinitionSnapshot definitionSnapshot(PipelineRun run) {
                        return PipelineExecutor.this.definitionSnapshot(run);
                    }

                    @Override
                    public Map<String, Object> graphParameters(PipelineRun run) {
                        return graphScheduler.graphParameters(run);
                    }

                    @Override
                    public Map<String, Map<String, Object>> graphOutputs(List<PipelineStageRun> aggregates) {
                        return graphScheduler.graphOutputs(aggregates);
                    }

                    @Override
                    public Set<String> ancestorKeys(PipelineDefinitionSnapshot snapshot, String stageKey) {
                        return PipelineExecutor.this.ancestorKeys(snapshot, stageKey);
                    }

                    @Override
                    public Map<String, Object> instanceMatrixValues(PipelineStageRun stage) {
                        return graphInstances.instanceMatrixValues(stage);
                    }

                    @Override
                    public Map<String, Object> instanceRepeatValues(PipelineStageRun stage) {
                        return graphInstances.instanceRepeatValues(stage);
                    }

                    @Override
                    public boolean matchesOutputType(PipelineParameter.Type type, Object value) {
                        return graphScheduler.matchesOutputType(type, value);
                    }

                    @Override
                    public String writeJson(Object value) {
                        return PipelineExecutor.this.writeJson(value);
                    }

                    @Override
                    public PipelineFeatures features() {
                        return PipelineExecutor.this.features;
                    }

                    @Override
                    public Duration expressionTimeout() {
                        return PipelineExecutor.this.expressionTimeout;
                    }
                });
        this.graphScheduler = new PipelineGraphScheduler(
                store,
                unitOfWork,
                clock,
                mapper,
                metrics,
                cancellations,
                planner,
                graphInstances,
                new PipelineGraphScheduler.Host() {
                    @Override
                    public void driveRun(PipelineRun run) {
                        PipelineExecutor.this.driveRun(run);
                    }

                    @Override
                    public void execute(
                            PipelineRun run,
                            PipelineStageSnapshot definition,
                            PipelineStageRun stage,
                            Resolved resolved,
                            boolean advance) {
                        PipelineExecutor.this.execute(run, definition, stage, resolved, advance);
                    }

                    @Override
                    public void observe(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
                        PipelineExecutor.this.observe(run, definition, stage);
                    }

                    @Override
                    public Resolved resolveGraph(
                            PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
                        return PipelineExecutor.this.resolveGraph(run, definition, existing);
                    }

                    @Override
                    public Resolved resolve(
                            PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
                        return PipelineExecutor.this.resolve(run, definition, existing);
                    }

                    @Override
                    public boolean finishStage(
                            PipelineRun run,
                            PipelineStageSnapshot definition,
                            PipelineStageRun stage,
                            PipelineStageStatus status,
                            String code,
                            String message,
                            String reason) {
                        return PipelineExecutor.this.finishStage(
                                run, definition, stage, status, code, message, reason);
                    }

                    @Override
                    public void finishRun(PipelineRun run, PipelineRunStatus status, String code, String message) {
                        PipelineExecutor.this.finishRun(run, status, code, message);
                    }

                    @Override
                    public void finishRunSummary(
                            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> stages) {
                        PipelineExecutor.this.finishRunSummary(run, snapshot, stages);
                    }

                    @Override
                    public PipelineStageRun stageAttempt(
                            PipelineRun run,
                            PipelineStageSnapshot definition,
                            String targetKey,
                            Resolved resolved,
                            int attempt,
                            Instant now,
                            PipelineStageExecution execution) {
                        return PipelineExecutor.this.stageAttempt(
                                run, definition, targetKey, resolved, attempt, now, execution);
                    }

                    @Override
                    public PipelineStageSnapshot definition(PipelineRun run, PipelineStageRun stage) {
                        return PipelineExecutor.this.definition(run, stage);
                    }

                    @Override
                    public PipelineStageSnapshot definition(PipelineDefinitionSnapshot snapshot, String stageKey) {
                        return PipelineExecutor.this.definition(snapshot, stageKey);
                    }

                    @Override
                    public PipelineDefinitionSnapshot definitionSnapshot(PipelineRun run) {
                        return PipelineExecutor.this.definitionSnapshot(run);
                    }

                    @Override
                    public Map<String, Object> readJsonMap(String json) {
                        return PipelineExecutor.this.readJsonMap(json);
                    }

                    @Override
                    public String writeJson(Object value) {
                        return PipelineExecutor.this.writeJson(value);
                    }

                    @Override
                    public PipelineFeatures features() {
                        return PipelineExecutor.this.features;
                    }

                    @Override
                    public Duration expressionTimeout() {
                        return PipelineExecutor.this.expressionTimeout;
                    }

                    @Override
                    public PipelineAdmissionStore admission() {
                        return PipelineExecutor.this.admission;
                    }

                    @Override
                    public int queueMaxDepth() {
                        return PipelineExecutor.this.queueMaxDepth;
                    }
                });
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
        subPipelines.replaySubRunEvents(now);
        notifications.retryDue(now);
        List<PipelineRun> queued = store.queuedRuns(now, 1000);
        if (admission != null) {
            queued.sort(planner::compareQueuedRuns);
        }
        for (PipelineRun candidate : queued) {
            driveCandidate(candidate);
        }
        subPipelines.replayCrossTenantLinks(now);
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
                        planner.auditQueue(queuedRun, item, "pipeline.queue.expire", "QUEUE_EXPIRED", now);
                    }
                }
                finishRun(run, PipelineRunStatus.CANCELLED, "QUEUE_EXPIRED", "run admission queue expired");
                return;
            }
            if (leases.queuedLeaseLapsed(run, now)) {
                return;
            }
            PipelineStagePlanner.AdmissionClaim claim = unitOfWork.run(() -> {
                if (admission != null) {
                    admission.lockAdmission(queuedRun.tenantId());
                }
                PipelineStagePlanner.Admission decision = planner.runAdmission(queuedRun);
                if (decision != PipelineStagePlanner.Admission.ADMIT) {
                    return new PipelineStagePlanner.AdmissionClaim(decision, false);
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
                            return new PipelineStagePlanner.AdmissionClaim(PipelineStagePlanner.Admission.WAIT, false);
                        }
                        admittedItem = item;
                    }
                }
                boolean claimed = leases.claimQueued(queuedRun, now);
                if (claimed && admittedItem != null) {
                    planner.auditQueue(queuedRun, admittedItem, "pipeline.queue.admit", "ADMITTED", now);
                }
                return new PipelineStagePlanner.AdmissionClaim(
                        claimed ? PipelineStagePlanner.Admission.ADMIT : PipelineStagePlanner.Admission.WAIT, claimed);
            });
            if (claim.decision() == PipelineStagePlanner.Admission.WAIT || !claim.claimed()) {
                return;
            }
            if (claim.decision() == PipelineStagePlanner.Admission.SKIP) {
                finishRun(run, PipelineRunStatus.CANCELLED, "QUEUE_SKIPPED", "run skipped by concurrency policy");
                return;
            }
            if (claim.decision() == PipelineStagePlanner.Admission.FAIL) {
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
        if (!leases.heartbeat(run, now)) {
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
            graphScheduler.driveGraphRun(run, snapshot, now);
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
                if (scriptFanouts.isScriptFanout(definition)) {
                    scriptFanouts.drive(run, definition);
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
            graphScheduler.createGraphTerminal(run, definition, PipelineStageStatus.SKIPPED, null, null, "DRY_RUN");
        }
        finishRun(run, PipelineRunStatus.SUCCEEDED, null, null);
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

    private PipelineStageSnapshot definition(PipelineDefinitionSnapshot snapshot, String stageKey) {
        return snapshot.stages().stream()
                .filter(definition -> definition.stageKey().equals(stageKey))
                .findFirst()
                .orElse(null);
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
        stageDispatcher.execute(run, definition, stage, resolved);
    }

    private void execute(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun stage,
            Resolved resolved,
            boolean advance) {
        stageDispatcher.execute(run, definition, stage, resolved, advance);
    }

    private void observe(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
        stageDispatcher.observe(run, definition, stage);
    }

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

    private Resolved resolveGraph(PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
        return stageDispatcher.resolveGraph(run, definition, existing);
    }

    private Resolved resolve(PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
        return stageDispatcher.resolve(run, definition, existing);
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
                ? graphScheduler.evaluateGraphOutputs(run, definition, stage)
                : stage.execution().outputsJson();
        if (graphAttempt && status == PipelineStageStatus.SUCCEEDED && outputsJson == null) {
            status = PipelineStageStatus.FAILED;
            code = "OUTPUT_INVALID";
            message = "stage output validation failed";
        }
        boolean retry = graphAttempt && graphScheduler.shouldRetryGraph(run, definition, stage, status, code);
        Instant nextRetryAt = retry ? now.plus(graphScheduler.retryDelay(definition, stage.currentAttempt())) : null;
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
                    planner.auditQueue(run, item, "pipeline.queue.cancel", reason, now);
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
                PipelineStageRun cancelled = graphScheduler.graphAggregate(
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
        graphInstances.rollupCancelledGraphInstances(run, snapshot, after);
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
                finishStage(
                        run,
                        definition,
                        parent,
                        scriptFanouts.fanoutStatus(children),
                        scriptFanouts.fanoutError(children),
                        null,
                        null);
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
                    planner.auditQueue(run, item, "pipeline.queue.cancel", code, now);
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
                    graphScheduler.graphOutputs(List.of(stage)).get(stage.stageKey()).entrySet()) {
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

    static String bounded(String message) {
        if (message == null) {
            return null;
        }
        String cleaned = message.replace("\n", " ").replace("\r", " ");
        return cleaned.length() > 512 ? cleaned.substring(0, 512) : cleaned;
    }

    record Resolved(
            String json,
            PipelineTargetKind targetKind,
            UUID targetId,
            UUID upstreamStageRunId,
            UUID buildRunId,
            UUID configId,
            List<ReleaseSource> releaseSources) {}

    record ReleaseSource(
            String upstreamStageKey,
            UUID upstreamStageRunId,
            UUID buildRunId,
            UUID configId,
            List<PipelineArtifactIndex> artifacts) {}

    static final class ReferenceGoneException extends RuntimeException {
        ReferenceGoneException(RuntimeException cause) {
            super(cause.getMessage(), cause);
        }
    }

    static final class UpstreamNotBuiltException extends RuntimeException {
        @Override
        public String getMessage() {
            return "UPSTREAM_NOT_BUILT";
        }
    }
}

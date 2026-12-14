package com.lightningpom.controlplane.pipeline;

import com.lightningpom.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.pipeline.PipelineCompiledExpression;
import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineConditionInvalidException;
import com.lightningpom.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.core.pipeline.PipelineExpressionCompiler;
import com.lightningpom.core.pipeline.PipelineExpressionEvaluator;
import com.lightningpom.core.pipeline.PipelineExpressionScope;
import com.lightningpom.core.pipeline.PipelineExpressionType;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGraphPlanner;
import com.lightningpom.core.pipeline.PipelineJson;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineOutput;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineQueueItem;
import com.lightningpom.core.pipeline.PipelineQueueState;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageExecution;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineStageRowRole;
import com.lightningpom.core.pipeline.PipelineStageRun;
import com.lightningpom.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.core.pipeline.PipelineStageStatus;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.port.UnitOfWork;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import tools.jackson.databind.ObjectMapper;

/**
 * Drives v2 DAG pipeline runs: evaluates readiness and dependency actions, enforces concurrency/queue
 * admission, schedules retries, and evaluates stage output and retry expressions.
 */
final class PipelineGraphScheduler {

    private static final Logger LOG = LoggerFactory.getLogger(PipelineGraphScheduler.class);

    /** Run-level moves the scheduler cannot make itself without owning the executor's finalizer. */
    interface RunLifecyclePort {
        void driveRun(PipelineRun run);

        void finishRun(PipelineRun run, PipelineRunStatus status, String code, String message);

        void finishRunSummary(PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> stages);
    }

    /** Stage-level work that needs the dispatcher, the row builder or the reference resolver. */
    interface StageExecutionPort {
        void execute(
                PipelineRun run,
                PipelineStageSnapshot definition,
                PipelineStageRun stage,
                PipelineExecutor.Resolved resolved,
                boolean advance);

        void observe(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage);

        PipelineExecutor.Resolved resolveGraph(
                PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing);

        PipelineExecutor.Resolved resolve(
                PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing);

        boolean finishStage(
                PipelineRun run,
                PipelineStageSnapshot definition,
                PipelineStageRun stage,
                PipelineStageStatus status,
                String code,
                String message,
                String reason);

        PipelineStageRun stageAttempt(
                PipelineRun run,
                PipelineStageSnapshot definition,
                String targetKey,
                PipelineExecutor.Resolved resolved,
                int attempt,
                Instant now,
                PipelineStageExecution execution);
    }

    /** Live admission and expression settings; read on every tick instead of copied at construction. */
    interface GraphPolicyPort {
        PipelineFeatures features();

        Duration expressionTimeout();

        PipelineAdmissionStore admission();

        int queueMaxDepth();
    }

    private final PipelineStore store;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final PipelineMetrics metrics;
    private final PipelineCancellationDispatcher cancellations;
    private final PipelineStagePlanner planner;
    private final PipelineGraphInstanceManager graphInstances;
    private final RunLifecyclePort runs;
    private final StageExecutionPort stages;
    private final GraphPolicyPort policy;
    private ObservationRegistry observations;

    PipelineGraphScheduler(
            PipelineStore store,
            UnitOfWork unitOfWork,
            Clock clock,
            ObjectMapper mapper,
            PipelineMetrics metrics,
            PipelineCancellationDispatcher cancellations,
            PipelineStagePlanner planner,
            PipelineGraphInstanceManager graphInstances,
            RunLifecyclePort runs,
            StageExecutionPort stages,
            GraphPolicyPort policy) {
        this.store = store;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.mapper = mapper;
        this.metrics = metrics;
        this.cancellations = cancellations;
        this.planner = planner;
        this.graphInstances = graphInstances;
        this.runs = runs;
        this.stages = stages;
        this.policy = policy;
    }

    void configureObservations(ObservationRegistry observations) {
        this.observations = observations;
    }

    /*
     * The definition snapshot and its stage rows are read from the run the scheduler already holds. They
     * used to be four Host methods that mirrored the executor's private helpers; keeping them here removes
     * the lookup half of the old interface without changing what is read.
     */

    private static PipelineDefinitionSnapshot definitionSnapshot(PipelineRun run) {
        return PipelinePayloads.definitionSnapshot(run);
    }

    private static PipelineStageSnapshot definition(PipelineDefinitionSnapshot snapshot, String stageKey) {
        return snapshot.stages().stream()
                .filter(definition -> definition.stageKey().equals(stageKey))
                .findFirst()
                .orElse(null);
    }

    private static PipelineStageSnapshot definition(PipelineRun run, PipelineStageRun stage) {
        return definition(definitionSnapshot(run), stage.stageKey());
    }

    private static Map<String, Object> readJsonMap(String json) {
        return PipelinePayloads.readMap(json);
    }

    private static String writeJson(Object value) {
        return PipelinePayloads.writeStageConfig(value);
    }

    void driveGraphRun(PipelineRun run, PipelineDefinitionSnapshot snapshot, Instant now) {
        List<PipelineStageRun> stageRuns = store.stages(run.tenantId(), run.id());
        expireGraphQueues(run, stageRuns, now);
        stageRuns = store.stages(run.tenantId(), run.id());
        if (scheduleTimedOutGraphRetries(run, snapshot, stageRuns, now)) {
            return;
        }
        graphInstances.rollupGraphInstances(run, snapshot, stageRuns, now);
        stageRuns = store.stages(run.tenantId(), run.id());
        if (admitGraphQueue(run, snapshot, stageRuns, now)) {
            return;
        }
        for (PipelineStageRun attempt : stageRuns) {
            if (attempt.rowRole() == PipelineStageRowRole.ATTEMPT && attempt.status() == PipelineStageStatus.RUNNING) {
                PipelineStageSnapshot definition = definition(snapshot, attempt.stageKey());
                if (definition != null) {
                    stages.observe(run, definition, attempt);
                }
            }
        }
        stageRuns = store.stages(run.tenantId(), run.id());
        graphInstances.rollupGraphInstances(run, snapshot, stageRuns, now);
        stageRuns = store.stages(run.tenantId(), run.id());
        if (graphInstances.advanceGraphLoops(run, snapshot, stageRuns, now)) {
            runs.driveRun(run);
            return;
        }
        if (graphInstances.startDueGraphInstanceRetries(run, snapshot, stageRuns, now)) {
            runs.driveRun(run);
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
                ZoneId.systemDefault(),
                policy.features(),
                policy.expressionTimeout());
        metrics.readyStages(plan.ready().size());
        if (!plan.dependencyActions().isEmpty() && applyDependencyActions(run, plan.dependencyActions(), now)) {
            runs.driveRun(run);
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
            runs.driveRun(run);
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
                    if (graphInstances.isGraphInstanceStage(ready.definition())) {
                        graphInstances.restartGraphInstanceStage(run, ready, aggregates, stageRuns, now);
                    } else {
                        startGraphRetry(run, ready, aggregates, stageRuns, now);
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
            runs.finishRunSummary(run, snapshot, aggregates);
        } else if (plan.stalled()) {
            metrics.graphBlocked("GRAPH_STALLED");
            runs.finishRun(run, PipelineRunStatus.ABNORMAL, "GRAPH_STALLED", "graph has no runnable or waiting stage");
        }
    }

    void createGraphTerminal(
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

    PipelineStageRun graphAggregate(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageStatus status,
            String code,
            String message,
            String reason,
            Instant now) {
        return graphAggregate(run, definition, status, code, message, reason, "{}", now);
    }

    PipelineStageRun graphAggregate(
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

    Map<String, Object> graphParameters(PipelineRun run) {
        try {
            return mapper.readValue(run.execution().parametersJson(), Map.class);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("stored pipeline parameters are invalid", failure);
        }
    }

    Map<String, Map<String, Object>> graphOutputs(List<PipelineStageRun> aggregates) {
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

    String graphConcurrencyKey(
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

    boolean shouldRetryGraph(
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
                            definitionSnapshot(run),
                            attempt.execution().parentStageRunId() != null,
                            attempt.execution().parentStageRunId() != null));
            Object value = PipelineExpressionEvaluator.evaluate(
                    expression, graphExpressionContext(run, attempt, status), policy.expressionTimeout());
            return value instanceof Boolean bool && bool;
        } catch (RuntimeException failure) {
            LOG.warn("pipeline retry condition failed for stage {}", definition.stageKey(), failure);
            return false;
        }
    }

    Duration retryDelay(PipelineStageSnapshot definition, int attempt) {
        PipelineRetry retry = definition.orchestration().retry();
        long base = retry.initialDelaySeconds();
        if (retry.backoff() == PipelineRetry.Backoff.EXPONENTIAL) {
            base = Math.min(retry.maxDelaySeconds(), base * (1L << Math.min(attempt - 1, 20)));
        }
        long jitter = Math.round(base * (ThreadLocalRandom.current().nextDouble(0.8, 1.2) - 1));
        return Duration.ofSeconds(Math.max(0, Math.min(retry.maxDelaySeconds(), base + jitter)));
    }

    String evaluateGraphOutputs(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun attempt) {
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
                .mapToLong(stage -> stage.execution().outputsJson().getBytes(StandardCharsets.UTF_8).length)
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
                                        definitionSnapshot(run),
                                        attempt.execution().parentStageRunId() != null,
                                        attempt.execution().parentStageRunId() != null)),
                        graphExpressionContext(run, attempt, PipelineStageStatus.SUCCEEDED),
                        policy.expressionTimeout());
                if (value == null || !matchesOutputType(output.type(), value)) {
                    throw new PipelineConditionInvalidException("output type is invalid");
                }
                String json = mapper.writeValueAsString(value);
                int bytes = json.getBytes(StandardCharsets.UTF_8).length;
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

    boolean matchesOutputType(PipelineParameter.Type type, Object value) {
        return switch (type) {
            case STRING -> value instanceof String;
            case NUMBER -> value instanceof Number;
            case BOOLEAN -> value instanceof Boolean;
            case JSON -> value instanceof Map<?, ?> || value instanceof List<?>;
            case SECRET -> value instanceof String;
        };
    }

    private void expireGraphQueues(PipelineRun run, List<PipelineStageRun> stageRuns, Instant now) {
        PipelineAdmissionStore admission = policy.admission();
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
                        planner.auditQueue(run, item, "pipeline.queue.expire", "QUEUE_EXPIRED", now);
                    }
                }
                stages.finishStage(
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
            PipelineStageSnapshot attemptDefinition = graphInstances.instanceDefinition(definition, attempt);
            if (!planner.stageManuallyAdmitted(attempt)
                    && !canStartGraphStage(run, snapshot, attemptDefinition, stageRuns, starting, attempt)) {
                continue;
            }
            PipelineExecutor.Resolved resolved;
            try {
                resolved = stages.resolveGraph(run, attemptDefinition, aggregates);
            } catch (PipelineExecutor.ReferenceGoneException failure) {
                stages.finishStage(
                        run,
                        attemptDefinition,
                        attempt,
                        PipelineStageStatus.FAILED,
                        "REFERENCE_GONE",
                        PipelineExecutor.bounded(failure.getMessage()),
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
        if (graphInstances.isGraphInstanceStage(definition)) {
            graphInstances.createGraphInstanceStage(run, snapshot, ready, stageRuns, now);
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
            runs.driveRun(run);
            return;
        }
        PipelineExecutor.Resolved resolved;
        try {
            resolved = stages.resolveGraph(run, definition, aggregates);
        } catch (PipelineExecutor.ReferenceGoneException failure) {
            createGraphTerminal(
                    run,
                    definition,
                    PipelineStageStatus.FAILED,
                    "REFERENCE_GONE",
                    PipelineExecutor.bounded(failure.getMessage()),
                    null);
            runs.driveRun(run);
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

    private void startGraphRetry(
            PipelineRun run,
            PipelineGraphPlanner.Ready ready,
            List<PipelineStageRun> aggregates,
            List<PipelineStageRun> stageRuns,
            Instant now) {
        PipelineStageRun aggregate = aggregates.stream()
                .filter(stage -> stage.stageKey().equals(ready.definition().stageKey()))
                .findFirst()
                .orElseThrow();
        PipelineExecutor.Resolved resolved;
        try {
            resolved = stages.resolve(run, ready.definition(), aggregates);
        } catch (RuntimeException failure) {
            stages.finishStage(
                    run,
                    ready.definition(),
                    aggregate,
                    PipelineStageStatus.FAILED,
                    "REFERENCE_GONE",
                    PipelineExecutor.bounded(failure.getMessage()),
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
            PipelineExecutor.Resolved resolved,
            List<PipelineStageRun> stageRuns,
            Instant now) {
        startGraphAttempt(run, definition, aggregate, attempt, resolved, stageRuns, now, true);
    }

    private void startGraphAttempt(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun aggregate,
            PipelineStageRun attempt,
            PipelineExecutor.Resolved resolved,
            List<PipelineStageRun> stageRuns,
            Instant now,
            boolean advance) {
        PipelineAdmissionStore admission = policy.admission();
        PipelineQueueItem priorQueueItem = planner.stageQueueItem(attempt);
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
                if (!manuallyAdmitted && !planner.stageCapacityAvailable(run)) {
                    return false;
                }
                planner.ensureStageQueueItem(run, attempt, now);
            }
            PipelineQueueItem queueItem = planner.stageQueueItem(attempt);
            boolean automaticAdmission = queueItem != null && queueItem.state() != PipelineQueueItem.State.ADMITTED;
            if (!planner.admitStageQueueItem(attempt, now)) {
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
                            planner.stageHolderLimit(run),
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
                planner.auditQueue(run, queueItem, "pipeline.queue.admit", "ADMITTED", now);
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
            runs.driveRun(run);
        }
    }

    private void executeObserved(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun attempt,
            PipelineExecutor.Resolved resolved,
            boolean advance) {
        if (observations == null) {
            stages.execute(run, definition, attempt, resolved, advance);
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
            stages.execute(run, definition, attempt, resolved, advance);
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
        PipelineConcurrency concurrency = planner.runConcurrency(run);
        PipelineConcurrency.OnLimit onLimit =
                concurrency == null ? PipelineConcurrency.OnLimit.QUEUE : concurrency.onLimit();
        if (onLimit == PipelineConcurrency.OnLimit.SKIP) {
            stages.finishStage(run, definition, attempt, PipelineStageStatus.SKIPPED, null, null, "QUEUE_SKIPPED");
        } else if (onLimit == PipelineConcurrency.OnLimit.FAIL) {
            stages.finishStage(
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
        PipelineAdmissionStore admission = policy.admission();
        boolean queued = unitOfWork.run(() -> {
            if (admission != null) {
                admission.lockAdmission(run.tenantId());
                if (admission.countWaitingQueueItems(run.tenantId()) >= policy.queueMaxDepth()) {
                    return false;
                }
            }
            planner.ensureStageQueueItem(run, attempt, now);
            store.queueStage(
                    run.tenantId(),
                    attempt.id(),
                    PipelineQueueState.WAITING,
                    now,
                    now.plusSeconds(planner.queueTtlSeconds(run)),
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
            stages.finishStage(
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
        if (!planner.stageCapacityAvailable(run)) {
            return false;
        }
        String key = instance == null
                ? graphConcurrencyKey(run, definition)
                : graphConcurrencyKey(
                        run,
                        definition,
                        graphInstances.instanceMatrixValues(instance),
                        graphInstances.instanceRepeatValues(instance));
        if (key != null) {
            return running.stream()
                    .noneMatch(stage -> key.equals(stage.execution().concurrencyKey()));
        }
        return true;
    }

    private boolean applyDependencyActions(
            PipelineRun run, List<PipelineGraphPlanner.DependencyAction> actions, Instant now) {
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
                stages.finishStage(run, definition, attempt, status, null, null, action.reason());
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

    private PipelineStageRun graphAttempt(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun aggregate,
            PipelineExecutor.Resolved resolved,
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
                now.plusSeconds(planner.queueTtlSeconds(run)),
                null,
                null);
        return stages.stageAttempt(run, definition, "", resolved, attempt, now, execution);
    }

    private String graphConcurrencyKey(PipelineRun run, PipelineStageSnapshot definition) {
        return graphConcurrencyKey(run, definition, Map.of(), Map.of());
    }

    private PipelineExpressionScope graphExpressionScope(
            PipelineDefinitionSnapshot snapshot, boolean matrixContext, boolean repeatContext) {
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
                        ZoneId.systemDefault().getId()));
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
}

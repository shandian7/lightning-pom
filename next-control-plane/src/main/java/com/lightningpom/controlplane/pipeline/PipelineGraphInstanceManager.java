package com.lightningpom.controlplane.pipeline;

import com.lightningpom.core.pipeline.PipelineConditionInvalidException;
import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGraphPlanner;
import com.lightningpom.core.pipeline.PipelineInstancePlan;
import com.lightningpom.core.pipeline.PipelineInstancePlanner;
import com.lightningpom.core.pipeline.PipelineInstanceSpec;
import com.lightningpom.core.pipeline.PipelineJson;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineMatrix;
import com.lightningpom.core.pipeline.PipelineOutput;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineQueueState;
import com.lightningpom.core.pipeline.PipelineRepeat;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineStageConfig;
import com.lightningpom.core.pipeline.PipelineStageExecution;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineStageRowRole;
import com.lightningpom.core.pipeline.PipelineStageRun;
import com.lightningpom.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.core.pipeline.PipelineStageStatus;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.port.UnitOfWork;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Manages v2 graph stage instance expansion (matrix, repeat/while loops, multi-agent script fan-out),
 * per-instance failure thresholds, retries, and rollup into the parent aggregate stage row.
 */
final class PipelineGraphInstanceManager {

    interface Host {
        void driveRun(PipelineRun run);

        void createGraphTerminal(
                PipelineRun run,
                PipelineStageSnapshot definition,
                PipelineStageStatus status,
                String code,
                String message,
                String reason);

        PipelineStageRun graphAggregate(
                PipelineRun run,
                PipelineStageSnapshot definition,
                PipelineStageStatus status,
                String code,
                String message,
                String reason,
                String matrixValuesJson,
                Instant now);

        PipelineStageRun stageAttempt(
                PipelineRun run,
                PipelineStageSnapshot definition,
                String targetKey,
                PipelineExecutor.Resolved resolved,
                int attempt,
                Instant now,
                PipelineStageExecution execution);

        PipelineExecutor.Resolved resolveGraph(
                PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing);

        Map<String, Object> graphParameters(PipelineRun run);

        Set<String> ancestorKeys(PipelineDefinitionSnapshot snapshot, String stageKey);

        String graphConcurrencyKey(
                PipelineRun run,
                PipelineStageSnapshot definition,
                Map<String, Object> matrixValues,
                Map<String, Object> repeatValues);

        PipelineStageSnapshot definition(PipelineDefinitionSnapshot snapshot, String stageKey);

        boolean matchesOutputType(PipelineParameter.Type type, Object value);

        Map<String, Object> readJsonMap(String json);

        String writeJson(Object value);

        PipelineFeatures features();

        Duration expressionTimeout();
    }

    private final PipelineStore store;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final PipelineMetrics metrics;
    private final PipelineCancellationDispatcher cancellations;
    private final PipelineStagePlanner planner;
    private final Host host;

    PipelineGraphInstanceManager(
            PipelineStore store,
            UnitOfWork unitOfWork,
            Clock clock,
            ObjectMapper mapper,
            PipelineMetrics metrics,
            PipelineCancellationDispatcher cancellations,
            PipelineStagePlanner planner,
            Host host) {
        this.store = store;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.mapper = mapper;
        this.metrics = metrics;
        this.cancellations = cancellations;
        this.planner = planner;
        this.host = host;
    }

    boolean isGraphInstanceStage(PipelineStageSnapshot definition) {
        return definition.orchestration().matrix() != null
                || definition.orchestration().repeat() != null
                || (definition.kind() == PipelineStageKind.SCRIPT
                        && definition.config().agentId() == null
                        && !definition.config().agentIds().isEmpty());
    }

    void createGraphInstanceStage(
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
            host.createGraphTerminal(
                    run,
                    definition,
                    PipelineStageStatus.FAILED,
                    "PIPELINE_LIMIT_EXCEEDED",
                    PipelineExecutor.bounded(failure.getMessage()),
                    null);
            host.driveRun(run);
            return;
        } catch (PipelineConditionInvalidException | PipelineDagDisabledException failure) {
            metrics.expressionError();
            host.createGraphTerminal(
                    run,
                    definition,
                    PipelineStageStatus.FAILED,
                    "EXPRESSION_ERROR",
                    PipelineExecutor.bounded(failure.getMessage()),
                    null);
            host.driveRun(run);
            return;
        }
        long existingInstances = stageRuns.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && stage.execution().parentStageRunId() != null)
                .count();
        if (existingInstances + plan.instances().size() > 500) {
            host.createGraphTerminal(
                    run,
                    definition,
                    PipelineStageStatus.FAILED,
                    "PIPELINE_LIMIT_EXCEEDED",
                    "run instance expansion exceeds 500",
                    null);
            host.driveRun(run);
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
                host.graphAggregate(run, definition, PipelineStageStatus.QUEUED, null, null, null, planJson, now);
        List<PipelineStageRun> aggregates = stageRuns.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && stage.execution().parentStageRunId() == null)
                .toList();
        List<PipelineStageRun> createdAggregates = new ArrayList<>();
        List<PipelineStageRun> createdAttempts = new ArrayList<>();
        for (PipelineInstanceSpec spec : plan.instances()) {
            PipelineStageSnapshot instanceDefinition = instanceDefinition(definition, spec);
            PipelineExecutor.Resolved resolved;
            try {
                resolved = host.resolveGraph(run, instanceDefinition, aggregates);
            } catch (PipelineExecutor.ReferenceGoneException failure) {
                PipelineStageRun failed = graphInstanceAggregate(
                        run,
                        instanceDefinition,
                        parent,
                        spec,
                        PipelineStageStatus.FAILED,
                        "REFERENCE_GONE",
                        PipelineExecutor.bounded(failure.getMessage()),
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
        host.driveRun(run);
    }

    PipelineStageSnapshot instanceDefinition(PipelineStageSnapshot definition, PipelineStageRun attempt) {
        return attempt.targetKey().isEmpty() ? definition : scriptTargetDefinition(definition, attempt.targetKey());
    }

    Map<String, Object> instanceMatrixValues(PipelineStageRun stage) {
        Object values = host.readJsonMap(stage.execution().matrixValuesJson()).get("matrix");
        if (!(values instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }

    Map<String, Object> instanceRepeatValues(PipelineStageRun stage) {
        Map<String, Object> values = host.readJsonMap(stage.execution().matrixValuesJson());
        Map<String, Object> repeat = new LinkedHashMap<>();
        repeat.put("index", values.getOrDefault("repeatIndex", 0));
        repeat.put("item", values.get("repeatItem"));
        repeat.put("outputs", List.of());
        return repeat;
    }

    void rollupGraphInstances(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> rows, Instant now) {
        for (PipelineStageRun parent : rows) {
            if (parent.rowRole() != PipelineStageRowRole.AGGREGATE
                    || parent.execution().parentStageRunId() != null
                    || parent.isTerminal()) {
                continue;
            }
            PipelineStageSnapshot definition = host.definition(snapshot, parent.stageKey());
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
                            stage.execution().outputsJson().getBytes(StandardCharsets.UTF_8).length)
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

    boolean advanceGraphLoops(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> rows, Instant now) {
        boolean changed = false;
        for (PipelineStageRun parent : rows) {
            if (parent.rowRole() != PipelineStageRowRole.AGGREGATE
                    || parent.execution().parentStageRunId() != null
                    || parent.isTerminal()) {
                continue;
            }
            PipelineStageSnapshot definition = host.definition(snapshot, parent.stageKey());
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
                    host.readJsonMap(child.execution().outputsJson())));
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

    boolean startDueGraphInstanceRetries(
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
            PipelineStageSnapshot definition = host.definition(snapshot, aggregate.stageKey());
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
            PipelineExecutor.Resolved resolved;
            try {
                resolved = host.resolveGraph(run, attemptDefinition, topLevelAggregates(rows));
            } catch (PipelineExecutor.ReferenceGoneException failure) {
                store.updateStageAggregate(
                        run.tenantId(),
                        aggregate.id(),
                        PipelineStageStatus.FAILED,
                        "REFERENCE_GONE",
                        PipelineExecutor.bounded(failure.getMessage()),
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

    void restartGraphInstanceStage(
            PipelineRun run,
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
            PipelineExecutor.Resolved resolved;
            try {
                resolved = host.resolveGraph(run, definition, aggregates);
            } catch (PipelineExecutor.ReferenceGoneException failure) {
                store.updateStageAggregate(
                        run.tenantId(),
                        aggregate.id(),
                        PipelineStageStatus.FAILED,
                        "REFERENCE_GONE",
                        PipelineExecutor.bounded(failure.getMessage()),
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
        host.driveRun(run);
    }

    void rollupCancelledGraphInstances(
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
            PipelineStageSnapshot definition = host.definition(snapshot, parent.stageKey());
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
            outputs.put(key, host.readJsonMap(row.execution().outputsJson()));
            statuses.put(key, row.status().name());
            attempts.put(key, row.currentAttempt());
        });
        Map<String, PipelineParameter> parameters = new LinkedHashMap<>();
        snapshot.options().parameters().forEach(parameter -> parameters.put(parameter.name(), parameter));
        return new PipelineInstancePlanner.Environment(
                parameters,
                host.graphParameters(run),
                definitions,
                host.ancestorKeys(snapshot, stage.stageKey()),
                outputs,
                statuses,
                attempts,
                run.id(),
                run.triggerSource(),
                run.execution().chainDepth(),
                clock.instant(),
                ZoneId.systemDefault(),
                host.features(),
                host.expressionTimeout());
    }

    private PipelineStageSnapshot instanceDefinition(PipelineStageSnapshot definition, PipelineInstanceSpec spec) {
        return spec.targetKey().isEmpty() ? definition : scriptTargetDefinition(definition, spec.targetKey());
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
                host.graphConcurrencyKey(run, definition, spec.matrixValues(), repeatValues(spec)),
                PipelineQueueState.WAITING,
                run.execution().priority(),
                now,
                now.plusSeconds(planner.queueTtlSeconds(run)),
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
            PipelineExecutor.Resolved resolved,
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
                host.graphConcurrencyKey(run, definition, spec.matrixValues(), repeatValues(spec)),
                PipelineQueueState.WAITING,
                run.execution().priority(),
                now,
                now.plusSeconds(planner.queueTtlSeconds(run)),
                null,
                null);
        return host.stageAttempt(run, definition, spec.targetKey(), resolved, attempt, now, execution);
    }

    private Map<String, Object> repeatValues(PipelineInstanceSpec spec) {
        Map<String, Object> repeat = new LinkedHashMap<>();
        repeat.put("index", spec.repeatIndex());
        repeat.put("item", spec.repeatItem());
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
                    .map(stage -> host.readJsonMap(stage.execution().outputsJson()))
                    .filter(map -> map.get(output.name()) != null)
                    .toList();
            PipelineMatrix.Collect collect = effectiveCollect(definition, output);
            Object value = switch (collect) {
                case LIST -> values.stream().map(map -> map.get(output.name())).toList();
                case MAP -> {
                    Map<String, Object> map = new LinkedHashMap<>();
                    for (PipelineStageRun child : children) {
                        if (child.status() == PipelineStageStatus.SUCCEEDED
                                && host.readJsonMap(child.execution().outputsJson())
                                                .get(output.name())
                                        != null) {
                            map.put(
                                    child.execution().instanceKey(),
                                    host.readJsonMap(child.execution().outputsJson())
                                            .get(output.name()));
                        }
                    }
                    yield Collections.unmodifiableMap(map);
                }
                case FIRST -> values.isEmpty() ? null : values.getFirst().get(output.name());
            };
            if (value == null) {
                return null;
            }
            if (collect == PipelineMatrix.Collect.FIRST && !host.matchesOutputType(output.type(), value)) {
                return null;
            }
            if (collect != PipelineMatrix.Collect.FIRST && output.type() != PipelineParameter.Type.JSON) {
                return null;
            }
            String json = host.writeJson(value);
            long bytes = json.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > 64 * 1024 || total + bytes > 1024 * 1024) {
                return null;
            }
            total += bytes;
            result.put(output.name(), value);
        }
        return host.writeJson(result);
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
            PipelineExecutor.Resolved resolved;
            try {
                resolved = host.resolveGraph(
                        run, instanceDefinition, topLevelAggregates(store.stages(run.tenantId(), run.id())));
            } catch (PipelineExecutor.ReferenceGoneException failure) {
                aggregates.add(graphInstanceAggregate(
                        run,
                        instanceDefinition,
                        parent,
                        spec,
                        PipelineStageStatus.FAILED,
                        "REFERENCE_GONE",
                        PipelineExecutor.bounded(failure.getMessage()),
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
}

package com.lightningpom.core.pipeline;

import com.lightningpom.core.TenantId;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Structural, reference and expression validation for formatVersion=2 definitions. */
public final class PipelineGraphValidator {

    public static final int MAX_STAGES = 100;
    public static final int MAX_EDGES = 512;
    public static final int MAX_DEPENDENCIES = 32;
    public static final int MAX_ORCHESTRATION_BYTES = 64 * 1024;
    public static final int MAX_SNAPSHOT_BYTES = 4 * 1024 * 1024;
    private static final int MAX_PARAMETERS = 50;
    private static final int MAX_OUTPUTS = 50;
    private static final Set<String> EDGE_TERMINAL_STATUSES =
            Set.of("SUCCESS", "FAILURE", "PARTIAL", "ANY_TERMINAL", "ALWAYS");
    private static final Set<PipelineFailurePolicy> FAILURE_POLICIES = Set.of(
            PipelineFailurePolicy.STOP_PIPELINE, PipelineFailurePolicy.STOP_BRANCH, PipelineFailurePolicy.CONTINUE);
    private static final Pattern PARAMETER_REFERENCE = Pattern.compile("\\$\\{params\\.([A-Za-z_][A-Za-z0-9_]*)\\}");

    private final PipelineValidator references;
    private final PipelineStore definitions;
    private final PipelineDefinitionRevisionStore revisions;
    private final PipelineGrantStore grants;
    private final PipelineFeatures features;
    private final Clock clock;

    public PipelineGraphValidator(PipelineValidator references, PipelineStore definitions, PipelineFeatures features) {
        this(references, definitions, null, features);
    }

    public PipelineGraphValidator(
            PipelineValidator references,
            PipelineStore definitions,
            PipelineDefinitionRevisionStore revisions,
            PipelineFeatures features) {
        this(references, definitions, revisions, null, features, Clock.systemUTC());
    }

    public PipelineGraphValidator(
            PipelineValidator references,
            PipelineStore definitions,
            PipelineDefinitionRevisionStore revisions,
            PipelineGrantStore grants,
            PipelineFeatures features,
            Clock clock) {
        this.references = references;
        this.definitions = definitions;
        this.revisions = revisions;
        this.grants = grants;
        this.features = features == null ? PipelineFeatures.disabled() : features;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public void validate(TenantId tenant, PipelineDraft draft) {
        validate(tenant, draft, null);
    }

    public void validate(TenantId tenant, PipelineDraft draft, UUID currentDefinitionId) {
        features.requireDefinition(2);
        if (draft == null || draft.options() == null || draft.options().formatVersion() != 2) {
            throw new PipelineFormatUnsupportedException("v2 graph validation requires formatVersion=2");
        }
        validateOptions(draft.options());
        List<PipelineDraft.Stage> stages = draft.stages();
        if (stages == null || stages.isEmpty()) {
            throw new PipelineGraphInvalidException("a pipeline needs at least one stage");
        }
        if (stages.size() > MAX_STAGES) {
            throw new PipelineLimitExceededException("a v2 pipeline has at most " + MAX_STAGES + " stages");
        }
        Map<String, PipelineDraft.Stage> byKey = indexStages(stages);
        long pipelineBarriers = stages.stream()
                .filter(stage -> stage.kind() == PipelineStageKind.APPROVAL
                        && stage.orchestration().approval() != null
                        && stage.orchestration().approval().scope() == PipelineApprovalPolicy.Scope.PIPELINE)
                .count();
        if (pipelineBarriers > 1) {
            throw new PipelineGraphInvalidException("a pipeline can declare at most one PIPELINE approval barrier");
        }
        validateEdges(byKey);
        List<String> topological = topologicalOrder(byKey);
        Map<String, Set<String>> ancestors = ancestors(byKey, topological);
        validateRootsAndReachability(byKey);
        validateFinalizers(byKey);
        Map<String, PipelineExpressionType> parameterTypes = parameterTypes(draft.options());
        int edgeCount = 0;
        int snapshotBytes = 256;
        Set<String> runOutputNames = new HashSet<>();
        for (PipelineDraft.Stage stage : stages) {
            edgeCount += stage.dependsOn().size();
            snapshotBytes +=
                    stage.configJson() == null ? 0 : stage.configJson().getBytes(StandardCharsets.UTF_8).length;
            snapshotBytes += PipelineJson.writeDependencies(stage.dependsOn()).getBytes(StandardCharsets.UTF_8).length;
            snapshotBytes +=
                    PipelineJson.writeStageOrchestration(stage.orchestration()).getBytes(StandardCharsets.UTF_8).length;
            validateStage(tenant, stage, byKey, ancestors, parameterTypes, currentDefinitionId);
            for (PipelineOutput output : stage.orchestration().outputs()) {
                if (!runOutputNames.add(output.name())) {
                    throw new PipelineGraphInvalidException("run output names must be unique: " + output.name());
                }
            }
        }
        if (edgeCount > MAX_EDGES) {
            throw new PipelineLimitExceededException("a v2 pipeline has at most " + MAX_EDGES + " dependency edges");
        }
        if (snapshotBytes > MAX_SNAPSHOT_BYTES) {
            throw new PipelineLimitExceededException("definition snapshot exceeds 4 MiB");
        }
    }

    private void validateOptions(PipelineDefinitionOptions options) {
        if (options.maxParallelStages() < 1 || options.maxParallelStages() > 64) {
            throw new PipelineLimitExceededException("maxParallelStages must be between 1 and 64");
        }
        if (options.maxParallelInstances() < 1 || options.maxParallelInstances() > 500) {
            throw new PipelineLimitExceededException("maxParallelInstances must be between 1 and 500");
        }
        if (!FAILURE_POLICIES.contains(options.defaultFailurePolicy())) {
            throw new PipelineGraphInvalidException(
                    "v2 defaultFailurePolicy must be STOP_PIPELINE, STOP_BRANCH or CONTINUE");
        }
        if (options.runTimeoutSeconds() < 60 || options.runTimeoutSeconds() > 604800) {
            throw new PipelineLimitExceededException("runTimeoutSeconds must be between 60 and 604800");
        }
        if (options.parameters().size() > MAX_PARAMETERS) {
            throw new PipelineLimitExceededException("a pipeline has at most 50 parameters");
        }
        Set<String> parameterNames = new HashSet<>();
        for (PipelineParameter parameter : options.parameters()) {
            if (parameter.name() == null
                    || !parameter.name().matches("[A-Za-z_][A-Za-z0-9_]*")
                    || !parameterNames.add(parameter.name())) {
                throw new PipelineGraphInvalidException("parameter names must be unique identifiers");
            }
            if (parameter.type() == PipelineParameter.Type.SECRET && parameter.defaultValue() != null) {
                throw new PipelineGraphInvalidException("SECRET parameters cannot declare a default value");
            }
            if (parameter.required() && parameter.defaultValue() != null) {
                throw new PipelineGraphInvalidException("a required parameter cannot also declare a default");
            }
            if (!parameter.enumValues().isEmpty()) {
                if (new HashSet<>(parameter.enumValues()).size()
                                != parameter.enumValues().size()
                        || parameter.enumValues().stream().anyMatch(value -> value == null || value.length() > 4096)) {
                    throw new PipelineGraphInvalidException("parameter enum values must be distinct and bounded");
                }
            }
            int limit = parameter.type() == PipelineParameter.Type.JSON ? 256 * 1024 : 64 * 1024;
            if (parameter.defaultValue() != null
                    && PipelineJson.writeValue(parameter.defaultValue()).getBytes(StandardCharsets.UTF_8).length
                            > limit) {
                throw new PipelineLimitExceededException("parameter default exceeds its size limit");
            }
        }
        PipelineConcurrency concurrency = options.concurrency();
        if (concurrency != null) {
            if (concurrency.maxActiveRuns() > 100) {
                throw new PipelineLimitExceededException("maxActiveRuns must be between 1 and 100");
            }
            if (concurrency.maxActiveStages() < 1 || concurrency.maxActiveStages() > 200) {
                throw new PipelineLimitExceededException("maxActiveStages must be between 1 and 200");
            }
            if (concurrency.queueTtlSeconds() < 60 || concurrency.queueTtlSeconds() > 86400) {
                throw new PipelineLimitExceededException("queueTtlSeconds must be between 60 and 86400");
            }
            validateConcurrencyKey(concurrency.key(), parameterNames);
        }
    }

    private Map<String, PipelineDraft.Stage> indexStages(List<PipelineDraft.Stage> stages) {
        Map<String, PipelineDraft.Stage> byKey = new LinkedHashMap<>();
        Set<Integer> positions = new HashSet<>();
        for (PipelineDraft.Stage stage : stages) {
            if (stage == null
                    || stage.stageKey() == null
                    || !stage.stageKey().matches("[a-z][a-z0-9_-]{0,63}")
                    || byKey.containsKey(stage.stageKey())) {
                throw new PipelineGraphInvalidException("stageKey must be unique and match [a-z][a-z0-9_-]{0,63}");
            }
            if (!positions.add(stage.positionIndex())) {
                throw new PipelineGraphInvalidException("positionIndex must be unique");
            }
            if (stage.kind() == null || stage.config() == null || stage.configJson() == null) {
                throw new PipelineGraphInvalidException("every stage needs kind, config and configJson");
            }
            if (stage.configJson().getBytes(StandardCharsets.UTF_8).length > PipelineValidator.MAX_CONFIG_BYTES) {
                throw new PipelineLimitExceededException("stage config_json exceeds 16 KiB");
            }
            if (stage.parallelGroup() != null && !stage.parallelGroup().isBlank()) {
                throw new PipelineGraphInvalidException("v2 stages cannot declare parallelGroup");
            }
            if (!FAILURE_POLICIES.contains(stage.failurePolicy())) {
                throw new PipelineGraphInvalidException("v2 stage failurePolicy is invalid");
            }
            byKey.put(stage.stageKey(), stage);
        }
        return Map.copyOf(byKey);
    }

    private void validateEdges(Map<String, PipelineDraft.Stage> byKey) {
        int total = 0;
        for (PipelineDraft.Stage stage : byKey.values()) {
            if (stage.dependsOn().size() > MAX_DEPENDENCIES) {
                throw new PipelineLimitExceededException("a stage has at most 32 dependencies");
            }
            Set<String> seen = new HashSet<>();
            for (PipelineDependency dependency : stage.dependsOn()) {
                total++;
                if (dependency == null
                        || dependency.stageKey() == null
                        || dependency.stageKey().equals(stage.stageKey())
                        || !seen.add(dependency.stageKey())) {
                    throw new PipelineGraphInvalidException(
                            "dependency edges must be distinct and cannot self-reference");
                }
                PipelineDraft.Stage upstream = byKey.get(dependency.stageKey());
                if (upstream == null) {
                    throw new PipelineGraphInvalidException(
                            "dependency references a missing stage: " + dependency.stageKey());
                }
                if (!upstream.enabled()) {
                    throw new PipelineGraphInvalidException(
                            "dependency references a disabled stage: " + dependency.stageKey());
                }
            }
        }
        if (total > MAX_EDGES) {
            throw new PipelineLimitExceededException("a v2 pipeline has at most " + MAX_EDGES + " dependency edges");
        }
    }

    private List<String> topologicalOrder(Map<String, PipelineDraft.Stage> byKey) {
        Map<String, Integer> indegree = new HashMap<>();
        Map<String, List<String>> dependents = new HashMap<>();
        for (PipelineDraft.Stage stage : byKey.values()) {
            indegree.put(stage.stageKey(), stage.dependsOn().size());
            for (PipelineDependency dependency : stage.dependsOn()) {
                dependents
                        .computeIfAbsent(dependency.stageKey(), _ -> new ArrayList<>())
                        .add(stage.stageKey());
            }
        }
        PriorityQueue<PipelineDraft.Stage> ready =
                new PriorityQueue<>(Comparator.comparingInt(PipelineDraft.Stage::positionIndex)
                        .thenComparing(PipelineDraft.Stage::stageKey));
        byKey.values().stream()
                .filter(stage -> indegree.get(stage.stageKey()) == 0)
                .forEach(ready::add);
        List<String> ordered = new ArrayList<>();
        while (!ready.isEmpty()) {
            PipelineDraft.Stage stage = ready.remove();
            ordered.add(stage.stageKey());
            for (String dependent : dependents.getOrDefault(stage.stageKey(), List.of())) {
                int remaining = indegree.merge(dependent, -1, Integer::sum);
                if (remaining == 0) {
                    ready.add(byKey.get(dependent));
                }
            }
        }
        if (ordered.size() != byKey.size()) {
            throw new PipelineGraphInvalidException("pipeline dependency graph contains a cycle");
        }
        return List.copyOf(ordered);
    }

    private Map<String, Set<String>> ancestors(Map<String, PipelineDraft.Stage> byKey, List<String> topological) {
        Map<String, Set<String>> ancestors = new HashMap<>();
        for (String key : topological) {
            Set<String> upstream = new LinkedHashSet<>();
            for (PipelineDependency dependency : byKey.get(key).dependsOn()) {
                upstream.add(dependency.stageKey());
                upstream.addAll(ancestors.get(dependency.stageKey()));
            }
            ancestors.put(key, Set.copyOf(upstream));
        }
        return Map.copyOf(ancestors);
    }

    private void validateRootsAndReachability(Map<String, PipelineDraft.Stage> byKey) {
        List<PipelineDraft.Stage> roots = byKey.values().stream()
                .filter(stage -> stage.enabled()
                        && stage.runIf() == PipelineRunIf.ON_SUCCESS
                        && stage.dependsOn().isEmpty())
                .toList();
        if (roots.isEmpty()) {
            throw new PipelineGraphInvalidException("a v2 pipeline needs an enabled root stage");
        }
        Map<String, List<String>> dependents = new HashMap<>();
        for (PipelineDraft.Stage stage : byKey.values()) {
            for (PipelineDependency dependency : stage.dependsOn()) {
                dependents
                        .computeIfAbsent(dependency.stageKey(), _ -> new ArrayList<>())
                        .add(stage.stageKey());
            }
        }
        Set<String> reachable = new HashSet<>();
        Deque<String> pending = new ArrayDeque<>();
        roots.forEach(stage -> pending.add(stage.stageKey()));
        while (!pending.isEmpty()) {
            String key = pending.remove();
            PipelineDraft.Stage stage = byKey.get(key);
            if (!reachable.add(key) || !stage.enabled() || stage.runIf() != PipelineRunIf.ON_SUCCESS) {
                continue;
            }
            pending.addAll(dependents.getOrDefault(key, List.of()));
        }
        for (PipelineDraft.Stage stage : byKey.values()) {
            if (stage.enabled() && stage.runIf() == PipelineRunIf.ON_SUCCESS && !reachable.contains(stage.stageKey())) {
                throw new PipelineGraphInvalidException(
                        "stage is unreachable from an enabled root: " + stage.stageKey());
            }
        }
    }

    private void validateFinalizers(Map<String, PipelineDraft.Stage> byKey) {
        int lastNonFinalizer = byKey.values().stream()
                .filter(stage -> stage.runIf() == PipelineRunIf.ON_SUCCESS)
                .mapToInt(PipelineDraft.Stage::positionIndex)
                .max()
                .orElse(-1);
        for (PipelineDraft.Stage stage : byKey.values()) {
            boolean finalizer = stage.runIf() != PipelineRunIf.ON_SUCCESS;
            if (finalizer) {
                if (!stage.dependsOn().isEmpty()
                        || !Set.of(PipelineStageKind.SCRIPT, PipelineStageKind.NOTIFY, PipelineStageKind.PIPELINE)
                                .contains(stage.kind())
                        || stage.positionIndex() <= lastNonFinalizer) {
                    throw new PipelineGraphInvalidException("finalizer dependencies, kind or position are invalid");
                }
            }
        }
        for (PipelineDraft.Stage stage : byKey.values()) {
            for (PipelineDependency dependency : stage.dependsOn()) {
                if (byKey.get(dependency.stageKey()).runIf() != PipelineRunIf.ON_SUCCESS) {
                    throw new PipelineGraphInvalidException("a finalizer cannot be used as a dependency");
                }
            }
        }
    }

    private void validateStage(
            TenantId tenant,
            PipelineDraft.Stage stage,
            Map<String, PipelineDraft.Stage> byKey,
            Map<String, Set<String>> ancestors,
            Map<String, PipelineExpressionType> parameterTypes,
            UUID currentDefinitionId) {
        if (stage.timeoutSeconds() < 1 || stage.timeoutSeconds() > 86400) {
            throw new PipelineLimitExceededException("v2 stage timeoutSeconds must be between 1 and 86400");
        }
        PipelineStageSnapshot snapshot = snapshot(stage);
        references.validateKindFields(stage.kind(), stage.config());
        Map<String, PipelineStageSnapshot> direct = new HashMap<>();
        for (PipelineDependency dependency : stage.dependsOn()) {
            direct.put(dependency.stageKey(), snapshot(byKey.get(dependency.stageKey())));
        }
        if (stage.kind() == PipelineStageKind.APPROVAL) {
            validateApproval(stage);
        } else if (stage.kind() != PipelineStageKind.PIPELINE) {
            references.validateConfig(tenant, snapshot, direct);
        }
        validateReleaseDependencies(stage, byKey);
        PipelineStageOrchestration orchestration = stage.orchestration();
        validateJoin(stage, orchestration.join());
        validateRetry(stage, orchestration.retry(), byKey, ancestors, parameterTypes);
        validateExpressions(stage, byKey, ancestors, parameterTypes);
        validateMatrix(stage, orchestration.matrix(), byKey, ancestors, parameterTypes);
        validateRepeat(stage, orchestration.repeat(), byKey, ancestors, parameterTypes);
        if (orchestration.matrix() != null
                && orchestration.repeat() != null
                && stage.kind() != PipelineStageKind.SCRIPT
                && stage.kind() != PipelineStageKind.PIPELINE) {
            throw new PipelineGraphInvalidException("matrix and repeat can only be combined on SCRIPT or PIPELINE");
        }
        validateSubPipeline(
                tenant, stage, orchestration.pipeline(), currentDefinitionId, byKey, ancestors, parameterTypes);
        validateOutputs(stage, orchestration.outputs());
        if (orchestration.concurrencyKey() != null
                && (orchestration.concurrencyKey().isBlank()
                        || orchestration.concurrencyKey().length() > 128)) {
            throw new PipelineGraphInvalidException("concurrencyKey must be 1 to 128 characters");
        }
        if (stage.kind() == PipelineStageKind.APPROVAL && orchestration.approval() == null) {
            throw new PipelineGraphInvalidException("APPROVAL requires an approval policy");
        }
        if (stage.kind() != PipelineStageKind.APPROVAL && orchestration.approval() != null) {
            throw new PipelineGraphInvalidException("only APPROVAL stages can declare an approval policy");
        }
        if (stage.kind() == PipelineStageKind.PIPELINE && orchestration.pipeline() == null) {
            throw new PipelineGraphInvalidException("PIPELINE stages require a sub-pipeline declaration");
        }
        if (stage.kind() != PipelineStageKind.PIPELINE && orchestration.pipeline() != null) {
            throw new PipelineGraphInvalidException("only PIPELINE stages can declare a sub-pipeline");
        }
        int orchestrationBytes =
                PipelineJson.writeStageOrchestration(orchestration).getBytes(StandardCharsets.UTF_8).length;
        if (orchestrationBytes > MAX_ORCHESTRATION_BYTES) {
            throw new PipelineLimitExceededException("stage orchestration exceeds 64 KiB");
        }
    }

    private void validateReleaseDependencies(PipelineDraft.Stage stage, Map<String, PipelineDraft.Stage> byKey) {
        if (stage.kind() != PipelineStageKind.RELEASE) {
            return;
        }
        Set<String> direct = new HashSet<>();
        stage.dependsOn().forEach(dependency -> direct.add(dependency.stageKey()));
        for (String upstream : stage.config().upstreams()) {
            if (!direct.contains(upstream) || byKey.get(upstream).kind() != PipelineStageKind.BUILD) {
                throw new PipelineGraphInvalidException("RELEASE upstreamStageKeys must be direct BUILD dependencies");
            }
        }
    }

    private void validateApproval(PipelineDraft.Stage stage) {
        PipelineStageConfig config = stage.config();
        if (config.approverIds().isEmpty()
                || config.approverIds().size() > 50
                || new HashSet<>(config.approverIds()).size()
                        != config.approverIds().size()
                || config.approvalTimeoutSeconds() == null
                || config.approvalTimeoutSeconds() < 60
                || config.approvalTimeoutSeconds() > 604800
                || !"FAIL".equals(config.approvalTimeoutAction())) {
            throw new PipelineGraphInvalidException("APPROVAL needs 1 to 50 distinct approvers and a valid timeout");
        }
        PipelineApprovalPolicy policy = stage.orchestration().approval();
        if (policy == null
                || policy.quorum() < 1
                || policy.quorum() > config.approverIds().size()
                || !"FAIL".equals(policy.onReject())) {
            throw new PipelineGraphInvalidException("APPROVAL quorum or rejection policy is invalid");
        }
        if ((policy.scope() == PipelineApprovalPolicy.Scope.BRANCH || policy.quorum() > 1) && !features.joins()) {
            throw new PipelineDagDisabledException("BRANCH and quorum approvals are disabled");
        }
    }

    private void validateJoin(PipelineDraft.Stage stage, PipelineJoin join) {
        if (join == null) {
            return;
        }
        if (join.mode() == PipelineJoin.Mode.ALL) {
            if (join.quorum() != null || join.cancelRemaining()) {
                throw new PipelineGraphInvalidException("ALL joins cannot declare a quorum or cancelRemaining");
            }
            return;
        }
        if (!features.joins()) {
            throw new PipelineDagDisabledException("ANY/QUORUM joins are disabled");
        }
        if (join.mode() == PipelineJoin.Mode.QUORUM
                && (join.quorum() == null
                        || join.quorum() < 1
                        || join.quorum() > stage.dependsOn().size())) {
            throw new PipelineGraphInvalidException("QUORUM must be between 1 and the dependency count");
        }
    }

    private void validateRetry(
            PipelineDraft.Stage stage,
            PipelineRetry retry,
            Map<String, PipelineDraft.Stage> byKey,
            Map<String, Set<String>> ancestors,
            Map<String, PipelineExpressionType> parameterTypes) {
        if (retry == null) {
            return;
        }
        if (stage.kind() == PipelineStageKind.APPROVAL || stage.kind() == PipelineStageKind.NOTIFY) {
            throw new PipelineGraphInvalidException("APPROVAL and NOTIFY do not support stage retry");
        }
        if (retry.maxAttempts() < 1 || retry.maxAttempts() > 10) {
            throw new PipelineLimitExceededException("retry.maxAttempts must be between 1 and 10");
        }
        if (stage.kind() == PipelineStageKind.RELEASE && retry.maxAttempts() > 1) {
            // A retry re-publishes the same files. That is only safe when every target explicitly allows
            // replacement; an append-only or fail-if-present target would make the second attempt differ.
            boolean idempotent = stage.config() != null
                    && !stage.config().targets().isEmpty()
                    && stage.config().targets().stream().allMatch(PipelineReleaseTargetConfig::replaceExisting);
            if (!idempotent) {
                throw new PipelineGraphInvalidException(
                        "RELEASE retry requires every target to declare replaceExisting=true");
            }
        }
        if (retry.initialDelaySeconds() < 0
                || retry.maxDelaySeconds() < retry.initialDelaySeconds()
                || retry.maxDelaySeconds() > 86400
                || retry.retryOn().isEmpty()) {
            throw new PipelineGraphInvalidException("retry backoff or retryOn is invalid");
        }
        if (retry.retryIf() != null) {
            Set<String> allowed = new HashSet<>(ancestors.get(stage.stageKey()));
            allowed.add(stage.stageKey());
            PipelineExpressionType type = compile(
                    retry.retryIf(),
                    byKey,
                    allowed,
                    parameterTypes,
                    stage.orchestration().matrix() != null,
                    stage.orchestration().repeat() != null);
            requireBoolean(retry.retryIf(), type);
        }
    }

    private void validateExpressions(
            PipelineDraft.Stage stage,
            Map<String, PipelineDraft.Stage> byKey,
            Map<String, Set<String>> ancestors,
            Map<String, PipelineExpressionType> parameterTypes) {
        boolean hasExpression = stage.orchestration().when() != null
                || stage.dependsOn().stream()
                        .anyMatch(dependency -> !EDGE_TERMINAL_STATUSES.contains(dependency.when()));
        if (hasExpression && !features.conditions()) {
            throw new PipelineDagDisabledException("pipeline conditions are disabled");
        }
        if (stage.orchestration().when() != null) {
            PipelineExpressionType type = compile(
                    stage.orchestration().when(), byKey, ancestors.get(stage.stageKey()), parameterTypes, false, false);
            requireBoolean(stage.orchestration().when(), type);
        }
        for (PipelineDependency dependency : stage.dependsOn()) {
            if (EDGE_TERMINAL_STATUSES.contains(dependency.when())) {
                continue;
            }
            Set<String> allowed = new HashSet<>(ancestors.get(dependency.stageKey()));
            allowed.add(dependency.stageKey());
            PipelineExpressionType type = compile(dependency.when(), byKey, allowed, parameterTypes, false, false);
            requireBoolean(dependency.when(), type);
        }
    }

    private void validateMatrix(
            PipelineDraft.Stage stage,
            PipelineMatrix matrix,
            Map<String, PipelineDraft.Stage> byKey,
            Map<String, Set<String>> ancestors,
            Map<String, PipelineExpressionType> parameterTypes) {
        if (matrix == null) {
            return;
        }
        if (!features.matrix()) {
            throw new PipelineDagDisabledException("pipeline matrices are disabled");
        }
        if (stage.kind() == PipelineStageKind.APPROVAL || matrix.axes().isEmpty()) {
            throw new PipelineGraphInvalidException("matrix needs axes and cannot be used by APPROVAL");
        }
        if (matrix.maxInstances() < 1 || matrix.maxInstances() > 100) {
            throw new PipelineLimitExceededException("matrix.maxInstances must be between 1 and 100");
        }
        long literalInstances = 1;
        for (Map.Entry<String, Object> axis : matrix.axes().entrySet()) {
            if (axis.getValue() instanceof List<?> values) {
                if (values.isEmpty() || values.size() > 100) {
                    throw new PipelineLimitExceededException("matrix axis lists need 1 to 100 values");
                }
                literalInstances *= values.size();
            } else if (axis.getValue() instanceof String expression) {
                PipelineExpressionType type =
                        compile(expression, byKey, ancestors.get(stage.stageKey()), parameterTypes, false, false);
                if (!Set.of(PipelineExpressionType.LIST, PipelineExpressionType.JSON, PipelineExpressionType.ANY)
                        .contains(type)) {
                    throw new PipelineConditionInvalidException("matrix axis expression must return a list");
                }
                literalInstances = matrix.maxInstances();
            } else {
                throw new PipelineGraphInvalidException("matrix axis values must be lists or expressions");
            }
            if (literalInstances > matrix.maxInstances()) {
                throw new PipelineLimitExceededException("matrix expansion exceeds maxInstances");
            }
        }
        if (literalInstances + matrix.include().size() > matrix.maxInstances()) {
            throw new PipelineLimitExceededException("matrix include entries exceed maxInstances");
        }
        if (matrix.failureMode() == PipelineMatrix.FailureMode.QUORUM
                && (matrix.quorum() == null || matrix.quorum() < 1 || matrix.quorum() > matrix.maxInstances())) {
            throw new PipelineGraphInvalidException("matrix QUORUM is invalid");
        }
        if (matrix.failureMode() != PipelineMatrix.FailureMode.QUORUM && matrix.quorum() != null) {
            throw new PipelineGraphInvalidException("matrix quorum is only valid for QUORUM failure mode");
        }
        if (matrix.maxFailures() != null && matrix.maxFailures() < 1) {
            throw new PipelineGraphInvalidException("matrix.maxFailures must be positive");
        }
    }

    private void validateRepeat(
            PipelineDraft.Stage stage,
            PipelineRepeat repeat,
            Map<String, PipelineDraft.Stage> byKey,
            Map<String, Set<String>> ancestors,
            Map<String, PipelineExpressionType> parameterTypes) {
        if (repeat == null) {
            return;
        }
        if (!features.loops()) {
            throw new PipelineDagDisabledException("pipeline loops are disabled");
        }
        if (stage.kind() == PipelineStageKind.APPROVAL) {
            throw new PipelineGraphInvalidException("APPROVAL cannot be repeated");
        }
        if (repeat.maxIterations() < 1
                || repeat.maxIterations() > 100
                || repeat.maxParallel() < 1
                || repeat.maxParallel() > 8) {
            throw new PipelineLimitExceededException("repeat iteration or parallelism limit is invalid");
        }
        if (repeat.mode() == PipelineRepeat.Mode.WHILE && repeat.maxParallel() != 1) {
            throw new PipelineGraphInvalidException("WHILE repeat requires maxParallel=1");
        }
        String condition = repeat.mode() == PipelineRepeat.Mode.FOR_EACH ? repeat.items() : repeat.when();
        if (condition == null || condition.isBlank()) {
            throw new PipelineGraphInvalidException("repeat requires items or a WHILE condition");
        }
        PipelineExpressionType type =
                compile(condition, byKey, ancestors.get(stage.stageKey()), parameterTypes, false, true);
        if (repeat.mode() == PipelineRepeat.Mode.WHILE) {
            requireBoolean(condition, type);
        } else if (!Set.of(PipelineExpressionType.LIST, PipelineExpressionType.JSON, PipelineExpressionType.ANY)
                .contains(type)) {
            throw new PipelineConditionInvalidException("FOR_EACH items must be a list");
        }
        if (repeat.breakWhen() != null) {
            PipelineExpressionType breakType =
                    compile(repeat.breakWhen(), byKey, ancestors.get(stage.stageKey()), parameterTypes, false, true);
            requireBoolean(repeat.breakWhen(), breakType);
        }
        if (repeat.failureMode() == PipelineMatrix.FailureMode.QUORUM
                && (repeat.maxFailures() == null || repeat.maxFailures() < 1)) {
            throw new PipelineGraphInvalidException("repeat QUORUM requires maxFailures");
        }
    }

    private void validateSubPipeline(
            TenantId tenant,
            PipelineDraft.Stage stage,
            PipelineSubPipeline pipeline,
            UUID currentDefinitionId,
            Map<String, PipelineDraft.Stage> byKey,
            Map<String, Set<String>> ancestors,
            Map<String, PipelineExpressionType> parameterTypes) {
        if (pipeline == null) {
            return;
        }
        if (!features.subpipelines()) {
            throw new PipelineDagDisabledException("sub-pipelines are disabled");
        }
        UUID targetId;
        try {
            targetId = UUID.fromString(pipeline.definitionId());
        } catch (IllegalArgumentException _) {
            throw new PipelineGraphInvalidException("sub-pipeline definitionId must be a UUID");
        }
        if (currentDefinitionId != null && currentDefinitionId.equals(targetId)) {
            throw new PipelineGraphInvalidException("sub-pipeline call graph contains a cycle");
        }
        Set<DefinitionRef> path = new HashSet<>();
        if (currentDefinitionId != null) {
            path.add(new DefinitionRef(tenant.value(), currentDefinitionId));
        }
        PipelineDefinitionSnapshot target =
                validateSubPipelineGraph(tenant, currentDefinitionId, targetId, pipeline.version(), path, 1);
        validateSubPipelineMappings(stage, pipeline, target, byKey, ancestors.get(stage.stageKey()), parameterTypes);
    }

    private PipelineDefinitionSnapshot validateSubPipelineGraph(
            TenantId tenant,
            UUID currentDefinitionId,
            UUID targetId,
            Long version,
            Set<DefinitionRef> path,
            int depth) {
        if (depth > 8) {
            throw new PipelineLimitExceededException("sub-pipeline call depth exceeds 8");
        }
        ResolvedSubPipeline resolved = resolveSubPipeline(tenant, currentDefinitionId, targetId, version);
        DefinitionRef targetRef = new DefinitionRef(resolved.tenant().value(), targetId);
        if (!path.add(targetRef)) {
            throw new PipelineGraphInvalidException("sub-pipeline call graph contains a cycle");
        }
        try {
            PipelineDefinitionSnapshot target = resolved.snapshot();
            for (PipelineStageSnapshot stage : target.stages()) {
                PipelineSubPipeline child = stage.orchestration().pipeline();
                if (child != null) {
                    UUID childId;
                    try {
                        childId = UUID.fromString(child.definitionId());
                    } catch (IllegalArgumentException _) {
                        throw new PipelineGraphInvalidException("sub-pipeline definitionId must be a UUID");
                    }
                    validateSubPipelineGraph(resolved.tenant(), targetId, childId, child.version(), path, depth + 1);
                }
            }
            return target;
        } finally {
            path.remove(targetRef);
        }
    }

    /**
     * A sub-pipeline id resolves inside the caller's tenant first. A foreign id needs this tenant's
     * OUTBOUND grant for exactly the caller/callee pair, the counterparty's INBOUND mirror, and the
     * {@code CALL} scope on both sides; the grant row names the tenant the callee lives in.
     */
    private ResolvedSubPipeline resolveSubPipeline(
            TenantId tenant, UUID currentDefinitionId, UUID targetId, Long version) {
        PipelineDefinition local =
                definitions.findDefinition(tenant.value(), targetId).orElse(null);
        if (local != null) {
            return new ResolvedSubPipeline(tenant, snapshot(tenant, targetId, version, local));
        }
        if (!features.crossTenant()) {
            throw new PipelineGraphInvalidException("sub-pipeline definition does not exist");
        }
        if (grants == null || currentDefinitionId == null) {
            throw new PipelineGrantInvalidException("cross-tenant sub-pipeline requires a CALL grant");
        }
        PipelineGrant outbound = grants.findOutbound(tenant.value(), currentDefinitionId, targetId)
                .orElseThrow(
                        () -> new PipelineGrantInvalidException("cross-tenant sub-pipeline requires a CALL grant"));
        PipelineGrant inbound =
                grants.find(outbound.counterpartyTenantId(), outbound.id()).orElse(null);
        var blocker = PipelineGrantValidator.callBlocker(
                outbound, inbound, tenant.value(), currentDefinitionId, targetId, clock.instant());
        if (blocker.isPresent()) {
            if ("GRANT_EXPIRED".equals(blocker.get())) {
                throw new PipelineGrantExpiredException("pipeline grant has expired");
            }
            throw new PipelineGrantInvalidException("pipeline grant does not cover this sub-pipeline call");
        }
        TenantId targetTenant = new TenantId(outbound.counterpartyTenantId());
        PipelineDefinition foreign = definitions
                .findDefinition(targetTenant.value(), targetId)
                .orElseThrow(() -> new PipelineGraphInvalidException("sub-pipeline definition does not exist"));
        return new ResolvedSubPipeline(targetTenant, snapshot(targetTenant, targetId, version, foreign));
    }

    private PipelineDefinitionSnapshot snapshot(
            TenantId tenant, UUID targetId, Long version, PipelineDefinition current) {
        if (!current.enabled()) {
            throw new PipelineGraphInvalidException("sub-pipeline definition is disabled");
        }
        PipelineDefinitionSnapshot target;
        if (version != null) {
            if (version < 1 || revisions == null) {
                throw new PipelineFormatUnsupportedException("requested sub-pipeline version is unavailable");
            }
            target = revisions
                    .findSnapshot(tenant.value(), targetId, version.intValue())
                    .orElseThrow(() ->
                            new PipelineFormatUnsupportedException("requested sub-pipeline version is unavailable"));
        } else {
            target = PipelineDefinitionSnapshot.ofAll(current);
        }
        if (!target.enabled()) {
            throw new PipelineGraphInvalidException("sub-pipeline revision is disabled");
        }
        return target;
    }

    private record DefinitionRef(UUID tenantId, UUID definitionId) {}

    private record ResolvedSubPipeline(TenantId tenant, PipelineDefinitionSnapshot snapshot) {}

    private void validateSubPipelineMappings(
            PipelineDraft.Stage stage,
            PipelineSubPipeline pipeline,
            PipelineDefinitionSnapshot target,
            Map<String, PipelineDraft.Stage> byKey,
            Set<String> ancestors,
            Map<String, PipelineExpressionType> parentParameterTypes) {
        if (!features.conditions()) {
            throw new PipelineDagDisabledException("pipeline conditions are disabled");
        }
        if (pipeline.parameters().size() > MAX_PARAMETERS
                || pipeline.outputMapping().size() > MAX_OUTPUTS
                || pipeline.artifactMapping().size() > MAX_OUTPUTS) {
            throw new PipelineLimitExceededException("sub-pipeline mapping exceeds its entry limit");
        }
        Map<String, PipelineExpressionType> childParameterTypes = parameterTypes(target.options());
        PipelineExpressionScope parentScope = expressionScope(
                byKey,
                ancestors,
                parentParameterTypes,
                stage.orchestration().matrix() != null,
                stage.orchestration().repeat() != null);
        for (Map.Entry<String, String> mapping : pipeline.parameters().entrySet()) {
            if (!childParameterTypes.containsKey(mapping.getKey())) {
                throw new PipelineGraphInvalidException(
                        "sub-pipeline mapping names an unknown parameter: " + mapping.getKey());
            }
            PipelineExpressionCompiler.compileMapping(mapping.getValue(), parentScope);
        }
        for (PipelineParameter parameter : target.options().parameters()) {
            if (parameter.required()
                    && parameter.defaultValue() == null
                    && !pipeline.parameters().containsKey(parameter.name())) {
                throw new PipelineGraphInvalidException("sub-pipeline parameter is required: " + parameter.name());
            }
        }
        Set<String> parentOutputs = stage.orchestration().outputs().stream()
                .map(PipelineOutput::name)
                .collect(java.util.stream.Collectors.toSet());
        PipelineExpressionScope childScope = new PipelineExpressionScope(childParameterTypes, Map.of(), false, false);
        for (Map.Entry<String, String> mapping : pipeline.outputMapping().entrySet()) {
            if (!parentOutputs.contains(mapping.getKey())) {
                throw new PipelineGraphInvalidException(
                        "sub-pipeline output mapping names an undeclared output: " + mapping.getKey());
            }
            PipelineExpressionCompiler.compileMapping(mapping.getValue(), childScope);
        }
        for (String expression : pipeline.artifactMapping().values()) {
            PipelineExpressionCompiler.compileMapping(expression, childScope);
        }
    }

    private void validateOutputs(PipelineDraft.Stage stage, List<PipelineOutput> outputs) {
        if (outputs.size() > MAX_OUTPUTS) {
            throw new PipelineLimitExceededException("a stage has at most 50 outputs");
        }
        Set<String> names = new HashSet<>();
        int bytes = 0;
        for (PipelineOutput output : outputs) {
            if (output.name() == null
                    || !output.name().matches("[A-Za-z_][A-Za-z0-9_]*")
                    || !names.add(output.name())
                    || output.from() == null
                    || output.from().isBlank()
                    || output.from().length() > PipelineExpressionCompiler.MAX_EXPRESSION_BYTES) {
                throw new PipelineGraphInvalidException("stage output name or source is invalid");
            }
            PipelineMatrix.Collect collect = effectiveCollect(stage, output);
            if ((stage.orchestration().matrix() != null || stage.orchestration().repeat() != null)
                    && collect != PipelineMatrix.Collect.FIRST
                    && output.type() != PipelineParameter.Type.JSON) {
                throw new PipelineGraphInvalidException("LIST/MAP aggregated outputs must use JSON type");
            }
            bytes += output.name().length() + output.from().length();
            bytes += PipelineJson.writeValue(output.schema()).getBytes(StandardCharsets.UTF_8).length;
        }
        PipelineRepeat repeat = stage.orchestration().repeat();
        if (repeat != null && repeat.collect() != null && !repeat.collect().isBlank()) {
            String selected = repeat.collect().startsWith("outputs.")
                    ? repeat.collect().substring("outputs.".length())
                    : repeat.collect();
            if (!names.contains(selected)) {
                throw new PipelineGraphInvalidException("repeat.collect names an undeclared output");
            }
        }
        if (bytes > 64 * 1024) {
            throw new PipelineLimitExceededException("stage output declarations exceed 64 KiB");
        }
    }

    private PipelineMatrix.Collect effectiveCollect(PipelineDraft.Stage stage, PipelineOutput output) {
        if (output.collect() == PipelineMatrix.Collect.FIRST || output.collect() == PipelineMatrix.Collect.MAP) {
            return output.collect();
        }
        PipelineRepeat repeat = stage.orchestration().repeat();
        if (repeat != null && repeat.collect() != null) {
            String selected = repeat.collect().startsWith("outputs.")
                    ? repeat.collect().substring("outputs.".length())
                    : repeat.collect();
            if (selected.equals(output.name())) {
                return PipelineMatrix.Collect.LIST;
            }
        }
        PipelineMatrix matrix = stage.orchestration().matrix();
        return matrix == null ? PipelineMatrix.Collect.LIST : matrix.collect();
    }

    private PipelineExpressionType compile(
            String expression,
            Map<String, PipelineDraft.Stage> byKey,
            Set<String> allowedStages,
            Map<String, PipelineExpressionType> parameterTypes,
            boolean matrixContext,
            boolean repeatContext) {
        if (!features.conditions()) {
            throw new PipelineDagDisabledException("pipeline conditions are disabled");
        }
        return PipelineExpressionCompiler.compile(
                        expression, expressionScope(byKey, allowedStages, parameterTypes, matrixContext, repeatContext))
                .type();
    }

    private PipelineExpressionScope expressionScope(
            Map<String, PipelineDraft.Stage> byKey,
            Set<String> allowedStages,
            Map<String, PipelineExpressionType> parameterTypes,
            boolean matrixContext,
            boolean repeatContext) {
        Map<String, PipelineExpressionScope.Stage> stages = new HashMap<>();
        for (String key : allowedStages) {
            Map<String, PipelineExpressionType> outputs = new HashMap<>();
            for (PipelineOutput output : byKey.get(key).orchestration().outputs()) {
                outputs.put(
                        output.name(),
                        switch (output.type()) {
                            case STRING -> PipelineExpressionType.STRING;
                            case NUMBER -> PipelineExpressionType.NUMBER;
                            case BOOLEAN -> PipelineExpressionType.BOOLEAN;
                            case JSON -> PipelineExpressionType.JSON;
                            case SECRET -> PipelineExpressionType.SECRET;
                        });
            }
            stages.put(key, PipelineExpressionScope.Stage.of(outputs));
        }
        return new PipelineExpressionScope(parameterTypes, stages, matrixContext, repeatContext);
    }

    private void requireBoolean(String expression, PipelineExpressionType type) {
        if (type != PipelineExpressionType.BOOLEAN && type != PipelineExpressionType.ANY) {
            throw new PipelineConditionInvalidException("condition must evaluate to boolean: " + expression);
        }
    }

    private Map<String, PipelineExpressionType> parameterTypes(PipelineDefinitionOptions options) {
        Map<String, PipelineExpressionType> types = new HashMap<>();
        for (PipelineParameter parameter : options.parameters()) {
            types.put(
                    parameter.name(),
                    switch (parameter.type()) {
                        case STRING -> PipelineExpressionType.STRING;
                        case NUMBER -> PipelineExpressionType.NUMBER;
                        case BOOLEAN -> PipelineExpressionType.BOOLEAN;
                        case JSON -> PipelineExpressionType.JSON;
                        case SECRET -> PipelineExpressionType.SECRET;
                    });
        }
        return Map.copyOf(types);
    }

    private void validateConcurrencyKey(String key, Set<String> parameterNames) {
        if (key == null || key.isBlank() || key.length() > 128) {
            throw new PipelineGraphInvalidException("concurrency.key must be 1 to 128 characters");
        }
        Matcher matcher = PARAMETER_REFERENCE.matcher(key);
        while (matcher.find()) {
            if (!parameterNames.contains(matcher.group(1))) {
                throw new PipelineConditionInvalidException("concurrency.key references an unknown parameter");
            }
        }
        if (key.contains("${") && matcher.replaceAll("").contains("${")) {
            throw new PipelineConditionInvalidException("concurrency.key contains an unsupported interpolation");
        }
    }

    private static PipelineStageSnapshot snapshot(PipelineDraft.Stage stage) {
        return new PipelineStageSnapshot(
                stage.stageKey(),
                stage.kind(),
                stage.positionIndex(),
                stage.configVersion(),
                stage.config(),
                stage.failurePolicy(),
                stage.runIf(),
                stage.timeoutSeconds(),
                stage.enabled(),
                stage.parallelGroup(),
                stage.dependsOn(),
                stage.orchestration());
    }
}

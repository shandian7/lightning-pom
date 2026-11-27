package com.lightningpom.core.pipeline;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.build.BuildConfigStore;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.script.ScriptStore;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Structural, reference and safety validation shared by save, copy, trigger and rerun. */
public final class PipelineValidator {

    public static final int MAX_STAGES = 50;
    public static final int MAX_CONFIG_BYTES = 16 * 1024;

    /**
     * The frozen definition a run carries. Fifty stages of 16 KiB config plus names and keys stays well under
     * this; the ceiling exists so a hostile or corrupted definition cannot make every later read of the run
     * row a megabyte-scale parse.
     */
    public static final int MAX_SNAPSHOT_BYTES = 1024 * 1024;

    /** What one stage's configuration becomes after resolution; four times its input ceiling. */
    public static final int MAX_RESOLVED_CONFIG_BYTES = 64 * 1024;

    public static final int MAX_ENVIRONMENT_ENTRIES = 64;
    public static final int MAX_ENVIRONMENT_VALUE_CHARS = 4096;
    private static final String SENSITIVE_ENVIRONMENT_KEY =
            ".*(PASSWORD|PASSWD|SECRET|TOKEN|CREDENTIAL|PRIVATE_KEY|ACCESS_KEY|API_KEY).*";

    private final BuildConfigStore builds;
    private final GitRepositoryStore repositories;
    private final ScriptStore scripts;
    private final AlertChannelStore channels;
    private final AgentStore agents;
    private final AssetStore assets;

    public PipelineValidator(
            BuildConfigStore builds,
            GitRepositoryStore repositories,
            ScriptStore scripts,
            AlertChannelStore channels,
            AgentStore agents,
            AssetStore assets) {
        this.builds = builds;
        this.repositories = repositories;
        this.scripts = scripts;
        this.channels = channels;
        this.agents = agents;
        this.assets = assets;
    }

    public void validateDefinitions(TenantId tenant, List<PipelineStageDefinition> stages) {
        validate(
                tenant,
                stages == null ? List.of() : stages.stream().map(this::snapshot).toList());
    }

    public void validateSnapshot(TenantId tenant, PipelineDefinitionSnapshot snapshot) {
        if (snapshot == null) {
            throw new StageRefInvalidException("pipeline snapshot is required");
        }
        validate(tenant, snapshot.stages());
    }

    private PipelineStageSnapshot snapshot(PipelineStageDefinition stage) {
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
                stage.parallelGroup());
    }

    private void validate(TenantId tenant, List<PipelineStageSnapshot> stages) {
        if (stages == null || stages.isEmpty() || stages.stream().noneMatch(PipelineStageSnapshot::enabled)) {
            throw new StageRefInvalidException("a pipeline needs at least one enabled stage");
        }
        if (stages.size() > MAX_STAGES) {
            throw new StageRefInvalidException("a pipeline has at most " + MAX_STAGES + " stages");
        }
        List<PipelineStageSnapshot> ordered = stages.stream()
                .sorted(Comparator.comparingInt(PipelineStageSnapshot::positionIndex))
                .toList();
        Set<String> keys = new HashSet<>();
        Set<Integer> positions = new HashSet<>();
        Map<String, PipelineStageSnapshot> prior = new HashMap<>();
        for (PipelineStageSnapshot stage : ordered) {
            if (stage.stageKey() == null || !stage.stageKey().matches("[a-z][a-z0-9_-]{0,63}")) {
                throw new StageRefInvalidException("stageKey must match [a-z][a-z0-9_-]{0,63}");
            }
            if (!keys.add(stage.stageKey()) || !positions.add(stage.positionIndex())) {
                throw new StageRefInvalidException("stageKey and positionIndex must be unique");
            }
            if (stage.kind() == null) {
                throw new StageRefInvalidException("stage kind is required");
            }
            if (stage.configVersion() != 1
                    && !(stage.configVersion() == 2 && stage.kind() == PipelineStageKind.RELEASE)) {
                throw new StageRefInvalidException("configVersion 2 is supported only for RELEASE");
            }
            if (stage.failurePolicy() == null || stage.runIf() == null) {
                throw new StageRefInvalidException("failurePolicy and runIf are required");
            }
            if (stage == ordered.get(0) && stage.runIf() != PipelineRunIf.ON_SUCCESS) {
                throw new StageRefInvalidException("the first stage must use ON_SUCCESS");
            }
            if (stage.runIf() != PipelineRunIf.ON_SUCCESS
                    && stage.kind() != PipelineStageKind.SCRIPT
                    && stage.kind() != PipelineStageKind.NOTIFY) {
                throw new StageRefInvalidException("only SCRIPT and NOTIFY may be finalizers");
            }
            validateTimeout(stage);
            validateConfig(tenant, stage, prior);
            prior.put(stage.stageKey(), stage);
        }
        validateParallelGroups(ordered);
    }

    private void validateParallelGroups(List<PipelineStageSnapshot> ordered) {
        for (int start = 0; start < ordered.size(); ) {
            PipelineStageSnapshot first = ordered.get(start);
            String group = first.parallelGroup();
            if (group == null || group.isBlank()) {
                start++;
                continue;
            }
            if (!group.matches("[a-z][a-z0-9_-]{0,63}")) {
                throw new StageRefInvalidException("parallelGroup must match [a-z][a-z0-9_-]{0,63}");
            }
            int end = start + 1;
            while (end < ordered.size() && group.equals(ordered.get(end).parallelGroup())) {
                end++;
            }
            int size = end - start;
            if (size < 2 || size > 4) {
                throw new StageRefInvalidException("a parallel group needs 2 to 4 adjacent stages");
            }
            for (int index = start; index < end; index++) {
                PipelineStageSnapshot stage = ordered.get(index);
                if (stage.kind() == PipelineStageKind.APPROVAL || stage.runIf() != PipelineRunIf.ON_SUCCESS) {
                    throw new StageRefInvalidException("APPROVAL and finalizers cannot run in a parallel group");
                }
            }
            start = end;
        }
    }

    void validateKindFields(PipelineStageKind kind, PipelineStageConfig config) {
        switch (kind) {
            case BUILD -> {
                if (config.scriptId() != null
                        || config.agentId() != null
                        || !config.agentIds().isEmpty()
                        || !config.variables().isEmpty()
                        || !config.secretRefs().isEmpty()
                        || !config.environment().isEmpty()
                        || config.upstreamStageKey() != null
                        || !config.upstreamStageKeys().isEmpty()
                        || !config.targets().isEmpty()
                        || config.preScriptId() != null
                        || config.postScriptId() != null
                        || config.channelId() != null
                        || config.templateId() != null
                        || !config.approverIds().isEmpty()
                        || config.approvalTimeoutSeconds() != null
                        || config.approvalTimeoutAction() != null) {
                    throw new StageRefInvalidException("BUILD only accepts buildConfigId");
                }
            }
            case SCRIPT -> {
                if (config.buildConfigId() != null
                        || config.upstreamStageKey() != null
                        || !config.upstreamStageKeys().isEmpty()
                        || !config.targets().isEmpty()
                        || config.preScriptId() != null
                        || config.postScriptId() != null
                        || config.channelId() != null
                        || config.templateId() != null
                        || !config.approverIds().isEmpty()
                        || config.approvalTimeoutSeconds() != null
                        || config.approvalTimeoutAction() != null) {
                    throw new StageRefInvalidException(
                            "SCRIPT only accepts script, agent, variable, secret and environment fields");
                }
                validateVariables(config.variables());
            }
            case RELEASE -> {
                if (config.buildConfigId() != null
                        || config.scriptId() != null
                        || config.agentId() != null
                        || !config.agentIds().isEmpty()
                        || !config.variables().isEmpty()
                        || !config.secretRefs().isEmpty()
                        || !config.environment().isEmpty()
                        || config.channelId() != null
                        || config.templateId() != null
                        || !config.approverIds().isEmpty()
                        || config.approvalTimeoutSeconds() != null
                        || config.approvalTimeoutAction() != null) {
                    throw new StageRefInvalidException("RELEASE only accepts upstream, target and script fields");
                }
            }
            case NOTIFY -> {
                if (config.buildConfigId() != null
                        || config.scriptId() != null
                        || config.agentId() != null
                        || !config.agentIds().isEmpty()
                        || !config.secretRefs().isEmpty()
                        || !config.environment().isEmpty()
                        || config.upstreamStageKey() != null
                        || !config.upstreamStageKeys().isEmpty()
                        || !config.targets().isEmpty()
                        || config.preScriptId() != null
                        || config.postScriptId() != null
                        || !config.approverIds().isEmpty()
                        || config.approvalTimeoutSeconds() != null
                        || config.approvalTimeoutAction() != null) {
                    throw new StageRefInvalidException("NOTIFY only accepts channel, template and variable fields");
                }
                validateVariables(config.variables());
            }
            case PIPELINE -> {
                if (config.buildConfigId() != null
                        || config.scriptId() != null
                        || config.agentId() != null
                        || !config.agentIds().isEmpty()
                        || !config.variables().isEmpty()
                        || !config.secretRefs().isEmpty()
                        || !config.environment().isEmpty()
                        || config.upstreamStageKey() != null
                        || !config.upstreamStageKeys().isEmpty()
                        || !config.targets().isEmpty()
                        || config.preScriptId() != null
                        || config.postScriptId() != null
                        || config.channelId() != null
                        || config.templateId() != null
                        || !config.approverIds().isEmpty()
                        || config.approvalTimeoutSeconds() != null
                        || config.approvalTimeoutAction() != null) {
                    throw new StageRefInvalidException("PIPELINE does not accept executor config fields");
                }
            }
            case APPROVAL -> {
                if (config.buildConfigId() != null
                        || config.scriptId() != null
                        || config.agentId() != null
                        || !config.agentIds().isEmpty()
                        || !config.variables().isEmpty()
                        || !config.secretRefs().isEmpty()
                        || !config.environment().isEmpty()
                        || config.upstreamStageKey() != null
                        || !config.upstreamStageKeys().isEmpty()
                        || !config.targets().isEmpty()
                        || config.preScriptId() != null
                        || config.postScriptId() != null
                        || config.channelId() != null
                        || config.templateId() != null) {
                    throw new StageRefInvalidException("APPROVAL only accepts approver and timeout fields");
                }
            }
        }
    }

    private void validateVariables(Map<String, String> variables) {
        for (Map.Entry<String, String> entry : variables.entrySet()) {
            if (!entry.getKey().matches("[A-Za-z_][A-Za-z0-9_]*")
                    || entry.getKey().toUpperCase(Locale.ROOT).matches(SENSITIVE_ENVIRONMENT_KEY)
                    || entry.getValue() == null
                    || entry.getValue().length() > MAX_ENVIRONMENT_VALUE_CHARS) {
                throw new StageRefInvalidException("stage variable key or value is invalid");
            }
        }
    }

    void validateTimeout(PipelineStageSnapshot stage) {
        int min = stage.kind() == PipelineStageKind.BUILD || stage.kind() == PipelineStageKind.RELEASE ? 60 : 1;
        int max = switch (stage.kind()) {
            case BUILD -> 7200;
            case SCRIPT, NOTIFY -> 600;
            case RELEASE, PIPELINE -> 86400;
            case APPROVAL -> 86400;
        };
        if (stage.timeoutSeconds() < min || stage.timeoutSeconds() > max) {
            throw new StageRefInvalidException(stage.kind() + " timeoutSeconds must be between " + min + " and " + max);
        }
    }

    public void validateRuntimeReferences(
            TenantId tenant, PipelineStageSnapshot stage, Map<String, PipelineStageSnapshot> prior) {
        if (stage == null) {
            throw new StageRefInvalidException("stage is required");
        }
        validateTimeout(stage);
        validateConfig(tenant, stage, prior);
    }

    void validateConfig(TenantId tenant, PipelineStageSnapshot stage, Map<String, PipelineStageSnapshot> prior) {
        PipelineStageConfig config = stage.config();
        if (config == null) {
            throw new StageRefInvalidException("stage config is required");
        }
        validateKindFields(stage.kind(), config);
        switch (stage.kind()) {
            case BUILD -> {
                if (config.buildConfigId() == null
                        || builds.find(tenant, config.buildConfigId()).isEmpty()
                        || repositories
                                .find(
                                        tenant,
                                        builds.find(tenant, config.buildConfigId())
                                                .orElseThrow()
                                                .repositoryId())
                                .isEmpty()) {
                    throw new StageRefInvalidException("BUILD references a missing build configuration or repository");
                }
            }
            case SCRIPT -> {
                if (config.scriptId() == null
                        || scripts.find(tenant, config.scriptId()).isEmpty()) {
                    throw new StageRefInvalidException("SCRIPT references a missing script");
                }
                if ((config.agentId() == null) == config.agentIds().isEmpty()) {
                    throw new StageRefInvalidException("SCRIPT needs exactly one of agentId or agentIds");
                }
                List<UUID> agents = config.agents();
                if (agents.isEmpty() || agents.size() > 100 || new HashSet<>(agents).size() != agents.size()) {
                    throw new StageRefInvalidException("SCRIPT agentIds needs 1 to 100 distinct agents");
                }
                for (UUID agent : agents) {
                    requireAgent(tenant, agent);
                }
                validateEnvironment(config);
                validateSecrets(tenant, config.secretRefs());
            }
            case RELEASE -> {
                List<String> upstreams = config.upstreams();
                if (stage.configVersion() == 1) {
                    if (config.upstreamStageKey() == null
                            || !config.upstreamStageKeys().isEmpty()
                            || upstreams.size() != 1) {
                        throw new StageRefInvalidException("RELEASE v1 needs exactly one upstreamStageKey");
                    }
                } else if (upstreams.isEmpty()
                        || upstreams.size() > 4
                        || new HashSet<>(upstreams).size() != upstreams.size()
                        || (config.upstreamStageKey() != null
                                && !config.upstreamStageKey().equals(upstreams.get(0)))) {
                    throw new StageRefInvalidException("RELEASE v2 needs 1 to 4 distinct upstreamStageKeys");
                }
                for (String upstreamKey : upstreams) {
                    PipelineStageSnapshot upstream = prior.get(upstreamKey);
                    if (upstream == null || upstream.kind() != PipelineStageKind.BUILD) {
                        throw new StageRefInvalidException("RELEASE must name earlier BUILD stages");
                    }
                }
                if (config.targets() == null
                        || config.targets().isEmpty()
                        || config.targets().size() > 100) {
                    throw new StageRefInvalidException("RELEASE needs 1 to 100 targets");
                }
                Set<String> targets = new HashSet<>();
                for (PipelineReleaseTargetConfig target : config.targets()) {
                    if (stage.configVersion() == 1 && target.upstreamStageKey() != null) {
                        throw new StageRefInvalidException("RELEASE v1 targets cannot override upstreamStageKey");
                    }
                    String upstreamKey = target.upstreamStageKey() == null
                            ? upstreams.size() == 1 ? upstreams.get(0) : null
                            : target.upstreamStageKey();
                    if (upstreamKey == null || !upstreams.contains(upstreamKey)) {
                        throw new StageRefInvalidException("release target must name one of the upstream BUILD stages");
                    }
                    requireAgent(tenant, target.agentId());
                    if (target.rootId() == null
                            || target.rootId().isBlank()
                            || target.path() == null
                            || target.path().isBlank()
                            || target.path().startsWith("/")
                            || target.path().contains("..")) {
                        throw new StageRefInvalidException("release target path must stay inside its root");
                    }
                    if (!targets.add(upstreamKey + "\u0000" + target.agentId() + "\u0000" + target.rootId() + "\u0000"
                            + target.path())) {
                        throw new StageRefInvalidException("release target is named twice");
                    }
                }
                for (String upstreamKey : upstreams) {
                    boolean hasTarget = config.targets().stream()
                            .anyMatch(target -> upstreamKey.equals(
                                    target.upstreamStageKey() == null
                                            ? upstreams.size() == 1 ? upstreams.get(0) : null
                                            : target.upstreamStageKey()));
                    if (!hasTarget) {
                        throw new StageRefInvalidException("each release upstream needs at least one target");
                    }
                }
                if (config.preScriptId() != null
                        && scripts.find(tenant, config.preScriptId()).isEmpty()) {
                    throw new StageRefInvalidException("RELEASE preScriptId is missing");
                }
                if (config.postScriptId() != null
                        && scripts.find(tenant, config.postScriptId()).isEmpty()) {
                    throw new StageRefInvalidException("RELEASE postScriptId is missing");
                }
            }
            case NOTIFY -> {
                if (config.channelId() == null
                        || channels.find(tenant, config.channelId()).isEmpty()) {
                    throw new StageRefInvalidException("NOTIFY references a missing channel");
                }
                if (!Set.of("PIPELINE_RUN_RESULT", "PIPELINE_RUN_FAILED").contains(config.templateId())) {
                    throw new StageRefInvalidException("NOTIFY templateId is not a platform template");
                }
                for (String key : config.variables().keySet()) {
                    if (!Set.of("pipelineName", "runNo", "status", "failedStage")
                            .contains(key)) {
                        throw new StageRefInvalidException("NOTIFY variable is not on the template whitelist: " + key);
                    }
                }
            }
            case PIPELINE -> throw new StageRefInvalidException("PIPELINE requires formatVersion 2");
            case APPROVAL -> {
                if (config.approverIds().isEmpty()
                        || config.approverIds().size() > 20
                        || new HashSet<>(config.approverIds()).size()
                                != config.approverIds().size()
                        || config.approvalTimeoutSeconds() == null
                        || config.approvalTimeoutSeconds() < 1
                        || config.approvalTimeoutSeconds() > 86400
                        || !"FAIL".equals(config.approvalTimeoutAction())
                        || stage.timeoutSeconds() != config.approvalTimeoutSeconds()) {
                    throw new StageRefInvalidException("APPROVAL needs distinct approvers and a matching timeout");
                }
            }
        }
    }

    private void requireAgent(TenantId tenant, UUID agentId) {
        if (agentId == null
                || agents.findById(tenant, new AgentId(agentId))
                        .filter(agent -> !agent.isRevoked())
                        .isEmpty()) {
            throw new StageRefInvalidException("stage references a missing or revoked agent");
        }
    }

    private void validateEnvironment(PipelineStageConfig config) {
        if (config.environment().size() > MAX_ENVIRONMENT_ENTRIES) {
            throw new StageRefInvalidException("SCRIPT environment has too many entries");
        }
        int bytes = 0;
        for (Map.Entry<String, String> entry : config.environment().entrySet()) {
            if (!entry.getKey().matches("[A-Za-z_][A-Za-z0-9_]*")
                    || entry.getKey().toUpperCase(Locale.ROOT).matches(SENSITIVE_ENVIRONMENT_KEY)
                    || entry.getValue() == null
                    || entry.getValue().length() > MAX_ENVIRONMENT_VALUE_CHARS) {
                throw new StageRefInvalidException("SCRIPT environment key or value is invalid");
            }
            bytes += entry.getKey().length() + entry.getValue().length();
        }
        if (bytes > MAX_CONFIG_BYTES) {
            throw new StageRefInvalidException("SCRIPT environment exceeds 16 KiB");
        }
    }

    private void validateSecrets(TenantId tenant, Map<String, String> secretRefs) {
        for (Map.Entry<String, String> ref : secretRefs.entrySet()) {
            if (!ref.getKey().matches("[A-Za-z_][A-Za-z0-9_]*") || ref.getValue() == null) {
                throw new StageRefInvalidException("SCRIPT secretRef is missing or invalid");
            }
            UUID assetId;
            try {
                assetId = UUID.fromString(ref.getValue());
            } catch (IllegalArgumentException invalid) {
                throw new StageRefInvalidException("SCRIPT secretRef is missing or invalid");
            }
            if (assets.find(tenant, assetId).isEmpty()) {
                throw new StageRefInvalidException("SCRIPT secretRef is missing or invalid");
            }
        }
    }
}

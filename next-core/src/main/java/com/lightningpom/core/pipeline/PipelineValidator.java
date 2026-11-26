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
        if (stages != null
                && stages.stream()
                        .anyMatch(stage -> stage.parallelGroup() != null
                                && !stage.parallelGroup().isBlank())) {
            throw new StageRefInvalidException("parallelGroup is not enabled in phase one");
        }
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
                stage.enabled());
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
            if (stage.configVersion() != 1) {
                throw new StageRefInvalidException("phase one supports configVersion 1 only");
            }
            if (stage.kind() == PipelineStageKind.APPROVAL) {
                throw new StageRefInvalidException("APPROVAL is not enabled in phase one");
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
    }

    private void validateKindFields(PipelineStageKind kind, PipelineStageConfig config) {
        switch (kind) {
            case BUILD -> {
                if (config.scriptId() != null
                        || config.agentId() != null
                        || !config.variables().isEmpty()
                        || !config.secretRefs().isEmpty()
                        || !config.environment().isEmpty()
                        || config.upstreamStageKey() != null
                        || !config.targets().isEmpty()
                        || config.preScriptId() != null
                        || config.postScriptId() != null
                        || config.channelId() != null
                        || config.templateId() != null) {
                    throw new StageRefInvalidException("BUILD only accepts buildConfigId");
                }
            }
            case SCRIPT -> {
                if (config.buildConfigId() != null
                        || config.upstreamStageKey() != null
                        || !config.targets().isEmpty()
                        || config.preScriptId() != null
                        || config.postScriptId() != null
                        || config.channelId() != null
                        || config.templateId() != null) {
                    throw new StageRefInvalidException(
                            "SCRIPT only accepts script, agent, variable, secret and environment fields");
                }
                validateVariables(config.variables());
            }
            case RELEASE -> {
                if (config.buildConfigId() != null
                        || config.scriptId() != null
                        || config.agentId() != null
                        || !config.variables().isEmpty()
                        || !config.secretRefs().isEmpty()
                        || !config.environment().isEmpty()
                        || config.channelId() != null
                        || config.templateId() != null) {
                    throw new StageRefInvalidException("RELEASE only accepts upstream, target and script fields");
                }
            }
            case NOTIFY -> {
                if (config.buildConfigId() != null
                        || config.scriptId() != null
                        || config.agentId() != null
                        || !config.secretRefs().isEmpty()
                        || !config.environment().isEmpty()
                        || config.upstreamStageKey() != null
                        || !config.targets().isEmpty()
                        || config.preScriptId() != null
                        || config.postScriptId() != null) {
                    throw new StageRefInvalidException("NOTIFY only accepts channel, template and variable fields");
                }
                validateVariables(config.variables());
            }
            case APPROVAL -> throw new StageRefInvalidException("APPROVAL is not enabled in phase one");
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

    private void validateTimeout(PipelineStageSnapshot stage) {
        int min = stage.kind() == PipelineStageKind.BUILD || stage.kind() == PipelineStageKind.RELEASE ? 60 : 1;
        int max = switch (stage.kind()) {
            case BUILD -> 7200;
            case SCRIPT, NOTIFY -> 600;
            case RELEASE -> 86400;
            case APPROVAL -> 600;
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

    private void validateConfig(
            TenantId tenant, PipelineStageSnapshot stage, Map<String, PipelineStageSnapshot> prior) {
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
                requireAgent(tenant, config.agentId());
                validateEnvironment(config);
                validateSecrets(tenant, config.secretRefs());
            }
            case RELEASE -> {
                PipelineStageSnapshot upstream = prior.get(config.upstreamStageKey());
                if (upstream == null || upstream.kind() != PipelineStageKind.BUILD) {
                    throw new StageRefInvalidException("RELEASE must name one earlier BUILD stage");
                }
                if (config.targets() == null
                        || config.targets().isEmpty()
                        || config.targets().size() > 100) {
                    throw new StageRefInvalidException("RELEASE needs 1 to 100 targets");
                }
                Set<String> targets = new HashSet<>();
                for (PipelineReleaseTargetConfig target : config.targets()) {
                    if (target.upstreamStageKey() != null) {
                        throw new StageRefInvalidException(
                                "phase-one release targets cannot override upstreamStageKey");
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
                    if (!targets.add(target.agentId() + "\u0000" + target.rootId() + "\u0000" + target.path())) {
                        throw new StageRefInvalidException("release target is named twice");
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
            case APPROVAL -> throw new StageRefInvalidException("APPROVAL is not enabled in phase one");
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

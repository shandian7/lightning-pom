package com.lightningpom.core.pipeline;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;

/**
 * The typed form of {@code config_json}. Only fields belonging to the stage's kind are populated; the JSON
 * snapshot is generated at the persistence boundary and never used as a second source of truth.
 */
public record PipelineStageConfig(
        UUID buildConfigId,
        UUID scriptId,
        UUID agentId,
        Map<String, String> variables,
        Map<String, String> secretRefs,
        Map<String, String> environment,
        String upstreamStageKey,
        List<PipelineReleaseTargetConfig> targets,
        UUID preScriptId,
        UUID postScriptId,
        UUID channelId,
        String templateId) {

    public PipelineStageConfig {
        variables = variables == null ? Map.of() : new TreeMap<>(variables);
        secretRefs = secretRefs == null ? Map.of() : new TreeMap<>(secretRefs);
        environment = environment == null ? Map.of() : new TreeMap<>(environment);
        targets = targets == null ? List.of() : List.copyOf(targets);
    }

    public static PipelineStageConfig build(UUID buildConfigId) {
        return new PipelineStageConfig(
                Objects.requireNonNull(buildConfigId, "buildConfigId"),
                null,
                null,
                Map.of(),
                Map.of(),
                Map.of(),
                null,
                List.of(),
                null,
                null,
                null,
                null);
    }

    public static PipelineStageConfig script(
            UUID scriptId,
            UUID agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Map<String, String> environment) {
        return new PipelineStageConfig(
                null,
                Objects.requireNonNull(scriptId, "scriptId"),
                Objects.requireNonNull(agentId, "agentId"),
                variables,
                secretRefs,
                environment,
                null,
                List.of(),
                null,
                null,
                null,
                null);
    }

    public static PipelineStageConfig release(
            String upstreamStageKey, List<PipelineReleaseTargetConfig> targets, UUID preScriptId, UUID postScriptId) {
        return new PipelineStageConfig(
                null,
                null,
                null,
                Map.of(),
                Map.of(),
                Map.of(),
                Objects.requireNonNull(upstreamStageKey, "upstreamStageKey"),
                targets,
                preScriptId,
                postScriptId,
                null,
                null);
    }

    public static PipelineStageConfig notify(UUID channelId, String templateId, Map<String, String> variables) {
        return new PipelineStageConfig(
                null,
                null,
                null,
                variables,
                Map.of(),
                Map.of(),
                null,
                List.of(),
                null,
                null,
                Objects.requireNonNull(channelId, "channelId"),
                Objects.requireNonNull(templateId, "templateId"));
    }
}

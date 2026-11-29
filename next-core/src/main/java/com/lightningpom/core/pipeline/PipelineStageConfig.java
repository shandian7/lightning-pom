package com.lightningpom.core.pipeline;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;

/** Typed, immutable form of a stage's config_json. */
public record PipelineStageConfig(
        UUID buildConfigId,
        UUID scriptId,
        UUID agentId,
        List<UUID> agentIds,
        Map<String, String> variables,
        Map<String, String> secretRefs,
        Map<String, String> environment,
        String upstreamStageKey,
        List<String> upstreamStageKeys,
        List<PipelineReleaseTargetConfig> targets,
        UUID preScriptId,
        UUID postScriptId,
        UUID channelId,
        String templateId,
        List<UUID> approverIds,
        Integer approvalTimeoutSeconds,
        String approvalTimeoutAction) {

    public PipelineStageConfig {
        agentIds = agentIds == null ? List.of() : List.copyOf(agentIds);
        variables = variables == null ? Map.of() : new TreeMap<>(variables);
        secretRefs = secretRefs == null ? Map.of() : new TreeMap<>(secretRefs);
        environment = environment == null ? Map.of() : new TreeMap<>(environment);
        upstreamStageKeys = upstreamStageKeys == null ? List.of() : List.copyOf(upstreamStageKeys);
        targets = targets == null ? List.of() : List.copyOf(targets);
        approverIds = approverIds == null ? List.of() : List.copyOf(approverIds);
    }

    public List<UUID> agents() {
        return agentId != null ? List.of(agentId) : agentIds;
    }

    public List<String> upstreams() {
        return !upstreamStageKeys.isEmpty()
                ? upstreamStageKeys
                : upstreamStageKey == null ? List.of() : List.of(upstreamStageKey);
    }

    public static PipelineStageConfig empty() {
        return new PipelineStageConfig(
                null, null, null, List.of(), Map.of(), Map.of(), Map.of(), null, List.of(), List.of(), null, null, null,
                null, List.of(), null, null);
    }

    public static PipelineStageConfig build(UUID buildConfigId) {
        return new PipelineStageConfig(
                Objects.requireNonNull(buildConfigId, "buildConfigId"),
                null,
                null,
                List.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                null,
                List.of(),
                List.of(),
                null,
                null,
                null,
                null,
                List.of(),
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
                List.of(),
                variables,
                secretRefs,
                environment,
                null,
                List.of(),
                List.of(),
                null,
                null,
                null,
                null,
                List.of(),
                null,
                null);
    }

    public static PipelineStageConfig scriptFanout(
            UUID scriptId,
            List<UUID> agentIds,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Map<String, String> environment) {
        return new PipelineStageConfig(
                null,
                Objects.requireNonNull(scriptId, "scriptId"),
                null,
                agentIds,
                variables,
                secretRefs,
                environment,
                null,
                List.of(),
                List.of(),
                null,
                null,
                null,
                null,
                List.of(),
                null,
                null);
    }

    public static PipelineStageConfig release(
            String upstreamStageKey, List<PipelineReleaseTargetConfig> targets, UUID preScriptId, UUID postScriptId) {
        return new PipelineStageConfig(
                null,
                null,
                null,
                List.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Objects.requireNonNull(upstreamStageKey, "upstreamStageKey"),
                List.of(),
                targets,
                preScriptId,
                postScriptId,
                null,
                null,
                List.of(),
                null,
                null);
    }

    public static PipelineStageConfig releaseV2(
            List<String> upstreamStageKeys,
            List<PipelineReleaseTargetConfig> targets,
            UUID preScriptId,
            UUID postScriptId) {
        return new PipelineStageConfig(
                null,
                null,
                null,
                List.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                upstreamStageKeys.size() == 1 ? upstreamStageKeys.getFirst() : null,
                upstreamStageKeys,
                targets,
                preScriptId,
                postScriptId,
                null,
                null,
                List.of(),
                null,
                null);
    }

    public static PipelineStageConfig notify(UUID channelId, String templateId, Map<String, String> variables) {
        return new PipelineStageConfig(
                null,
                null,
                null,
                List.of(),
                variables,
                Map.of(),
                Map.of(),
                null,
                List.of(),
                List.of(),
                null,
                null,
                Objects.requireNonNull(channelId, "channelId"),
                Objects.requireNonNull(templateId, "templateId"),
                List.of(),
                null,
                null);
    }

    public static PipelineStageConfig approval(List<UUID> approverIds, int timeoutSeconds, String timeoutAction) {
        return new PipelineStageConfig(
                null,
                null,
                null,
                List.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                null,
                List.of(),
                List.of(),
                null,
                null,
                null,
                null,
                approverIds,
                timeoutSeconds,
                timeoutAction);
    }
}

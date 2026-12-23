package com.lightningpom.core.pipeline;

import java.util.Objects;
import java.util.UUID;

/** The existing release target shape: one agent, root, path and replacement policy. */
public record PipelineReleaseTargetConfig(
        UUID agentId, String rootId, String path, boolean replaceExisting, String upstreamStageKey) {

    public PipelineReleaseTargetConfig {
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(rootId, "rootId");
        Objects.requireNonNull(path, "path");
    }
}

package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineReleaseTargetConfig;
import java.util.List;
import java.util.UUID;

/** Upstream stage keys and release targets/scripts of one stage config. */
public record StageConfigUpstream(
        String upstreamStageKey,
        List<String> upstreamStageKeys,
        List<PipelineReleaseTargetConfig> targets,
        UUID preScriptId,
        UUID postScriptId) {}

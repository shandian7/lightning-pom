package com.lightningpom.pipeline.core.pipeline;

import java.util.List;

/** Portable upstream keys and release targets/scripts of one template stage config. */
public record PortableStageUpstream(
        String upstreamStageKey,
        List<String> upstreamStageKeys,
        List<PipelineTemplatePortable.PortableReleaseTarget> targets,
        String preScriptId,
        String postScriptId) {}

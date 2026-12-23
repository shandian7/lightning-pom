package com.lightningpom.pipeline.core.pipeline;

import java.util.List;

/** Portable (placeholder-string) build/script/agent target ids of one template stage config. */
public record PortableStageTargets(String buildConfigId, String scriptId, String agentId, List<String> agentIds) {}

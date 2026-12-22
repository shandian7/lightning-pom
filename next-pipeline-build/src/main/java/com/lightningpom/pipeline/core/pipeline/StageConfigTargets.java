package com.lightningpom.pipeline.core.pipeline;

import java.util.List;
import java.util.UUID;

/** Which build/script/agent(s) a stage config targets. */
public record StageConfigTargets(UUID buildConfigId, UUID scriptId, UUID agentId, List<UUID> agentIds) {}

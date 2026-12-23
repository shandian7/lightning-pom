package com.lightningpom.pipeline.core.pipeline;

import java.util.Map;
import java.util.UUID;

/** How an upstream run maps into the downstream definition and when the edge fires. */
public record ChainTriggerMapping(
        Integer downstreamDefinitionVersion,
        Map<String, String> parameterMapping,
        PipelineChainTrigger.OnStatus onStatus,
        String whenExpression,
        PipelineChainTrigger.OnBusy onBusy,
        int queueTtlSeconds,
        UUID grantId,
        boolean enabled) {}

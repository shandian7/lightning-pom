package com.lightningpom.core.pipeline;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Predicted graph behavior and the retention metadata of its stored result. */
public record PipelineSimulationResult(
        UUID simulationId,
        UUID definitionId,
        List<String> topologicalOrder,
        List<List<String>> readyWaves,
        List<String> criticalPath,
        Map<String, String> conditionResults,
        Map<String, String> joinResults,
        int expectedConcurrencyPeak,
        int matrixInstances,
        int loopInstances,
        List<String> warnings,
        List<String> errors,
        boolean dryRun,
        Instant createdAt,
        Instant expiresAt) {}

package com.lightningpom.pipeline.core.pipeline;

import java.util.List;
import java.util.Map;

/** The predicted graph shape and per-stage evaluation results of one simulation. */
public record SimulationPlan(
        List<String> topologicalOrder,
        List<List<String>> readyWaves,
        List<String> criticalPath,
        Map<String, String> conditionResults,
        Map<String, String> joinResults,
        int expectedConcurrencyPeak,
        int matrixInstances,
        int loopInstances) {}

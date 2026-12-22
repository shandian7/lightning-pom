package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Predicted graph behavior and the retention metadata of its stored result.
 *
 * <p>The 15 flat components are grouped into plan, report and retention; the old accessor names delegate.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record PipelineSimulationResult(SimulationPlan plan, SimulationReport report, SimulationRetention retention) {

    public PipelineSimulationResult(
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
            Instant expiresAt) {
        this(
                new SimulationPlan(
                        topologicalOrder,
                        readyWaves,
                        criticalPath,
                        conditionResults,
                        joinResults,
                        expectedConcurrencyPeak,
                        matrixInstances,
                        loopInstances),
                new SimulationReport(warnings, errors),
                new SimulationRetention(simulationId, definitionId, dryRun, createdAt, expiresAt));
    }

    public UUID simulationId() {
        return retention.simulationId();
    }

    public UUID definitionId() {
        return retention.definitionId();
    }

    public boolean dryRun() {
        return retention.dryRun();
    }

    public Instant createdAt() {
        return retention.createdAt();
    }

    public Instant expiresAt() {
        return retention.expiresAt();
    }

    public List<String> topologicalOrder() {
        return plan.topologicalOrder();
    }

    public List<List<String>> readyWaves() {
        return plan.readyWaves();
    }

    public List<String> criticalPath() {
        return plan.criticalPath();
    }

    public Map<String, String> conditionResults() {
        return plan.conditionResults();
    }

    public Map<String, String> joinResults() {
        return plan.joinResults();
    }

    public int expectedConcurrencyPeak() {
        return plan.expectedConcurrencyPeak();
    }

    public int matrixInstances() {
        return plan.matrixInstances();
    }

    public int loopInstances() {
        return plan.loopInstances();
    }

    public List<String> warnings() {
        return report.warnings();
    }

    public List<String> errors() {
        return report.errors();
    }
}

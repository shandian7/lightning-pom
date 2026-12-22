package com.lightningpom.pipeline.controlplane.controller;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineApiViewGroups.SimViewIds;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineApiViewGroups.SimViewPlan;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineApiViewGroups.SimViewReport;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineApiViewGroups.SimViewRetention;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@SuppressWarnings("PMD.ExcessiveParameterList")
record PipelineSimulationView(
        @JsonUnwrapped SimViewIds ids,
        @JsonUnwrapped SimViewPlan plan,
        @JsonUnwrapped SimViewReport report,
        @JsonUnwrapped SimViewRetention retention) {
    public PipelineSimulationView(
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
            long createdAtEpochMillis,
            long expiresAtEpochMillis) {
        this(
                new SimViewIds(simulationId, definitionId),
                new SimViewPlan(
                        topologicalOrder,
                        readyWaves,
                        criticalPath,
                        conditionResults,
                        joinResults,
                        expectedConcurrencyPeak,
                        matrixInstances,
                        loopInstances),
                new SimViewReport(warnings, errors),
                new SimViewRetention(dryRun, createdAtEpochMillis, expiresAtEpochMillis));
    }

    public UUID simulationId() {
        return ids.simulationId();
    }

    public UUID definitionId() {
        return ids.definitionId();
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

    public boolean dryRun() {
        return retention.dryRun();
    }

    public long createdAtEpochMillis() {
        return retention.createdAtEpochMillis();
    }

    public long expiresAtEpochMillis() {
        return retention.expiresAtEpochMillis();
    }
}

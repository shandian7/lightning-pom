package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;

/** Tenant-scoped persistence for expiring pipeline simulation results. */
public interface PipelineSimulationStore {

    void save(PipelineSimulation simulation);

    int deleteExpired(Instant now);
}

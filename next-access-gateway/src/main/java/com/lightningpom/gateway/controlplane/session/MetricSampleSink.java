package com.lightningpom.gateway.controlplane.session;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.protocol.NodeMetrics;

/**
 * Where an agent's metric samples are kept.
 *
 * <p>The history itself belongs to the observability service: the raw samples and their five-minute rollups
 * are its rows, and a gateway may not write them. The gateway is the one that sees the samples arrive on the
 * socket, so this is the door it would use to hand them over.
 *
 * <p>A deployment with no observability service beside it uses {@link #disabled()}: the samples are simply
 * not kept, and the live session still reports its latest value.
 */
public interface MetricSampleSink {

    /** Appends one sample and folds it into the five-minute rollup. */
    void appendSample(TenantId tenant, AgentId agent, NodeMetrics sample);

    /** The shape a deployment without a metric history uses: the samples are simply not kept. */
    static MetricSampleSink disabled() {
        return (tenant, agent, sample) -> {};
    }
}

package com.lightningpom.platform.controlplane.observation;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.FilePullGateway;
import java.util.Objects;

/**
 * The receiving half of {@link MeteredFilePushGateway}: a pull's driver holds the same in-flight gauge while
 * it assembles the spool, and its outcome is counted in the same {@code finally}.
 */
public final class MeteredFilePullGateway implements FilePullGateway {

    private final FilePullGateway delegate;
    private final ControlPlaneMetrics metrics;

    public MeteredFilePullGateway(FilePullGateway delegate, ControlPlaneMetrics metrics) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
    }

    @Override
    public Pulled pull(AgentRecord agent, FilePull pull) {
        metrics.transferStarted(ControlPlaneMetrics.TransferDirection.PULL);
        boolean completed = false;
        try {
            Pulled pulled = delegate.pull(agent, pull);
            completed = true;
            return pulled;
        } finally {
            metrics.transferFinished(ControlPlaneMetrics.TransferDirection.PULL, completed);
        }
    }
}

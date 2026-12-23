package com.lightningpom.platform.controlplane.observation;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.FilePushGateway;
import java.util.Objects;

/**
 * Counts the push calls a driver is holding, so "three transfers in flight" is a number a monitor can read
 * instead of a guess from the ledger's last write.
 *
 * <p>The counter moves in a {@code finally}: an {@link com.lightningpom.core.port.AgentUnreachableException} or a
 * refusal thrown out of the delegate decrements the gauge just like a published file does, and only the
 * acknowledged return increments {@code lightningpom.transfer.completed}. The failure itself keeps its own type and
 * reaches the caller untouched.
 */
public final class MeteredFilePushGateway implements FilePushGateway {

    private final FilePushGateway delegate;
    private final ControlPlaneMetrics metrics;

    public MeteredFilePushGateway(FilePushGateway delegate, ControlPlaneMetrics metrics) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
    }

    @Override
    public Pushed push(AgentRecord agent, FilePush push) {
        metrics.transferStarted(ControlPlaneMetrics.TransferDirection.PUSH);
        boolean completed = false;
        try {
            Pushed pushed = delegate.push(agent, push);
            completed = true;
            return pushed;
        } finally {
            metrics.transferFinished(ControlPlaneMetrics.TransferDirection.PUSH, completed);
        }
    }
}

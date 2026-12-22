package com.lightningpom.platform.controlplane.observation;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.port.CommandTimedOutException;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import java.time.Instant;
import java.util.Objects;

/**
 * Counts what the socket command gateway already answers: an attempt, a timeout, a lost result and a machine
 * that was not there.
 *
 * <p>A decorator rather than four increments inside the gateway, for two reasons. The gateway's job is the
 * wire protocol - staging the command, waiting for its answer, translating a closed transport - and the
 * delivery tests build it directly with its three collaborators; keeping the counting outside means that
 * shape is unchanged. It also keeps the counters' meaning in one place: these are gateway-level outcomes, not
 * protocol facts, so a reader asking "what does lightningpom.command.timed_out count" finds the answer beside the
 * catch that increments it.
 *
 * <p>The one behaviour this changes is none: every exception is rethrown untouched, so the caller's contract
 * (and its status mapping) is exactly the delegate's.
 */
public final class MeteredCommandGateway implements CommandGateway {

    private final CommandGateway delegate;
    private final ControlPlaneMetrics metrics;

    public MeteredCommandGateway(CommandGateway delegate, ControlPlaneMetrics metrics) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
    }

    @Override
    public CommandResult dispatch(AgentRecord agent, CommandExecutionSpec spec) {
        // Counted before the delegate looks for a session: "the platform tried to dispatch" is the question
        // an operator asks when the failure counters move, and an attempt with no socket is still a dispatch
        // an operator made.
        metrics.commandDispatch();
        try {
            return delegate.dispatch(agent, spec);
        } catch (CommandTimedOutException timedOut) {
            metrics.commandTimedOut();
            throw timedOut;
        } catch (CommandResultLostException lost) {
            metrics.commandResultLost();
            throw lost;
        } catch (AgentUnreachableException unreachable) {
            metrics.commandUnreachable();
            throw unreachable;
        }
    }

    @Override
    public AbortOutcome abort(AgentRecord agent, String commandId, String reason, Instant at) {
        return delegate.abort(agent, commandId, reason, at);
    }

    @Override
    public void disconnect(AgentId agent, String reason) {
        delegate.disconnect(agent, reason);
    }
}

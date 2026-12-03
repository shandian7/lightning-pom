package com.lightningpom.core.port;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.protocol.CommandDispatch;
import com.lightningpom.protocol.CommandResult;
import java.time.Instant;

/**
 * How the control plane reaches a machine. Implementations are outbound only: the agent holds the
 * connection, so no inbound port has to be opened on a customer network.
 *
 * <p>Throws {@link AgentUnreachableException} when the agent has no live session. A command whose
 * outcome was never reported is an unknown, not a failure with a made-up exit code.
 */
public interface CommandGateway {

    CommandResult dispatch(AgentRecord agent, CommandDispatch command);

    /**
     * Sends a root-scoped command to a machine that declared {@code exec.policy}.
     *
     * <p>The default is a refusal: an implementation that has not been taught the V2 frame must say so rather
     * than fall back to the old one, because a peer that asked for a local root cannot be silently run under
     * the old frame's broader semantics. The WebSocket implementation overrides this with the capability gate.
     *
     * @throws AgentPolicyUnsupportedException when the target never declared the capability
     */
    default CommandResult dispatchV2(AgentRecord agent, com.lightningpom.protocol.CommandExecutionSpec spec) {
        throw new AgentPolicyUnsupportedException(agent.name());
    }

    /**
     * Asks that one command be stopped, and says which of the two things actually happened.
     *
     * <p>{@link AbortOutcome#SENT} is the instance-local path: this instance holds the session, the agent
     * advertised the capability, and the frame went out now. {@link AbortOutcome#FILED} is the shared path:
     * this instance cannot deliver the instruction itself, so it wrote it where the instance holding the
     * session will read it on that machine's next heartbeat. The two answers must not be conflated - one is a
     * delivered instruction, the other is a durable request that somebody still has to honour - and the
     * caller's audit line is the operator's only record of which it was.
     *
     * <p>Throws {@link CommandAbortRefusedException} when the agent holding this session never advertised the
     * capability (asking would report success while the process keeps running), or when the id is too long for
     * the instruction column. A command this instance is not driving is no longer a refusal: since {@code T104}
     * there is a row to put the instruction on.
     */
    AbortOutcome abort(AgentRecord agent, String commandId, String reason, Instant at);

    /** The stage-correlated form used by pipeline cancellation. */
    default AbortOutcome abort(
            AgentRecord agent,
            String commandId,
            String reason,
            Instant at,
            String runId,
            String stageRunId,
            int attempt,
            String ackToken,
            boolean ackRequired) {
        return abort(agent, commandId, reason, at);
    }

    /** Whether the instruction left this call was delivered or filed for another instance to deliver. */
    enum AbortOutcome {
        SENT,
        FILED
    }

    /**
     * Ends the control plane's session with a machine, for the moment it stops being entitled to one.
     *
     * <p>Revocation already refuses both a new command and a new handshake, so an implementation that
     * leaves the live session alone is not immediately exploitable. It is closed anyway because the next
     * capability added to that session would otherwise inherit a connection its owner no longer has:
     * entitlement is revoked at the boundary that holds the connection, not only at the boundary that
     * uses it.
     */
    void disconnect(AgentId agent, String reason);
}

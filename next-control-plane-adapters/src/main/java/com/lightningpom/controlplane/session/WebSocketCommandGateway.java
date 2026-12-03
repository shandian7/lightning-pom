package com.lightningpom.controlplane.session;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.observation.ExpiredInstructionCounter;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandAbortRefusedException;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.CommandRefusedException;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.port.CommandTimedOutException;
import com.lightningpom.protocol.CommandDispatch;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.MsgType;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Dispatches over the session the agent already opened. The control plane never connects to an agent.
 *
 * <p>Our own deadline is the agent's timeout plus slack: the agent is expected to report its own
 * timeout first, so exceeding the slack means the answer never arrived.
 */
public class WebSocketCommandGateway implements CommandGateway {

    private static final long SLACK_MILLIS = 10_000;

    private final AgentSessionHandler sessions;
    private final CommandAbortStore aborts;
    private final ExpiredInstructionCounter expiredInstructions;

    /** The two-dependency shape the delivery test was built against; it counts into a private counter. */
    public WebSocketCommandGateway(AgentSessionHandler sessions, CommandAbortStore aborts) {
        this(sessions, aborts, new ExpiredInstructionCounter());
    }

    public WebSocketCommandGateway(
            AgentSessionHandler sessions, CommandAbortStore aborts, ExpiredInstructionCounter expiredInstructions) {
        this.sessions = sessions;
        this.aborts = aborts;
        this.expiredInstructions = Objects.requireNonNull(expiredInstructions, "expiredInstructions");
    }

    @Override
    public CommandResult dispatch(AgentRecord agent, CommandDispatch command) {
        AgentSession session = liveSession(agent);
        CompletableFuture<CommandResult> future = session.stage(command.commandId());
        try {
            session.send(MsgType.COMMAND_DISPATCH, command);
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandon(command.commandId());
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-dispatch", e);
        }
        return await(agent, session, command.commandId(), command.timeoutMillis(), future);
    }

    /**
     * The V2 gate: a root-scoped frame is sent only to a machine that declared {@code exec.policy}. It is a
     * refusal here, not a silent downgrade to the old frame - the caller asked for a local boundary and would
     * be misled by an answer produced without one. The legacy path remains for callers that explicitly opt in.
     */
    @Override
    public CommandResult dispatchV2(AgentRecord agent, com.lightningpom.protocol.CommandExecutionSpec spec) {
        AgentSession session = liveSession(agent);
        if (!session.supportsExecPolicy()) {
            throw new com.lightningpom.core.port.AgentPolicyUnsupportedException(agent.name());
        }
        CompletableFuture<CommandResult> future = session.stage(spec.commandId());
        try {
            session.send(MsgType.COMMAND_DISPATCH_V2, spec);
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandon(spec.commandId());
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-dispatch", e);
        }
        return await(agent, session, spec.commandId(), spec.timeoutMillis(), future);
    }

    private AgentSession liveSession(AgentRecord agent) {
        return sessions.sessionFor(agent.id())
                .filter(AgentSession::isAuthenticated)
                .orElseThrow(() -> new AgentUnreachableException("agent " + agent.name() + " has no live session"));
    }

    private CommandResult await(
            AgentRecord agent,
            AgentSession session,
            String commandId,
            long timeoutMillis,
            CompletableFuture<CommandResult> future) {
        try {
            return future.get(timeoutMillis + SLACK_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            session.abandon(commandId);
            throw new CommandTimedOutException("no result for " + commandId + " from agent " + agent.name());
        } catch (InterruptedException e) {
            session.abandon(commandId);
            Thread.currentThread().interrupt();
            throw new CommandTimedOutException("interrupted awaiting " + commandId);
        } catch (ExecutionException e) {
            session.abandon(commandId);
            if (e.getCause() instanceof CommandResultLostException lost) {
                // The heartbeat already answered for this command; wrapping it as "failed to run" would
                // report a transport failure for a machine that is alive and told us so.
                throw lost;
            }
            if (e.getCause() instanceof CommandRefusedException refused) {
                // The machine answered too, and its answer was that it would not run this. Calling that
                // unreachable would send the operator looking for a socket problem that does not exist.
                throw refused;
            }
            throw new AgentUnreachableException("agent " + agent.name() + " failed to run the command", e);
        }
    }

    @Override
    public AbortOutcome abort(AgentRecord agent, String commandId, String reason, Instant at) {
        return abort(agent, commandId, reason, at, commandId, commandId, 1, commandId, false, false);
    }

    @Override
    public AbortOutcome abort(
            AgentRecord agent,
            String commandId,
            String reason,
            Instant at,
            String runId,
            String stageRunId,
            int attempt,
            String ackToken,
            boolean ackRequired) {
        return abort(agent, commandId, reason, at, runId, stageRunId, attempt, ackToken, ackRequired, true);
    }

    /**
     * The two paths share every refusal and every frame, and differ in one thing: an abort nobody asked for
     * a stage is a plain instruction, while a stage abort carries the correlation its acknowledgement is
     * matched on. The wire frame always names something, because the protocol refuses a blank correlation -
     * a plain abort answers with the command id itself.
     */
    private AbortOutcome abort(
            AgentRecord agent,
            String commandId,
            String reason,
            Instant at,
            String runId,
            String stageRunId,
            int attempt,
            String ackToken,
            boolean ackRequired,
            boolean correlated) {
        Optional<AgentSession> live = sessions.sessionFor(agent.id()).filter(AgentSession::isAuthenticated);
        if (live.filter(session -> session.supportsCommandAbort() && session.isDriving(commandId))
                .isPresent()) {
            // The instance-local path: this instance holds the socket, the machine advertised the capability,
            // and it is waiting for this command's own answer. The frame goes out now.
            live.get().sendAbort(commandId, reason, runId, stageRunId, attempt, ackToken, ackRequired);
            return AbortOutcome.SENT;
        }
        if (live.isPresent() && !live.get().supportsCommandAbort()) {
            // An agent that does not know the frame ignores it, so asking would report success while the
            // process keeps running. Refusing here is the difference between an answer and a silent no-op -
            // and this instance is the one party that can see what the agent advertised.
            throw new CommandAbortRefusedException(
                    ErrorCode.NOT_SUPPORTED,
                    "agent " + agent.name() + " did not advertise the command-abort capability");
        }
        if (live.filter(session -> session.knowsItIsNotRunning(commandId)).isPresent()) {
            // This instance holds the session, and the machine's own report says it is not running that
            // command, so filing would be a request nobody can honour. Refusing is the answer a caller can
            // act on - and it is only available when the truth is actually observable from here.
            throw new CommandAbortRefusedException(
                    ErrorCode.CONFLICT,
                    "agent " + agent.name() + " reports it is not running command " + commandId
                            + ", so there is nothing to stop");
        }
        if (commandId.length() > CommandAbortStore.MAX_COMMAND_ID_CHARS) {
            throw new CommandAbortRefusedException(
                    ErrorCode.INVALID_REQUEST,
                    "command id is longer than " + CommandAbortStore.MAX_COMMAND_ID_CHARS
                            + " characters, so it cannot be filed as an instruction");
        }
        boolean filed = correlated
                ? aborts.request(
                        agent.tenant(),
                        agent.id(),
                        commandId,
                        reason,
                        at,
                        runId,
                        stageRunId,
                        attempt,
                        ackToken,
                        ackRequired)
                : aborts.request(agent.tenant(), agent.id(), commandId, reason, at);
        if (!filed) {
            throw new CommandAbortRefusedException(
                    ErrorCode.CONFLICT,
                    "an instruction for command " + commandId + " is already filed by another tenant");
        }
        // Pruning rides on the only path that grows the table, the way the nonce store evicts on issue: an
        // operator's abort is rare traffic, so this costs one indexed delete per request and no timer.
        int dropped = aborts.collect(at, CommandAbortStore.INSTRUCTION_KEEP);
        expiredInstructions.record(dropped);
        return AbortOutcome.FILED;
    }

    @Override
    public void disconnect(AgentId agent, String reason) {
        sessions.disconnectLocal(agent, reason);
    }
}

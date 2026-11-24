package com.lightningpom.controlplane.session;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.observation.ExpiredInstructionCounter;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandAbortRefusedException;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.CommandGateway;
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
        AgentSession session = sessions.sessionFor(agent.id())
                .filter(AgentSession::isAuthenticated)
                .orElseThrow(() -> new AgentUnreachableException("agent " + agent.name() + " has no live session"));

        CompletableFuture<CommandResult> future = session.stage(command.commandId());
        try {
            session.send(MsgType.COMMAND_DISPATCH, command);
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandon(command.commandId());
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-dispatch", e);
        }

        try {
            return future.get(command.timeoutMillis() + SLACK_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            session.abandon(command.commandId());
            throw new CommandTimedOutException("no result for " + command.commandId() + " from agent " + agent.name());
        } catch (InterruptedException e) {
            session.abandon(command.commandId());
            Thread.currentThread().interrupt();
            throw new CommandTimedOutException("interrupted awaiting " + command.commandId());
        } catch (ExecutionException e) {
            session.abandon(command.commandId());
            if (e.getCause() instanceof CommandResultLostException lost) {
                // The heartbeat already answered for this command; wrapping it as "failed to run" would
                // report a transport failure for a machine that is alive and told us so.
                throw lost;
            }
            throw new AgentUnreachableException("agent " + agent.name() + " failed to run the command", e);
        }
    }

    @Override
    public AbortOutcome abort(AgentRecord agent, String commandId, String reason, Instant at) {
        Optional<AgentSession> live = sessions.sessionFor(agent.id()).filter(AgentSession::isAuthenticated);
        if (live.filter(session -> session.supportsCommandAbort() && session.isDriving(commandId))
                .isPresent()) {
            // The instance-local path: this instance holds the socket, the machine advertised the capability,
            // and it is waiting for this command's own answer. The frame goes out now.
            live.get().sendAbort(commandId, reason);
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
        if (!aborts.request(agent.tenant(), agent.id(), commandId, reason, at)) {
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
        sessions.sessionFor(agent).ifPresent(session -> session.closeForPolicyReason(reason));
    }
}

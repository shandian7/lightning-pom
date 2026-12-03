package com.lightningpom.core.usecase;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.command.CommandRun;
import com.lightningpom.core.command.CommandRunExecutor;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.command.CommandRunStore;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandRefusedException;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.port.CommandTimedOutException;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.protocol.CommandDispatch;
import com.lightningpom.protocol.CommandResult;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Starts one command as an asynchronous run: the row is written first, the request answers 202, and a worker
 * waits for the machine.
 *
 * <p>The wait is deliberately off the request thread. A command may run for ten minutes; holding an HTTP
 * request and a socket for that long is what made the old synchronous route a capacity problem. The row is
 * the durable answer: a caller polls it, a timeout is a terminal state, and a lost result is a failed run.
 */
public final class StartCommandRunUseCase {

    private final AgentStore agents;
    private final DispatchCommandUseCase dispatch;
    private final CommandRunStore runs;
    private final CommandRunExecutor executor;

    public StartCommandRunUseCase(
            AgentStore agents, DispatchCommandUseCase dispatch, CommandRunStore runs, CommandRunExecutor executor) {
        this.agents = agents;
        this.dispatch = dispatch;
        this.runs = runs;
        this.executor = executor;
    }

    public CommandRun start(Principal caller, TenantId tenant, AgentId agentId, CommandDispatch command, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.DISPATCH_COMMAND, tenant);
        RoleBasedAuthorizer.requireRow(
                caller, Action.DISPATCH_COMMAND, ResourceType.AGENT, tenant, agentId.value(), null);
        AgentRecord agent = AgentScope.requireActive(agents, tenant, agentId);

        CommandRun run = new CommandRun(
                UUID.randomUUID(),
                tenant,
                agent.id(),
                caller.id(),
                command.commandId(),
                null,
                CommandRunStatus.QUEUED,
                null,
                null,
                null,
                0,
                null,
                0,
                false,
                false,
                now,
                null,
                null);
        runs.create(run);
        // The retention sweep rides on the only path that grows the table, the same shape the abort store uses.
        runs.collect(tenant, now.minus(Duration.ofDays(CommandRunStore.RETENTION_DAYS)));

        UUID runId = run.id();
        executor.submit(() -> runInBackground(caller, tenant, agent.id(), command, runId));
        return run;
    }

    private void runInBackground(
            Principal caller, TenantId tenant, AgentId agentId, CommandDispatch command, UUID runId) {
        runs.markRunning(tenant, runId, Instant.now());
        try {
            CommandResult result = dispatch.dispatch(caller, tenant, agentId, command, Instant.now());
            finish(tenant, runId, statusOf(result), failureOf(result), result, Instant.now());
        } catch (CommandTimedOutException timedOut) {
            // The agent may still be running, but the platform's answer is the deadline. The terminal row is
            // the fact; the machine's own report is not a second run.
            finish(tenant, runId, CommandRunStatus.TIMED_OUT, null, null, Instant.now());
        } catch (CommandResultLostException lost) {
            finish(tenant, runId, CommandRunStatus.FAILED, CommandRun.RESULT_LOST, null, Instant.now());
        } catch (AgentUnreachableException unreachable) {
            finish(tenant, runId, CommandRunStatus.FAILED, CommandRun.AGENT_UNREACHABLE, null, Instant.now());
        } catch (RuntimeException failed) {
            // A refusal is a failure with a reason the operator can act on, so it reads as one rather than
            // as the generic error: the machine answered, its own policy would not run this, and the code
            // says which part of the request was refused.
            String reason = failed instanceof CommandRefusedException refused
                    ? CommandRun.POLICY_REFUSED + refused.code()
                    : CommandRun.ERROR;
            finish(tenant, runId, CommandRunStatus.FAILED, reason, null, Instant.now());
        }
    }

    private void finish(
            TenantId tenant,
            UUID runId,
            CommandRunStatus status,
            String failureReason,
            CommandResult result,
            Instant at) {
        CommandRunTerminal.finish(runs, tenant, runId, status, failureReason, result, at);
    }

    private static CommandRunStatus statusOf(CommandResult result) {
        if (result.timedOut()) {
            return CommandRunStatus.TIMED_OUT;
        }
        if (result.exitCode() == null) {
            return CommandRunStatus.ABORTED;
        }
        return result.exitCode() == 0 ? CommandRunStatus.SUCCEEDED : CommandRunStatus.FAILED;
    }

    private static String failureOf(CommandResult result) {
        if (result.timedOut()) {
            return null;
        }
        if (result.exitCode() == null) {
            return null;
        }
        return result.exitCode() == 0 ? null : CommandRun.EXIT_CODE;
    }
}

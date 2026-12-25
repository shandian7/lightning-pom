/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.asset.core.usecase;

import com.lightningpom.asset.core.command.CommandRun;
import com.lightningpom.asset.core.command.CommandRunStore;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.command.CommandRunExecutor;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.port.AgentPolicyUnsupportedException;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandRefusedException;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.port.CommandTimedOutException;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;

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
    private final Clock clock;

    public StartCommandRunUseCase(
            AgentStore agents,
            DispatchCommandUseCase dispatch,
            CommandRunStore runs,
            CommandRunExecutor executor,
            Clock clock) {
        this.agents = agents;
        this.dispatch = dispatch;
        this.runs = runs;
        this.executor = executor;
        this.clock = clock;
    }

    public CommandRun start(
            Principal caller, TenantId tenant, AgentId agentId, CommandExecutionSpec spec, Instant now) {
        return start(caller, tenant, agentId, spec, false, now);
    }

    /**
     * The one way to start a command. A machine that never advertised {@code exec.policy} fails the run with
     * {@link CommandRun#AGENT_POLICY_UNSUPPORTED} rather than silently receiving a frame it cannot honour.
     */
    public CommandRun start(
            Principal caller,
            TenantId tenant,
            AgentId agentId,
            CommandExecutionSpec spec,
            boolean environmentDropped,
            Instant now) {
        AgentRecord agent = requireDispatch(caller, tenant, agentId);
        CommandRun run = createRun(caller, tenant, agent, spec.commandId(), environmentDropped, now);
        UUID runId = run.id();
        // The dispatch asks the authorizer again on the worker thread, and a ScopedValue does not cross
        // that boundary: without capture the snapshot would be unbound there and the second ask would fail.
        executor.submit(PermissionContext.capture(() -> runInBackground(
                tenant, runId, () -> dispatch.dispatch(caller, tenant, agent.id(), spec, clock.instant()))));
        return run;
    }

    private AgentRecord requireDispatch(Principal caller, TenantId tenant, AgentId agentId) {
        RoleBasedAuthorizer.require(caller, Action.DISPATCH_COMMAND, tenant);
        RoleBasedAuthorizer.requireRow(
                caller, Action.DISPATCH_COMMAND, ResourceType.AGENT, tenant, agentId.value(), null);
        return AgentScope.requireActive(agents, tenant, agentId);
    }

    private CommandRun createRun(
            Principal caller,
            TenantId tenant,
            AgentRecord agent,
            String commandId,
            boolean environmentDropped,
            Instant now) {
        CommandRun run = new CommandRun(
                UUID.randomUUID(),
                tenant,
                agent.id(),
                caller.id(),
                commandId,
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
                null,
                environmentDropped);
        runs.create(run);
        // The retention sweep rides on the only path that grows the table, the same shape the abort store uses.
        runs.collect(tenant, now.minus(Duration.ofDays(CommandRunStore.RETENTION_DAYS)));
        return run;
    }

    private void runInBackground(TenantId tenant, UUID runId, Supplier<CommandResult> call) {
        runs.markRunning(tenant, runId, clock.instant());
        try {
            CommandResult result = call.get();
            finish(tenant, runId, statusOf(result), failureOf(result), result, clock.instant());
        } catch (CommandTimedOutException timedOut) {
            // The agent may still be running, but the platform's answer is the deadline. The terminal row is
            // the fact; the machine's own report is not a second run.
            finish(tenant, runId, CommandRunStatus.TIMED_OUT, null, null, clock.instant());
        } catch (CommandResultLostException lost) {
            finish(tenant, runId, CommandRunStatus.FAILED, CommandRun.RESULT_LOST, null, clock.instant());
        } catch (AgentUnreachableException unreachable) {
            finish(tenant, runId, CommandRunStatus.FAILED, CommandRun.AGENT_UNREACHABLE, null, clock.instant());
        } catch (AgentPolicyUnsupportedException unsupported) {
            finish(tenant, runId, CommandRunStatus.FAILED, CommandRun.AGENT_POLICY_UNSUPPORTED, null, clock.instant());
        } catch (RuntimeException failed) {
            // A refusal is a failure with a reason the operator can act on, so it reads as one rather than
            // as the generic error: the machine answered, its own policy would not run this, and the code
            // says which part of the request was refused.
            String reason = failed instanceof CommandRefusedException refused
                    ? CommandRun.POLICY_REFUSED + refused.code()
                    : CommandRun.ERROR;
            finish(tenant, runId, CommandRunStatus.FAILED, reason, null, clock.instant());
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

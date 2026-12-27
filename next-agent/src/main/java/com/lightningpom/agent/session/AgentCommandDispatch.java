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
package com.lightningpom.agent.session;

import com.lightningpom.agent.exec.CommandRefusedException;
import com.lightningpom.agent.exec.CommandRunner;
import com.lightningpom.agent.exec.ExecutionPolicy;
import com.lightningpom.protocol.CommandAbort;
import com.lightningpom.protocol.CommandRefused;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.ErrorFrame;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.StageExitAck;
import com.lightningpom.protocol.StageExitResult;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

/**
 * The command half of the dispatch: one V2 dispatch frame runs under the machine's own concurrency ceiling, a stop
 * frame aborts by id and is answered, and the activity report reads the sets the run left behind.
 *
 * <p>The ceiling is local configuration: a peer cannot raise it, and a deployment that needs more concurrent work
 * says so on the machine itself. Invalid values fall back to the conventional limit rather than starting an agent
 * that refuses every command.
 */
final class AgentCommandDispatch {

    private static final System.Logger LOG = System.getLogger("lightningpom.agent.session");

    private final AgentFrameSender sender;
    private final CommandRunner runner;
    private final ExecutionPolicy policy;
    private final Semaphore commandPermits = new Semaphore(configuredMaxConcurrentCommands());

    /**
     * The commands this agent is executing right now, by id. The heartbeat reports it because the contract says
     * that field is how a control plane learns a command is still running.
     */
    private final Set<String> running = ConcurrentHashMap.newKeySet();

    /**
     * The stop frame last received for each running command. Kept only so the activity report can carry the
     * pipeline identity back: a command that never received an abort has a command id and nothing else, and the
     * platform is expected to resolve it. Removed with the command, so a stale token cannot outlive its process.
     */
    private final Map<String, CommandAbort> commandStops = new ConcurrentHashMap<>();

    private final Map<String, Boolean> commandAbortConfirmed = new ConcurrentHashMap<>();

    AgentCommandDispatch(AgentFrameSender sender, ExecutionPolicy policy) {
        this.sender = sender;
        this.policy = Objects.requireNonNull(policy, "policy");
        this.runner = new CommandRunner(CommandRunner.DEFAULT_MAX_OUTPUT_BYTES, policy);
    }

    /** The live command ids, sorted by the heartbeat; the activity report takes them unsorted. */
    Set<String> runningIds() {
        return running;
    }

    Map<String, CommandAbort> stopMap() {
        return commandStops;
    }

    /** Whether this machine has both local execution roots and an enforcing policy to advertise. */
    boolean advertisesExecPolicy() {
        return policy.roots().enabled() && policy.enforcing();
    }

    void run(com.lightningpom.protocol.CommandExecutionSpec spec) {
        run(spec.commandId(), () -> runner.run(spec, output -> sender.send(MsgType.COMMAND_OUTPUT, output)));
    }

    void abort(CommandAbort abort) {
        commandStops.put(abort.commandId(), abort);
        boolean wasRunning = running.contains(abort.commandId());
        boolean confirmed =
                abort.ackRequired() ? runner.abortConfirmed(abort.commandId()) : runner.abort(abort.commandId());
        commandAbortConfirmed.put(abort.commandId(), confirmed);
        if (abort.ackRequired() && !wasRunning) {
            sendCommandExitAck(abort, confirmed ? StageExitResult.ALREADY_EXITED : StageExitResult.NOT_FOUND);
        }
        if (!confirmed) {
            sender.send(
                    MsgType.ERROR,
                    new ErrorFrame(ErrorCode.NOT_FOUND, "no running command " + abort.commandId(), null));
        }
    }

    private void run(String commandId, Supplier<CommandResult> execution) {
        if (!commandPermits.tryAcquire()) {
            // The ceiling is this machine's own setting, never the control plane's. A refusal is an answer:
            // the run row says the machine was at capacity instead of waiting out its deadline.
            sender.send(
                    MsgType.COMMAND_REFUSED,
                    new CommandRefused(
                            commandId,
                            "RATE_LIMITED",
                            "command",
                            "the agent already runs its maximum number of concurrent commands"));
            return;
        }
        running.add(commandId);
        try {
            CommandResult result = execution.get();
            sender.send(MsgType.COMMAND_RESULT, result);
            CommandAbort stop = commandStops.get(commandId);
            if (stop != null && stop.ackRequired()) {
                sendCommandExitAck(
                        stop,
                        Boolean.TRUE.equals(commandAbortConfirmed.get(commandId))
                                ? StageExitResult.EXITED
                                : StageExitResult.TIMEOUT);
            }
        } catch (CommandRefusedException refused) {
            // A refusal is an answer, not a failure to answer: the machine decided not to run this, and
            // the operator is owed that decision rather than a deadline running out. The frame carries the
            // reason, so the run row can say "the machine's policy refused it" instead of "it timed out".
            sender.send(
                    MsgType.COMMAND_REFUSED,
                    new CommandRefused(commandId, refused.code(), refused.field(), refused.getMessage()));
        } catch (RuntimeException e) {
            // The control plane's own deadline covers a result that never arrives, but this machine
            // still owes the operator the one fact that survives the missing result: which command
            // died here. Failure words never enter the wire frame, so the log line is where they live.
            LOG.log(
                    System.Logger.Level.WARNING,
                    () -> "command " + commandId
                            + " failed before a result could be sent: "
                            + e.getClass().getSimpleName()
                            + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        } finally {
            // Removed even when the result could not be sent: the command really stopped running, and a set
            // that kept it would tell the control plane a process is alive on this machine after it is gone.
            running.remove(commandId);
            commandStops.remove(commandId);
            commandAbortConfirmed.remove(commandId);
            commandPermits.release();
        }
    }

    private static int configuredMaxConcurrentCommands() {
        String raw = System.getProperty(
                "lightningpom.agent.command.max-concurrent",
                System.getenv().getOrDefault("LIGHTNINGPOM_AGENT_COMMAND_MAX_CONCURRENT", "8"));
        try {
            int value = Integer.parseInt(raw.trim());
            return value > 0 ? value : 8;
        } catch (NumberFormatException invalid) {
            return 8;
        }
    }

    private void sendCommandExitAck(CommandAbort abort, StageExitResult result) {
        sender.send(
                MsgType.STAGE_EXIT_ACK,
                new StageExitAck(
                        abort.runId(),
                        abort.stageRunId(),
                        abort.attempt(),
                        abort.ackToken(),
                        null,
                        null,
                        null,
                        result == StageExitResult.EXITED || result == StageExitResult.ALREADY_EXITED,
                        result));
    }
}

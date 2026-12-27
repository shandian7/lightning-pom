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
import com.lightningpom.asset.core.usecase.ScriptPreparation.Prepared;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.command.CommandRunExecutor;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandOutputSink;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.port.CommandTimedOutException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * The asynchronous half of {@link RunScriptUseCase}: expand, write the queued row, then hand the wait to a worker.
 *
 * <p>Extracted from the use case so its public {@code start}/{@code startTracked} overloads stay thin delegates.
 * The script-run row and its audit event are still appended by the use case through {@link ScriptRunRecorder};
 * this class owns the command run's lifecycle and nothing that writes the chain.
 */
final class ScriptRunStarter {

    private final CommandRunStore commandRuns;
    private final CommandRunExecutor commandRunExecutor;
    private final ScriptPreparation preparation;
    private final DispatchCommandUseCase dispatch;
    private final UnitOfWork unitOfWork;
    private final ScriptRunRecorder recorder;

    ScriptRunStarter(
            CommandRunStore commandRuns,
            CommandRunExecutor commandRunExecutor,
            ScriptPreparation preparation,
            DispatchCommandUseCase dispatch,
            UnitOfWork unitOfWork,
            ScriptRunRecorder recorder) {
        this.commandRuns = commandRuns;
        this.commandRunExecutor = commandRunExecutor;
        this.preparation = preparation;
        this.dispatch = dispatch;
        this.unitOfWork = unitOfWork;
        this.recorder = recorder;
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    CommandRun start(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Instant now,
            Consumer<CommandRun> createdInTx,
            Map<String, String> environment,
            UUID scriptRunId,
            Runnable onTerminal,
            CommandOutputSink outputSink) {
        if (commandRuns == null || commandRunExecutor == null) {
            throw new IllegalStateException("the asynchronous run store is not wired");
        }
        Prepared prepared = preparation.prepare(
                caller, scriptId, agentId, variables, secretRefs, timeoutMillis, environment, outputSink);
        CommandExecutionSpec spec = prepared.spec();
        CommandRun run = new CommandRun(
                UUID.randomUUID(),
                caller.tenant(),
                agentId,
                caller.id(),
                spec.commandId(),
                prepared.script().id(),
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
        unitOfWork.run(() -> {
            commandRuns.create(run);
            if (createdInTx != null) {
                createdInTx.accept(run);
            }
            return null;
        });
        commandRuns.collect(caller.tenant(), now.minus(Duration.ofDays(CommandRunStore.RETENTION_DAYS)));

        UUID runId = run.id();
        // The dispatch asks the authorizer again on the worker thread; capture carries the snapshot there.
        commandRunExecutor.submit(PermissionContext.capture(() -> {
            try {
                runInBackground(prepared, runId, scriptRunId);
            } finally {
                if (onTerminal != null) {
                    onTerminal.run();
                }
            }
        }));
        return run;
    }

    private void runInBackground(Prepared prepared, UUID runId, UUID scriptRunId) {
        TenantId tenant = prepared.caller().tenant();
        commandRuns.markRunning(tenant, runId, Instant.now());
        try {
            CommandResult result = dispatch.dispatch(
                    prepared.caller(),
                    tenant,
                    prepared.agentId(),
                    prepared.spec(),
                    Instant.now(),
                    AuditTargets.SCRIPT + prepared.script().id(),
                    prepared.outputSink());
            finishRun(
                    tenant,
                    runId,
                    ScriptRunStatuses.runStatus(result),
                    ScriptRunStatuses.failureOf(result),
                    result,
                    Instant.now());
            recorder.record(prepared.caller(), prepared, result, Instant.now(), scriptRunId);
        } catch (CommandTimedOutException timedOut) {
            finishRun(tenant, runId, CommandRunStatus.TIMED_OUT, null, null, Instant.now());
        } catch (CommandResultLostException lost) {
            finishRun(tenant, runId, CommandRunStatus.FAILED, CommandRun.RESULT_LOST, null, Instant.now());
        } catch (AgentUnreachableException unreachable) {
            finishRun(tenant, runId, CommandRunStatus.FAILED, CommandRun.AGENT_UNREACHABLE, null, Instant.now());
        } catch (RuntimeException failed) {
            finishRun(tenant, runId, CommandRunStatus.FAILED, CommandRun.ERROR, null, Instant.now());
        }
    }

    private void finishRun(
            TenantId tenant,
            UUID runId,
            CommandRunStatus status,
            String failureReason,
            CommandResult result,
            Instant at) {
        CommandRunTerminal.finish(commandRuns, tenant, runId, status, failureReason, result, at);
    }

    /** Writes the script-run row and its audit event; owned by the use case so the append stays in the class the inventory names. */
    @FunctionalInterface
    interface ScriptRunRecorder {
        void record(Principal caller, Prepared prepared, CommandResult result, Instant at, UUID scriptRunId);
    }
}

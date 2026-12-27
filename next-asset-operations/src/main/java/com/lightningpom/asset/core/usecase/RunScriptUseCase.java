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
import com.lightningpom.asset.core.script.Script;
import com.lightningpom.asset.core.script.ScriptRunStore;
import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.asset.core.usecase.ScriptPreparation.Prepared;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.command.CommandRunExecutor;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.AuditGapSupport;
import com.lightningpom.core.port.CommandOutputSink;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.core.usecase.ScriptRunOutcome;
import com.lightningpom.core.variable.TenantVariableResolver;
import com.lightningpom.protocol.CommandResult;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Runs one stored script on one machine: expand the body, dispatch it through the existing command channel,
 * and record that the script ran.
 *
 * <p>The target is an argument, not a property of the script, which is what lets one script run on many
 * machines without a second version of its body. The body is expanded here, on the control plane, so the
 * stored row remains the text an operator reviewed.
 *
 * <p>Secrets are credentials of existing assets, referenced by placeholder name: {@code secretRefs} maps a
 * placeholder to an asset id. They are decrypted into this call only and injected as values - shell-quoted
 * words for a SHELL script, raw argv elements for an ARGV script - and neither the store nor the chain ever
 * sees the plaintext — the dispatch row names the script instead of the
 * argv, and the run row records counts rather than names or values.
 *
 * <p>{@code SHELL} scripts run under {@code sh -c}. That is the POSIX shell the quoting rule is written for;
 * a machine without a POSIX shell fails at process start, which is a deployment boundary rather than a
 * second quoting rule hidden in code. {@code ARGV} scripts do not use a shell at all: the stored lines are
 * decoded to a vector and each element is expanded without quoting, so a value's metacharacters stay data.
 *
 * <p>Authorization is {@code DISPATCH_COMMAND}, checked before the script is read: an account that may read
 * the library but not run anything must not learn which ids exist from a 404.
 *
 * <p><b>The rollback is an audit gap, and the chain check cannot see it.</b> The run row, the event and the
 * chain head all roll back together, so sequence numbers stay contiguous and every integrity query still
 * reports zero gaps - but the script really did run, the machine is not going to un-run it. The outcome is
 * returned rather than hidden, the loss gets a structured WARN free of the variables and secrets, and one
 * tick lands on {@link AuditGapCounter}, which the operations page exposes. A retry is deliberately not
 * attempted: replaying the bookkeeping would not replay the script, but replaying the script to write its
 * row would run it twice - the same refusal {@link DispatchCommandUseCase} states.
 */
public final class RunScriptUseCase {

    public static final String ACTION = "script.run";

    /** Used when the request omits a timeout; the same ceiling the command route applies. */
    public static final long DEFAULT_TIMEOUT_MILLIS = 60_000L;

    public static final long MAX_TIMEOUT_MILLIS = 600_000L;

    private static final System.Logger LOG = System.getLogger(RunScriptUseCase.class.getName());

    private final ScriptRunStore runs;
    private final DispatchCommandUseCase dispatch;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;
    private final ScriptPreparation preparation;
    private final ScriptRunStarter starter;

    public RunScriptUseCase(
            ScriptStore scripts,
            ScriptRunStore runs,
            AssetStore assets,
            AssetSecretCipher cipher,
            DispatchCommandUseCase dispatch,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this(scripts, runs, assets, cipher, dispatch, audit, unitOfWork, new AuditGapCounter());
    }

    public RunScriptUseCase(
            ScriptStore scripts,
            ScriptRunStore runs,
            AssetStore assets,
            AssetSecretCipher cipher,
            DispatchCommandUseCase dispatch,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        this(scripts, runs, assets, cipher, dispatch, audit, unitOfWork, auditGaps, null, null);
    }

    /** The Spring wiring: the synchronous run keeps working, and {@link #start} also needs the run store. */
    public RunScriptUseCase(
            ScriptStore scripts,
            ScriptRunStore runs,
            AssetStore assets,
            AssetSecretCipher cipher,
            DispatchCommandUseCase dispatch,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps,
            CommandRunStore commandRuns,
            CommandRunExecutor commandRunExecutor) {
        this(
                scripts,
                runs,
                assets,
                cipher,
                dispatch,
                audit,
                unitOfWork,
                auditGaps,
                commandRuns,
                commandRunExecutor,
                TenantVariableResolver.NONE);
    }

    /**
     * The wired shape: the tenant's variables are merged under every run. A run parameter with the same
     * name wins, and a secret reference wins over both - the caller who named a value for this run meant it.
     */
    public RunScriptUseCase(
            ScriptStore scripts,
            ScriptRunStore runs,
            AssetStore assets,
            AssetSecretCipher cipher,
            DispatchCommandUseCase dispatch,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps,
            CommandRunStore commandRuns,
            CommandRunExecutor commandRunExecutor,
            TenantVariableResolver tenantVariables) {
        this.runs = runs;
        this.dispatch = dispatch;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.auditGaps = auditGaps;
        this.preparation = new ScriptPreparation(scripts, assets, cipher, tenantVariables);
        this.starter = new ScriptRunStarter(
                commandRuns, commandRunExecutor, preparation, dispatch, unitOfWork, this::recordScriptRun);
    }

    /**
     * @param variables  values for the body's placeholders, supplied by the caller
     * @param secretRefs placeholder name to asset id; the credential of each asset supplies the value
     * @param timeoutMillis null means {@link #DEFAULT_TIMEOUT_MILLIS}
     */
    public ScriptRunOutcome run(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Instant now) {
        return run(caller, scriptId, agentId, variables, secretRefs, timeoutMillis, Map.of(), now);
    }

    /** The backward-compatible environment extension used by pipeline SCRIPT stages. */
    public ScriptRunOutcome run(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Map<String, String> environment,
            Instant now) {
        requireDispatch(caller);
        Prepared prepared =
                preparation.prepare(caller, scriptId, agentId, variables, secretRefs, timeoutMillis, environment, null);
        Script script = prepared.script();
        CommandResult result = dispatch.dispatch(
                caller, caller.tenant(), agentId, prepared.spec(), now, AuditTargets.SCRIPT + script.id(), null);

        ScriptRun run = new ScriptRun(
                UUID.randomUUID(),
                caller.tenant(),
                script.id(),
                agentId,
                result.commandId(),
                caller.id(),
                now,
                result.exitCode(),
                ScriptRunStatuses.statusOf(result));
        try {
            unitOfWork.run(() -> {
                runs.record(run);
                String detail = AuditDetails.checked(ScriptRunDescription.describe(
                        run, script.kind(), result.outputIncomplete(), variables, secretRefs));
                audit.append(AuditEvent.of(
                        caller.tenant(), caller.id(), ACTION, AuditTargets.SCRIPT + script.id(), detail, now));
                return null;
            });
        } catch (RuntimeException rolledBack) {
            // Structured, bounded, and free of the variables and secrets: this line is the only evidence
            // the loss happened. The outcome still reaches the caller below - the script has run either way.
            AuditGapSupport.record(
                    auditGaps,
                    LOG,
                    "action=" + ACTION + " runId=" + run.id() + " commandId=" + run.commandId() + " agentId=" + agentId
                            + " tenant=" + caller.tenant(),
                    rolledBack);
        }
        return new ScriptRunOutcome(run, result);
    }

    /**
     * Starts one script asynchronously: the body is expanded and the credentials are opened on the request
     * thread, then the row is written and the dispatch goes to a worker. The caller answers 202 with the run id.
     *
     * <p>Expansion stays synchronous on purpose: an unknown placeholder or a missing asset is a caller mistake
     * that must be answered with 400/404 before a run row exists, and decrypting a secret is not work to defer
     * behind a 202. The long part - waiting for the machine - is what moves off the request.
     */
    public CommandRun start(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Instant now) {
        requireDispatch(caller);
        return starter.start(
                caller, scriptId, agentId, variables, secretRefs, timeoutMillis, now, null, null, null, null, null);
    }

    /**
     * The same start, with a hook that runs inside the run row's own transaction. A batch dispatcher passes a
     * linkage here so the target learns its run id in the same commit that creates the row: a failed linkage
     * rolls the row back (the target stays pending and is retried cleanly) rather than orphaning a run whose
     * target never knew about it, which is what a separate write-after-create allowed. The executor is
     * submitted only after the transaction commits, so the background thread always sees a committed row.
     */
    public CommandRun start(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Instant now,
            Consumer<CommandRun> createdInTx) {
        requireDispatch(caller);
        return starter.start(
                caller,
                scriptId,
                agentId,
                variables,
                secretRefs,
                timeoutMillis,
                now,
                createdInTx,
                Map.of(),
                null,
                null,
                null);
    }

    /** Starts a script and returns both persistent identities so an orchestrator can link and cancel it. */
    public AsyncScriptRun startTracked(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Map<String, String> environment,
            Instant now,
            Runnable onTerminal) {
        return startTracked(
                caller, scriptId, agentId, variables, secretRefs, timeoutMillis, environment, now, onTerminal, null);
    }

    public AsyncScriptRun startTracked(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Map<String, String> environment,
            Instant now,
            Runnable onTerminal,
            CommandOutputSink outputSink) {
        requireDispatch(caller);
        UUID scriptRunId = UUID.randomUUID();
        CommandRun command = starter.start(
                caller,
                scriptId,
                agentId,
                variables,
                secretRefs,
                timeoutMillis,
                now,
                null,
                environment,
                scriptRunId,
                onTerminal,
                outputSink);
        return new AsyncScriptRun(scriptRunId, command);
    }

    private static void requireDispatch(Principal caller) {
        RoleBasedAuthorizer.require(caller, Action.DISPATCH_COMMAND, caller.tenant());
    }

    private void recordScriptRun(
            Principal caller, Prepared prepared, CommandResult result, Instant at, UUID scriptRunId) {
        Script script = prepared.script();
        ScriptRun run = new ScriptRun(
                scriptRunId == null ? UUID.randomUUID() : scriptRunId,
                caller.tenant(),
                script.id(),
                prepared.agentId(),
                result.commandId(),
                caller.id(),
                at,
                result.exitCode(),
                ScriptRunStatuses.statusOf(result));
        try {
            unitOfWork.run(() -> {
                runs.record(run);
                String detail = AuditDetails.checked(ScriptRunDescription.describe(
                        run, script.kind(), result.outputIncomplete(), prepared.variables(), prepared.secretRefs()));
                audit.append(AuditEvent.of(
                        caller.tenant(), caller.id(), ACTION, AuditTargets.SCRIPT + script.id(), detail, at));
                return null;
            });
        } catch (RuntimeException rolledBack) {
            AuditGapSupport.record(
                    auditGaps,
                    LOG,
                    "action=" + ACTION + " runId=" + run.id() + " commandId=" + run.commandId() + " agentId="
                            + prepared.agentId() + " tenant=" + caller.tenant(),
                    rolledBack);
        }
    }

    /** The synchronous facts one background dispatch needs; the maps stay in memory, never in the row. */
    public record AsyncScriptRun(UUID scriptRunId, CommandRun commandRun) {}
}

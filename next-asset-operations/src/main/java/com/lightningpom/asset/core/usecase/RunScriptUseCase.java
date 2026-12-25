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

import com.lightningpom.asset.core.asset.AssetNotFoundException;
import com.lightningpom.asset.core.command.CommandRun;
import com.lightningpom.asset.core.command.CommandRunStore;
import com.lightningpom.asset.core.script.Script;
import com.lightningpom.asset.core.script.ScriptCommand;
import com.lightningpom.asset.core.script.ScriptRunStore;
import com.lightningpom.asset.core.script.ScriptSecretNotInjectableException;
import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetAuthType;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.command.CommandRunExecutor;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.command.CommandSpecFactory;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.AuditGapSupport;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandOutputSink;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.port.CommandTimedOutException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptNotFoundException;
import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.core.script.ScriptRunStatus;
import com.lightningpom.core.script.ScriptTemplate;
import com.lightningpom.core.script.ScriptTemplateException;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.core.usecase.ScriptRunOutcome;
import com.lightningpom.core.variable.TenantVariableResolver;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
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

    private final ScriptStore scripts;
    private final ScriptRunStore runs;
    private final AssetStore assets;
    private final AssetSecretCipher cipher;
    private final DispatchCommandUseCase dispatch;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;
    private final CommandRunStore commandRuns;
    private final CommandRunExecutor commandRunExecutor;
    private final TenantVariableResolver tenantVariables;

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
        this.tenantVariables = tenantVariables;
        this.scripts = scripts;
        this.runs = runs;
        this.assets = assets;
        this.cipher = cipher;
        this.dispatch = dispatch;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.auditGaps = auditGaps;
        this.commandRuns = commandRuns;
        this.commandRunExecutor = commandRunExecutor;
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
        Prepared prepared = prepare(caller, scriptId, agentId, variables, secretRefs, timeoutMillis, environment, null);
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
                statusOf(result));
        try {
            unitOfWork.run(() -> {
                runs.record(run);
                audit.append(AuditEvent.of(
                        caller.tenant(),
                        caller.id(),
                        ACTION,
                        AuditTargets.SCRIPT + script.id(),
                        describe(run, script.kind(), result.outputIncomplete(), variables, secretRefs),
                        now));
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
        return start(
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
        return start(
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
        UUID scriptRunId = UUID.randomUUID();
        CommandRun command = start(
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

    private CommandRun start(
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
        Prepared prepared =
                prepare(caller, scriptId, agentId, variables, secretRefs, timeoutMillis, environment, outputSink);
        Script script = prepared.script();
        CommandExecutionSpec spec = prepared.spec();
        CommandRun run = new CommandRun(
                UUID.randomUUID(),
                caller.tenant(),
                agentId,
                caller.id(),
                spec.commandId(),
                script.id(),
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

    /**
     * The gate, the script, the expanded argv and the dispatch, in the order both entry points need them.
     * Expansion stays synchronous on purpose: an unknown placeholder or a missing asset is a caller mistake
     * that must be answered before a run row exists, and decrypting a secret is not work to defer behind a 202.
     */
    private Prepared prepare(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Map<String, String> environment,
            CommandOutputSink outputSink) {
        RoleBasedAuthorizer.require(caller, Action.DISPATCH_COMMAND, caller.tenant());
        long timeout = timeout(timeoutMillis);
        Script script = scripts.find(caller.tenant(), scriptId)
                .orElseThrow(() -> new ScriptNotFoundException("no script " + scriptId + " for this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, Action.DISPATCH_COMMAND, ResourceType.SCRIPT, script.id(), script.createdBy());
        // Decode the template before any credential is opened: an invalid body costs no decryption.
        List<String> templateArgv = script.kind() == ScriptKind.ARGV ? ScriptCommand.decode(script.body()) : List.of();
        Map<String, String> plaintext = resolveSecrets(caller.tenant(), secretRefs);
        Map<String, String> values = valuesFor(caller.tenant(), variables, secretRefs, plaintext);
        List<String> argv;
        if (script.kind() == ScriptKind.ARGV) {
            argv = ScriptTemplate.renderArgv(templateArgv, values, Map.of());
        } else {
            argv = List.of("sh", "-c", ScriptTemplate.render(script.body(), values, Map.of()));
        }
        CommandExecutionSpec spec = CommandSpecFactory.buildScript(argv, environment, timeout);
        return new Prepared(caller, script, agentId, spec, variables, secretRefs, outputSink);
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
            finishRun(tenant, runId, runStatus(result), failureOf(result), result, Instant.now());
            recordScriptRun(prepared, result, Instant.now(), scriptRunId);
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

    private void recordScriptRun(Prepared prepared, CommandResult result, Instant at, UUID scriptRunId) {
        Script script = prepared.script();
        ScriptRun run = new ScriptRun(
                scriptRunId == null ? UUID.randomUUID() : scriptRunId,
                prepared.caller().tenant(),
                script.id(),
                prepared.agentId(),
                result.commandId(),
                prepared.caller().id(),
                at,
                result.exitCode(),
                statusOf(result));
        try {
            unitOfWork.run(() -> {
                runs.record(run);
                audit.append(AuditEvent.of(
                        prepared.caller().tenant(),
                        prepared.caller().id(),
                        ACTION,
                        AuditTargets.SCRIPT + script.id(),
                        describe(
                                run,
                                script.kind(),
                                result.outputIncomplete(),
                                prepared.variables(),
                                prepared.secretRefs()),
                        at));
                return null;
            });
        } catch (RuntimeException rolledBack) {
            AuditGapSupport.record(
                    auditGaps,
                    LOG,
                    "action=" + ACTION + " runId=" + run.id() + " commandId=" + run.commandId() + " agentId="
                            + prepared.agentId() + " tenant="
                            + prepared.caller().tenant(),
                    rolledBack);
        }
    }

    private static CommandRunStatus runStatus(CommandResult result) {
        if (result.timedOut()) {
            return CommandRunStatus.TIMED_OUT;
        }
        if (result.exitCode() == null) {
            return CommandRunStatus.ABORTED;
        }
        return result.exitCode() == 0 ? CommandRunStatus.SUCCEEDED : CommandRunStatus.FAILED;
    }

    private static String failureOf(CommandResult result) {
        if (result.timedOut() || result.exitCode() == null || result.exitCode() == 0) {
            return null;
        }
        return CommandRun.EXIT_CODE;
    }

    /** The synchronous facts one background dispatch needs; the maps stay in memory, never in the row. */
    public record AsyncScriptRun(UUID scriptRunId, CommandRun commandRun) {}

    private record Prepared(
            Principal caller,
            Script script,
            AgentId agentId,
            CommandExecutionSpec spec,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            CommandOutputSink outputSink) {}

    /**
     * The four answers the history filters by. A null exit code means the process did not exit; whether that
     * was a stop or a deadline is the timeout flag's call, not a second guess.
     */
    private static ScriptRunStatus statusOf(CommandResult result) {
        if (result.timedOut()) {
            return ScriptRunStatus.TIMED_OUT;
        }
        if (result.exitCode() == null) {
            return ScriptRunStatus.ABORTED;
        }
        return result.exitCode() == 0 ? ScriptRunStatus.COMPLETED : ScriptRunStatus.FAILED;
    }

    private static long timeout(Long requested) {
        if (requested == null) {
            return DEFAULT_TIMEOUT_MILLIS;
        }
        if (requested <= 0 || requested > MAX_TIMEOUT_MILLIS) {
            throw new IllegalArgumentException("timeoutMillis must be between 1 and " + MAX_TIMEOUT_MILLIS);
        }
        return requested;
    }

    /**
     * The one merge point. Precedence is fixed and visible here: the tenant's variables are the floor,
     * a run parameter replaces one by name, and a secret reference replaces both - the caller who named a value
     * for this run meant it. Two maps the caller supplied with one name are still refused, because that
     * ambiguity is the caller's mistake rather than a precedence question.
     */
    private Map<String, String> valuesFor(
            TenantId tenant,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Map<String, String> plaintext) {
        if (variables != null && secretRefs != null) {
            for (String name : variables.keySet()) {
                if (secretRefs.containsKey(name)) {
                    throw new ScriptTemplateException("'" + name + "' is supplied as both a variable and a"
                            + " secret reference; one placeholder cannot mean two values");
                }
            }
        }
        Map<String, String> values = new LinkedHashMap<>(tenantVariables.values(tenant));
        if (variables != null) {
            values.putAll(variables);
        }
        values.putAll(plaintext);
        return values;
    }

    /** Decrypts one password per reference; a missing or key-only asset is refused before anything is sent. */
    private Map<String, String> resolveSecrets(TenantId tenant, Map<String, String> secretRefs) {
        if (secretRefs == null || secretRefs.isEmpty()) {
            return Map.of();
        }
        Map<String, String> plaintext = new LinkedHashMap<>();
        secretRefs.forEach((placeholder, assetId) -> {
            UUID id;
            try {
                id = UUID.fromString(assetId);
            } catch (IllegalArgumentException | NullPointerException _) {
                throw new IllegalArgumentException("secretRefs." + placeholder + " is not an asset id");
            }
            Asset asset = assets.find(tenant, id).orElseThrow(AssetNotFoundException::new);
            if (asset.authType() != AssetAuthType.PASSWORD) {
                throw new ScriptSecretNotInjectableException("asset '" + asset.name() + "' stores a private key;"
                        + " a script secret must point at a password credential");
            }
            AssetCredentials credentials = cipher.open(asset.secret());
            plaintext.put(placeholder, credentials.password());
        });
        return plaintext;
    }

    private static String describe(
            ScriptRun run,
            ScriptKind kind,
            boolean outputIncomplete,
            Map<String, String> variables,
            Map<String, String> secretRefs) {
        int variableCount = variables == null ? 0 : variables.size();
        int secretCount = secretRefs == null ? 0 : secretRefs.size();
        return AuditDetails.of(
                "runId",
                run.id(),
                "agentId",
                run.agentId(),
                "commandId",
                run.commandId(),
                "kind",
                kind,
                "status",
                run.status(),
                "exit",
                run.exitCode(),
                "outputIncomplete",
                outputIncomplete,
                "variables",
                variableCount,
                "secrets",
                secretCount);
    }
}

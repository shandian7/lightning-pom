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
package com.lightningpom.asset.controlplane.application;

import com.lightningpom.asset.core.command.CommandBatch;
import com.lightningpom.asset.core.command.CommandBatchNotFoundException;
import com.lightningpom.asset.core.command.CommandBatchStore;
import com.lightningpom.asset.core.command.CommandBatchTarget;
import com.lightningpom.asset.core.command.CommandBatchTargetView;
import com.lightningpom.asset.core.command.CommandBatchVariables;
import com.lightningpom.asset.core.command.CommandBatchView;
import com.lightningpom.asset.core.command.CommandRun;
import com.lightningpom.asset.core.command.CommandRunStore;
import com.lightningpom.asset.core.script.Script;
import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.asset.core.usecase.RunScriptUseCase;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptNotFoundException;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.usecase.AbortCommandUseCase;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * One script template fanned out to a bounded set of machines. The service is the thin orchestration layer:
 * authorization, the audit summary and the unit-of-work boundary. The batch model, its limits and its status
 * derivation live in {@code next-core}; the rows live behind {@link CommandBatchStore}. Every target still uses
 * the existing script run row and command channel, so there is no second execution model.
 */
public final class CommandBatchService {

    public static final String ACTION = "command.batch.dispatch";
    public static final String CANCEL_ACTION = "command.batch.cancel";
    private static final String CANCEL_REASON = "batch cancelled";

    private final CommandBatchStore batches;
    private final ScriptStore scripts;
    private final AgentStore agents;
    private final CommandRunStore runs;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AbortCommandUseCase abortCommand;

    public CommandBatchService(
            CommandBatchStore batches,
            ScriptStore scripts,
            AgentStore agents,
            RunScriptUseCase runScript,
            CommandRunStore runs,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AbortCommandUseCase abortCommand) {
        this.batches = batches;
        this.scripts = scripts;
        this.agents = agents;
        this.runs = runs;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.abortCommand = abortCommand;
    }

    /** A batch with no variables, kept for callers written before variables existed. */
    public CommandBatchView create(
            Principal caller,
            UUID scriptId,
            List<String> agentIds,
            Long timeoutMillis,
            Integer concurrency,
            Instant now) {
        return create(caller, scriptId, agentIds, timeoutMillis, concurrency, null, null, now);
    }

    /**
     * Records one batch. The variables and secret references are validated here, before a row exists, and stored
     * on the batch because the dispatcher runs later and may run on another instance. Values are never put in
     * the audit detail: the chain records how many, not what.
     */
    public CommandBatchView create(
            Principal caller,
            UUID scriptId,
            List<String> agentIds,
            Long timeoutMillis,
            Integer concurrency,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Instant now) {
        Validated validated = validate(scriptId, agentIds, concurrency, timeoutMillis, variables, secretRefs);
        int parallel = validated.parallel();
        long timeout = validated.timeout();
        Map<String, String> batchVariables = validated.variables();
        Map<String, String> batchSecrets = validated.secrets();

        List<AgentId> targets = agentIds.stream().distinct().map(AgentId::parse).toList();
        RoleBasedAuthorizer.require(caller, Action.DISPATCH_COMMAND, caller.tenant());
        Script script = scripts.find(caller.tenant(), scriptId)
                .orElseThrow(() -> new ScriptNotFoundException("no script " + scriptId + " for this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, Action.DISPATCH_COMMAND, ResourceType.SCRIPT, script.id(), script.createdBy());
        requireDispatchableAgents(caller, targets);

        UUID batchId = UUID.randomUUID();
        unitOfWork.run(() -> {
            // Sweep on dispatch over the same window the command run rows use, so a batch never outlives the
            // runs its targets point at - a swept run_id would otherwise read back as LOST forever.
            Instant cutoff = now.minus(Duration.ofDays(CommandRunStore.RETENTION_DAYS));
            batches.sweep(caller.tenant(), cutoff);
            CommandBatch batch = CommandBatch.unleased(
                    batchId,
                    caller.tenant(),
                    script.id(),
                    caller.id(),
                    targets.size(),
                    parallel,
                    timeout,
                    now,
                    batchVariables,
                    batchSecrets);
            List<CommandBatchTarget> rows = targets.stream()
                    .map(target -> CommandBatchTarget.pending(batchId, target, now))
                    .toList();
            batches.create(batch, rows);
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    ACTION,
                    AuditTargets.COMMAND_BATCH + batchId,
                    AuditDetails.of(
                            "count",
                            Integer.toString(targets.size()),
                            "name",
                            script.id().toString(),
                            "code",
                            Integer.toString(parallel),
                            "variables",
                            Integer.toString(batchVariables.size()),
                            "secrets",
                            Integer.toString(batchSecrets.size())),
                    now));
            return null;
        });

        // The rows are the queue; CommandBatchDispatcher fills the free slots under a DB lease.
        return view(caller, batchId);
    }

    /** Request-level limits and stored variables, validated before any row exists. */
    private static Validated validate(
            UUID scriptId,
            List<String> agentIds,
            Integer concurrency,
            Long timeoutMillis,
            Map<String, String> variables,
            Map<String, String> secretRefs) {
        if (scriptId == null) {
            throw new IllegalArgumentException("scriptId is required");
        }
        requireTargets(agentIds);
        Limits limits = limits(concurrency, timeoutMillis);
        CommandBatchVariables.validate(variables, secretRefs);
        return new Validated(
                limits.parallel(),
                limits.timeout(),
                variables == null ? Map.of() : variables,
                secretRefs == null ? Map.of() : secretRefs);
    }

    private static void requireTargets(List<String> agentIds) {
        if (agentIds == null || agentIds.isEmpty() || agentIds.size() > CommandBatch.MAX_TARGETS) {
            throw new IllegalArgumentException("agentIds must contain 1 to " + CommandBatch.MAX_TARGETS + " machines");
        }
    }

    private static Limits limits(Integer concurrency, Long timeoutMillis) {
        int parallel = concurrency == null ? CommandBatch.DEFAULT_CONCURRENCY : concurrency;
        if (parallel < 1 || parallel > CommandBatch.MAX_CONCURRENCY) {
            throw new IllegalArgumentException("concurrency must be between 1 and " + CommandBatch.MAX_CONCURRENCY);
        }
        long timeout = timeoutMillis == null ? RunScriptUseCase.DEFAULT_TIMEOUT_MILLIS : timeoutMillis;
        if (timeout < 1 || timeout > CommandBatch.MAX_TIMEOUT_MILLIS) {
            throw new IllegalArgumentException(
                    "timeoutMillis must be between 1 and " + CommandBatch.MAX_TIMEOUT_MILLIS);
        }
        return new Limits(parallel, timeout);
    }

    private void requireDispatchableAgents(Principal caller, List<AgentId> targets) {
        for (AgentId target : targets) {
            RoleBasedAuthorizer.requireRow(
                    caller, Action.DISPATCH_COMMAND, ResourceType.AGENT, caller.tenant(), target.value(), null);
            AgentRecord agent = agents.findById(caller.tenant(), target)
                    .orElseThrow(() -> new IllegalArgumentException("no agent " + target.value()));
            if (agent.isRevoked() || agent.kind() != SubjectKind.AGENT) {
                throw new IllegalArgumentException("agent " + target.value() + " is not a dispatchable machine");
            }
        }
    }

    private record Validated(int parallel, long timeout, Map<String, String> variables, Map<String, String> secrets) {}

    private record Limits(int parallel, long timeout) {}

    public PageResult<CommandBatchView> list(Principal caller, PageRequest request) {
        // A batch is a dispatch of a script, so its row scope is the SCRIPT resource - one of the two scopes
        // DISPATCH_COMMAND carries. The scope is pushed into the page query, not filtered after the fact.
        ResolvedScope scope =
                RoleBasedAuthorizer.requireRows(caller, Action.DISPATCH_COMMAND, ResourceType.SCRIPT, caller.tenant());
        // One unit of work binds the connection for the whole read: the page, its targets and their runs are
        // assembled in a fixed number of queries rather than a point query per target row.
        return unitOfWork.run(() -> {
            PageResult<CommandBatch> page = batches.page(caller.tenant(), scope, caller.id(), request);
            List<UUID> batchIds = page.records().stream().map(CommandBatch::id).toList();
            List<CommandBatchTarget> allTargets = batches.targetsFor(batchIds);
            Map<UUID, CommandRun> runIndex = runIndex(caller.tenant(), allTargets);
            Map<UUID, List<CommandBatchTarget>> byBatch =
                    allTargets.stream().collect(Collectors.groupingBy(CommandBatchTarget::batchId));
            return page.map(batch -> assemble(batch, byBatch.getOrDefault(batch.id(), List.of()), runIndex));
        });
    }

    public CommandBatchView view(Principal caller, UUID batchId) {
        RoleBasedAuthorizer.require(caller, Action.DISPATCH_COMMAND, caller.tenant());
        return unitOfWork.run(() -> {
            CommandBatch batch = batches.find(caller.tenant(), batchId)
                    .orElseThrow(() -> new CommandBatchNotFoundException("no batch " + batchId + " for this tenant"));
            requireScriptScope(caller, batch);
            List<CommandBatchTarget> targets = batches.targets(batchId);
            return assemble(batch, targets, runIndex(caller.tenant(), targets));
        });
    }

    private static void requireScriptScope(Principal caller, CommandBatch batch) {
        RoleBasedAuthorizer.requireRow(
                caller, Action.DISPATCH_COMMAND, ResourceType.SCRIPT, caller.tenant(), batch.scriptId(), null);
    }

    /**
     * Stops what is still stoppable: targets that never left QUEUED read as CANCELLED, and every target whose
     * run is not terminal is handed to the existing abort use case. A target the abort refuses is left with its
     * reason in {@code error}; a finished target is left exactly as it finished.
     *
     * <p>Repeated cancels are idempotent - the flag flips once, so the chain sees one {@code command.batch.cancel}
     * and the read-back is the same view.
     */
    public CommandBatchView cancel(Principal caller, UUID batchId, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.DISPATCH_COMMAND, caller.tenant());
        boolean flipped = unitOfWork.run(() -> {
            CommandBatch batch = batches.find(caller.tenant(), batchId).orElse(null);
            if (batch == null) {
                return false;
            }
            requireScriptScope(caller, batch);
            if (!batches.requestCancel(caller.tenant(), batchId)) {
                return false;
            }
            List<CommandBatchTarget> targets = batches.targets(batchId);
            int undispatched = (int) targets.stream()
                    .filter(target -> target.runId() == null && target.error() == null)
                    .count();
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    CANCEL_ACTION,
                    AuditTargets.COMMAND_BATCH + batchId,
                    AuditDetails.of("count", Integer.toString(targets.size()), "code", Integer.toString(undispatched)),
                    now));
            return true;
        });
        if (!flipped) {
            return view(caller, batchId);
        }
        cancelRunningTargets(caller, batchId, now);
        return view(caller, batchId);
    }

    private void cancelRunningTargets(Principal caller, UUID batchId, Instant now) {
        List<CommandBatchTarget> targets = batches.targets(batchId);
        Map<UUID, CommandRun> runIndex = runIndex(caller.tenant(), targets);
        for (CommandBatchTarget target : targets) {
            if (target.error() != null || target.runId() == null) {
                continue;
            }
            CommandRun run = runIndex.get(target.runId());
            if (run == null || run.status().isTerminal()) {
                continue;
            }
            try {
                abortCommand.abort(
                        caller, caller.tenant(), target.agent(), target.runId().toString(), CANCEL_REASON, now);
            } catch (RuntimeException refused) {
                batches.failTarget(batchId, target.agent(), refused.getMessage());
            }
        }
    }

    private Map<UUID, CommandRun> runIndex(TenantId tenant, List<CommandBatchTarget> targets) {
        List<UUID> runIds = targets.stream()
                .map(CommandBatchTarget::runId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        return runs.findMany(tenant, runIds).stream()
                .collect(Collectors.toMap(CommandRun::id, run -> run, (left, right) -> right));
    }

    private static CommandBatchView assemble(
            CommandBatch batch, List<CommandBatchTarget> targets, Map<UUID, CommandRun> runIndex) {
        List<CommandBatchTargetView> views = targets.stream()
                .map(target -> CommandBatchTargetView.of(
                        target, target.runId() == null ? null : runIndex.get(target.runId()), batch.cancelRequested()))
                .toList();
        return CommandBatchView.of(batch, views);
    }
}

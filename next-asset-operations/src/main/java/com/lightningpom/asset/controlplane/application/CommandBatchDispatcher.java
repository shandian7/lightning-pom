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
import com.lightningpom.asset.core.command.CommandBatchStaleRun;
import com.lightningpom.asset.core.command.CommandBatchStore;
import com.lightningpom.asset.core.command.CommandRun;
import com.lightningpom.asset.core.command.CommandRunStore;
import com.lightningpom.asset.core.script.Script;
import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.asset.core.usecase.RunScriptUseCase;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * The bounded dispatcher behind a batch. A batch row is the queue: every scan claims an unleased batch, counts
 * the non-terminal runs already dispatched, and fills only the free slots up to its concurrency. The lease is a
 * database row, so a second control-plane instance cannot dispatch the same batch and a crashed instance is
 * taken over when the lease expires.
 *
 * <p>Each dispatch links the target to its run inside the run row's own transaction (the in-transaction hook on
 * {@link RunScriptUseCase#start}), so a crash between creating the run and linking the target cannot orphan a
 * run or dispatch a target twice. A run whose executor died before it could start stays QUEUED; the stale sweep
 * closes those as failed rather than let them hold a slot forever — QUEUED means the command never ran, so the
 * failure is accurate, not a guess.
 */
public final class CommandBatchDispatcher {

    static final Duration LEASE = Duration.ofMinutes(1);
    static final int SCAN_LIMIT = 16;
    static final long DEFAULT_STALE_QUEUED_MILLIS = 60_000L;
    private static final String STALE_REASON = "dispatch lost before it started";
    private static final System.Logger LOG = System.getLogger(CommandBatchDispatcher.class.getName());

    private final CommandBatchStore batches;
    private final ScriptStore scripts;
    private final RunScriptUseCase runScript;
    private final CommandRunStore runs;
    private final PermissionResolver permissions;
    private final com.lightningpom.asset.client.UserDirectory users;
    private final String owner;
    private final long staleQueuedMillis;
    private final Clock clock;
    private final ControlPlaneMetrics metrics;

    public CommandBatchDispatcher(
            CommandBatchStore batches,
            ScriptStore scripts,
            RunScriptUseCase runScript,
            CommandRunStore runs,
            PermissionResolver permissions,
            com.lightningpom.asset.client.UserDirectory users,
            Clock clock) {
        this(
                batches,
                scripts,
                runScript,
                runs,
                permissions,
                users,
                UUID.randomUUID().toString(),
                clock);
    }

    CommandBatchDispatcher(
            CommandBatchStore batches,
            ScriptStore scripts,
            RunScriptUseCase runScript,
            CommandRunStore runs,
            PermissionResolver permissions,
            com.lightningpom.asset.client.UserDirectory users,
            String owner,
            Clock clock) {
        this(batches, scripts, runScript, runs, permissions, users, owner, DEFAULT_STALE_QUEUED_MILLIS, clock);
    }

    CommandBatchDispatcher(
            CommandBatchStore batches,
            ScriptStore scripts,
            RunScriptUseCase runScript,
            CommandRunStore runs,
            PermissionResolver permissions,
            com.lightningpom.asset.client.UserDirectory users,
            String owner,
            long staleQueuedMillis,
            Clock clock) {
        this(
                batches,
                scripts,
                runScript,
                runs,
                permissions,
                users,
                owner,
                staleQueuedMillis,
                clock,
                ControlPlaneMetrics.unrecorded());
    }

    CommandBatchDispatcher(
            CommandBatchStore batches,
            ScriptStore scripts,
            RunScriptUseCase runScript,
            CommandRunStore runs,
            PermissionResolver permissions,
            com.lightningpom.asset.client.UserDirectory users,
            String owner,
            long staleQueuedMillis,
            Clock clock,
            ControlPlaneMetrics metrics) {
        this.batches = batches;
        this.scripts = scripts;
        this.runScript = runScript;
        this.runs = runs;
        this.permissions = permissions;
        this.users = users;
        this.owner = owner;
        this.staleQueuedMillis = staleQueuedMillis;
        this.clock = clock;
        this.metrics = metrics;
    }

    /** The production shape: a scheduled pass reports the failures it swallows to the shared counter. */
    public CommandBatchDispatcher(
            CommandBatchStore batches,
            ScriptStore scripts,
            RunScriptUseCase runScript,
            CommandRunStore runs,
            PermissionResolver permissions,
            com.lightningpom.asset.client.UserDirectory users,
            Clock clock,
            ControlPlaneMetrics metrics) {
        this(
                batches,
                scripts,
                runScript,
                runs,
                permissions,
                users,
                UUID.randomUUID().toString(),
                DEFAULT_STALE_QUEUED_MILLIS,
                clock,
                metrics);
    }

    @Scheduled(fixedDelayString = "${lightningpom.command-batch.scan-millis:5000}")
    public void scan() {
        PermissionContext.legacyEntry("scheduler.commandBatchDispatcher.scan", this::scanBody);
    }

    private void scanBody() {
        tick(clock.instant());
    }

    /** One testable pass: close stale queued runs, claim up to {@link #SCAN_LIMIT} batches and fill their slots. */
    public void tick(Instant now) {
        reconcileStaleQueued(now);
        List<CommandBatch> due = batches.claimDue(now, SCAN_LIMIT);
        for (CommandBatch batch : due) {
            Instant until = now.plus(LEASE);
            if (!batches.claim(batch.id(), owner, until)) {
                continue;
            }
            dispatch(
                    batch,
                    now,
                    () -> batches.renewLease(batch.id(), owner, clock.instant().plus(LEASE)));
            batches.renewLease(batch.id(), owner, until);
        }
    }

    private void reconcileStaleQueued(Instant now) {
        Instant cutoff = now.minusMillis(staleQueuedMillis);
        for (CommandBatchStaleRun stale : batches.staleQueued(cutoff)) {
            runs.finish(
                    stale.tenant(),
                    stale.runId(),
                    CommandRunStatus.FAILED,
                    CommandRun.ERROR,
                    null,
                    null,
                    0,
                    null,
                    0,
                    false,
                    false,
                    now);
            batches.failTarget(stale.batchId(), stale.agent(), STALE_REASON);
        }
    }

    private void dispatch(CommandBatch batch, Instant now, Runnable heartbeat) {
        int active = batches.activeCount(batch.id());
        int slots = batch.concurrency() - active;
        if (slots <= 0) {
            return;
        }
        List<AgentId> pending = batches.pendingTargets(batch.id(), slots);
        if (pending.isEmpty()) {
            return;
        }
        Optional<Script> script = scripts.find(batch.tenant(), batch.scriptId());
        if (script.isEmpty()) {
            failAll(batch, pending, "script is gone");
            return;
        }
        PermissionSnapshot snapshot;
        Set<Role> roles;
        UUID initiator;
        try {
            initiator = UUID.fromString(batch.requestedBy());
            snapshot = permissions.resolve(batch.tenant(), batch.requestedBy());
            roles = users.rolesOf(initiator, batch.tenant());
        } catch (RuntimeException failure) {
            metrics.schedulerFailed(failure.getClass().getSimpleName());
            LOG.log(
                    System.Logger.Level.WARNING,
                    "command batch initiator could not be resolved batch=" + batch.id() + " tenant=" + batch.tenant(),
                    failure);
            failAll(batch, pending, "initiator cannot be resolved");
            return;
        }
        if (snapshot == null || !snapshot.allows(Action.DISPATCH_COMMAND) || roles.isEmpty()) {
            failAll(batch, pending, "initiator no longer holds DISPATCH_COMMAND");
            return;
        }
        Principal principal = new Principal(batch.requestedBy(), batch.tenant(), roles);
        for (AgentId agent : pending) {
            try {
                PermissionContext.runWith(snapshot, () -> {
                    RoleBasedAuthorizer.requireRow(
                            principal,
                            Action.DISPATCH_COMMAND,
                            ResourceType.AGENT,
                            batch.tenant(),
                            agent.value(),
                            null);
                    runScript.start(
                            principal,
                            batch.scriptId(),
                            agent,
                            batch.variables(),
                            batch.secretRefs(),
                            batch.timeoutMillis(),
                            clock.instant(),
                            run -> batches.linkTarget(batch.id(), agent, run.id()));
                });
            } catch (RuntimeException refused) {
                LOG.log(
                        System.Logger.Level.WARNING,
                        "command batch target refused batch=" + batch.id() + " agent=" + agent + ": "
                                + refused.getMessage(),
                        refused);
                batches.failTarget(batch.id(), agent, refused.getMessage());
            }
            // Dispatching the next target can take long enough that a fixed one-minute lease expires while
            // this batch is still being filled. Without the heartbeat a second instance would claim the batch
            // and dispatch a target this instance has not linked yet.
            heartbeat.run();
        }
    }

    private void failAll(CommandBatch batch, List<AgentId> pending, String message) {
        LOG.log(
                System.Logger.Level.WARNING,
                "command batch " + batch.id() + " failed " + pending.size() + " target(s): " + message);
        for (AgentId agent : pending) {
            batches.failTarget(batch.id(), agent, message);
        }
    }
}

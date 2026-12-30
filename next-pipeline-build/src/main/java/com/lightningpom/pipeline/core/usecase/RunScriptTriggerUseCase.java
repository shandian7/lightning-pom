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
package com.lightningpom.pipeline.core.usecase;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.AuditGapSupport;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptTrigger;
import com.lightningpom.core.script.ScriptTriggerForbiddenException;
import com.lightningpom.core.script.ScriptTriggerRejectedException;
import com.lightningpom.core.script.ScriptTriggerStore;
import com.lightningpom.core.script.ScriptTriggerThrottledException;
import com.lightningpom.core.script.ScriptTriggerTokens;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.pipeline.client.CommandRun;
import com.lightningpom.pipeline.client.RunScriptUseCase;
import com.lightningpom.pipeline.client.ScriptStore;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Runs a stored script through a public trigger.
 *
 * <p>There is no Principal on this door. The token resolves to one row, and the row names the account that
 * created it; that account's <em>current</em> permissions are reloaded here, never the ones it held when the
 * trigger was minted. A token therefore cannot outlive its creator's right to dispatch: revoking the person -
 * or narrowing their role - closes every door they opened, without anyone having to remember the doors.
 *
 * <p>The order is deliberate. State checks come first (unknown, revoked, expired), then the owner's live
 * permissions, then the claim. The claim is the rate limit and the last liveness check in one conditional
 * update, so two instances of the control plane cannot spend the same window. A refusal after the claim has
 * already moved {@code last_used_at} costs the caller one interval; that is the conservative direction - a
 * failed attempt that did not count would let a caller hammer a broken script through a public door.
 *
 * <p>The audit line is {@code script.trigger} with {@code script-trigger:<id>} as the actor. The run's own
 * {@code script.run} event still names the creator, because that is who the platform acted as. Neither line
 * carries the token or a variable value: the detail holds ids and the one-word outcome.
 */
public final class RunScriptTriggerUseCase {

    public static final String ACTION = "script.trigger";

    /** The actor spelling a chain reader filters by; the row id follows it. */
    public static final String ACTOR_PREFIX = "script-trigger:";

    private static final System.Logger LOG = System.getLogger(RunScriptTriggerUseCase.class.getName());

    /**
     * The unit of work for the shapes that predate the transaction boundary: the append runs in the
     * caller's thread, with no transaction around it. The wired shape passes a real one, and that is the
     * shape the chain's integrity rests on - this fallback only keeps the older constructors usable.
     */
    private static final UnitOfWork NO_TRANSACTION = UnitOfWork.direct();

    private final ScriptTriggerStore triggers;
    private final ScriptStore scripts;
    private final PermissionResolver permissions;
    private final UserStore users;
    private final TenantStore tenants;
    private final RunScriptUseCase runs;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;

    public RunScriptTriggerUseCase(
            ScriptTriggerStore triggers,
            ScriptStore scripts,
            PermissionResolver permissions,
            UserStore users,
            TenantStore tenants,
            RunScriptUseCase runs,
            AuditRecorder audit) {
        this(triggers, scripts, permissions, users, tenants, runs, audit, NO_TRANSACTION, new AuditGapCounter());
    }

    public RunScriptTriggerUseCase(
            ScriptTriggerStore triggers,
            ScriptStore scripts,
            PermissionResolver permissions,
            UserStore users,
            TenantStore tenants,
            RunScriptUseCase runs,
            AuditRecorder audit,
            AuditGapCounter auditGaps) {
        this(triggers, scripts, permissions, users, tenants, runs, audit, NO_TRANSACTION, auditGaps);
    }

    /**
     * The wired shape: the audit line travels inside a transaction, so the chain's sequence number and its
     * head hash move together or not at all.
     */
    public RunScriptTriggerUseCase(
            ScriptTriggerStore triggers,
            ScriptStore scripts,
            PermissionResolver permissions,
            UserStore users,
            TenantStore tenants,
            RunScriptUseCase runs,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        this.triggers = triggers;
        this.scripts = scripts;
        this.permissions = permissions;
        this.users = users;
        this.tenants = tenants;
        this.runs = runs;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.auditGaps = auditGaps;
    }

    public TriggeredRun run(String token, Instant now) {
        String digest = digestOf(token);
        ScriptTrigger trigger = requireUsableTrigger(digest, now);
        AuthorizedOwner owner = authorizeOwner(trigger);
        requireClaimed(digest, trigger, now);
        // The synchronous half of a run - the row-scope check on the script and the command row - reads the
        // request-scoped snapshot. This door has no request, so it binds the owner's for exactly that half;
        // the scoped binding cannot leak onto the pooled request thread.
        CommandRun run = PermissionContext.callWith(
                owner.snapshot(),
                () -> runs.start(
                        owner.owner(),
                        trigger.scriptId(),
                        trigger.agentId(),
                        trigger.variables(),
                        Map.of(),
                        null,
                        now));
        record(trigger, run, now);
        return new TriggeredRun(trigger.scriptId(), trigger.agentId(), run.id());
    }

    /** State checks in order (unknown, revoked, expired, tenant suspended, script gone) before any claim. */
    private ScriptTrigger requireUsableTrigger(String digest, Instant now) {
        ScriptTrigger trigger = triggers.findByTokenHash(digest).orElse(null);
        if (trigger == null) {
            LOG.log(System.Logger.Level.WARNING, "SCRIPT_TRIGGER_REJECTED reason=unknown");
            throw rejected();
        }
        if (trigger.revoked()) {
            LOG.log(System.Logger.Level.WARNING, "SCRIPT_TRIGGER_REJECTED reason=revoked triggerId=" + trigger.id());
            throw rejected();
        }
        if (trigger.expiredAt(now)) {
            LOG.log(System.Logger.Level.WARNING, "SCRIPT_TRIGGER_REJECTED reason=expired triggerId=" + trigger.id());
            throw rejected();
        }
        if (tenants.statusOf(trigger.tenant()) == TenantStatus.SUSPENDED) {
            LOG.log(System.Logger.Level.WARNING, "SCRIPT_TRIGGER_REJECTED reason=suspended triggerId=" + trigger.id());
            throw new ScriptTriggerForbiddenException("this tenant is suspended");
        }
        // The script is checked before the rate-limit claim: a trigger left behind by a deleted script (or a
        // row a future path wrote without revoking) must not spend the window of an occurrence that cannot
        // run. DeleteScriptUseCase revokes triggers in the same transaction, so this is the second lock.
        if (scripts.find(trigger.tenant(), trigger.scriptId()).isEmpty()) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "SCRIPT_TRIGGER_REJECTED reason=script-gone triggerId=" + trigger.id());
            throw rejected();
        }
        return trigger;
    }

    /**
     * Reloads the creator's live permissions and roles; a token cannot outlive its creator's right to
     * dispatch. Carries the resolved snapshot for the run's synchronous half.
     */
    private AuthorizedOwner authorizeOwner(ScriptTrigger trigger) {
        PermissionSnapshot snapshot = permissions.resolve(trigger.tenant(), trigger.createdBy());
        Set<Role> roles;
        try {
            roles = users.rolesOf(UUID.fromString(trigger.createdBy()), trigger.tenant());
        } catch (RuntimeException unresolvable) {
            roles = Set.of();
        }
        if (snapshot == null || !snapshot.allows(Action.DISPATCH_COMMAND) || roles.isEmpty()) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "SCRIPT_TRIGGER_REJECTED reason=owner-cannot-dispatch triggerId=" + trigger.id());
            throw new ScriptTriggerForbiddenException();
        }
        return new AuthorizedOwner(snapshot, new Principal(trigger.createdBy(), trigger.tenant(), roles));
    }

    /** The claim is the rate limit and the last liveness check; a refusal still costs one interval. */
    private void requireClaimed(String digest, ScriptTrigger trigger, Instant now) {
        if (!triggers.claim(digest, now)) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "SCRIPT_TRIGGER_REJECTED reason=min-interval triggerId=" + trigger.id() + " minIntervalSeconds="
                            + trigger.minIntervalSeconds());
            throw new ScriptTriggerThrottledException(trigger.minIntervalSeconds());
        }
    }

    private void record(ScriptTrigger trigger, CommandRun run, Instant at) {
        try {
            // Inside the boundary: the recorder spends a sequence number and writes the head hash in the
            // same commit, so a rolled-back line leaves neither behind and the chain cannot break on a
            // failure that never happened to any reader.
            unitOfWork.run(() -> audit.append(AuditEvent.of(
                    trigger.tenant(),
                    ACTOR_PREFIX + trigger.id(),
                    ACTION,
                    AuditTargets.SCRIPT + trigger.scriptId(),
                    AuditDetails.of(
                            "scriptId",
                            trigger.scriptId(),
                            "triggerId",
                            trigger.id(),
                            "agentId",
                            trigger.agentId(),
                            "runId",
                            run.id(),
                            "result",
                            "ACCEPTED"),
                    at)));
        } catch (RuntimeException rolledBack) {
            AuditGapSupport.record(
                    auditGaps,
                    LOG,
                    "action=" + ACTION + " triggerId=" + trigger.id() + " runId=" + run.id() + " tenant="
                            + trigger.tenant(),
                    rolledBack);
        }
    }

    private static String digestOf(String token) {
        if (token == null || token.isBlank()) {
            LOG.log(System.Logger.Level.WARNING, "SCRIPT_TRIGGER_REJECTED reason=missing-token");
            throw rejected();
        }
        try {
            return ScriptTriggerTokens.digest(token);
        } catch (IllegalArgumentException _) {
            LOG.log(System.Logger.Level.WARNING, "SCRIPT_TRIGGER_REJECTED reason=malformed-token");
            throw rejected();
        }
    }

    private static ScriptTriggerRejectedException rejected() {
        return new ScriptTriggerRejectedException("the trigger token was not accepted");
    }

    /** What the public route answers with: the script, the machine, and the run to poll. */
    public record TriggeredRun(UUID scriptId, AgentId agentId, UUID runId) {}

    /** The reloaded permissions bound for one run plus the owner they authorize. */
    private record AuthorizedOwner(PermissionSnapshot snapshot, Principal owner) {}
}

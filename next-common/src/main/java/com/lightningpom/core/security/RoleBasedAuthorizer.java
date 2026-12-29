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
package com.lightningpom.core.security;

import com.lightningpom.core.TenantId;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Default deny. An action with no entry here is refused rather than allowed, so forgetting to grant
 * something produces an error, not a hole.
 *
 * <p>This is the deliberate replacement for LightningPom's shape, where authorization was an annotation on
 * individual controller methods: whole packages of entry points carried none, and a new entry point
 * was unauthorized by default in the permissive sense.
 */
public final class RoleBasedAuthorizer {

    private static final Map<Action, Set<Role>> GRANTS = new EnumMap<>(Action.class);

    static {
        GRANTS.put(Action.CREATE_ENROLLMENT_CODE, Set.of(Role.OWNER));
        GRANTS.put(Action.REVOKE_AGENT, Set.of(Role.OWNER));
        // Stopping a command is a write to a customer machine's state, same company as starting one:
        // whoever may run it may stop it, and never the observer role.
        GRANTS.put(Action.ABORT_COMMAND, Set.of(Role.OWNER, Role.OPERATOR));
        GRANTS.put(Action.DISPATCH_COMMAND, Set.of(Role.OWNER, Role.OPERATOR));
        // Choosing the environment is the same company as running the command: whoever may dispatch may
        // shape what the child process sees, and the agent's own hard-forbidden list is what keeps that
        // from becoming "run my own loader". A deployment that wants the two separated can remove this
        // grant from the operator role without touching the command channel.
        GRANTS.put(Action.COMMAND_ENVIRONMENT, Set.of(Role.OWNER, Role.OPERATOR));
        // Both directions of a file transfer sit with DISPATCH_COMMAND rather than with the reads: the
        // observer role is defined as "reads agents and audit records", and moving a customer's bytes
        // across the boundary in either direction is not reading the platform's own records.
        GRANTS.put(Action.PUSH_FILE, Set.of(Role.OWNER, Role.OPERATOR));
        GRANTS.put(Action.PULL_FILE, Set.of(Role.OWNER, Role.OPERATOR));
        // Listing transfers is a read of the platform's own operational state, and it reveals a digest of
        // the path rather than the path. An observer already reads the audit records that carry the readable
        // route, so granting the list here opens nothing that READ_AUDIT does not.
        // Cancelling is a write to a customer machine's state even though it moves no bytes: it deletes a
        // partial and stops a transfer. Same company as the transfers themselves, and never the observer role.
        GRANTS.put(Action.CANCEL_TRANSFER, Set.of(Role.OWNER, Role.OPERATOR));
        GRANTS.put(Action.READ_TRANSFERS, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER));
        // Reading what a machine says it is running sits with reading its transfers, and for the same
        // reason: it is the list an operator needs before deciding to stop something. It carries ids and
        // timestamps only, never argv, which is what lets a monitoring account see it at all.
        GRANTS.put(Action.READ_COMMANDS, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER));
        GRANTS.put(Action.READ_AUDIT, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER));
        GRANTS.put(Action.READ_AGENTS, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER));
        // Labels are inventory metadata: operators tag machines daily, and an observer only reads them.
        GRANTS.put(Action.MANAGE_AGENT_LABELS, Set.of(Role.OWNER, Role.OPERATOR));
        // What a machine runs is the machine's own state, not the platform's record of it. Container names,
        // images and ports describe a customer's workload, so this sits with reading files and opening a
        // terminal rather than with the observer role.
        GRANTS.put(Action.READ_DOCKER, Set.of(Role.OWNER, Role.OPERATOR));
        // Starting, stopping or removing a container changes a customer's workload, so it sits with
        // dispatch and the terminal rather than with the reads - including the read of the same containers.
        GRANTS.put(Action.MANAGE_DOCKER, Set.of(Role.OWNER, Role.OPERATOR));
        GRANTS.put(Action.MANAGE_DOCKER_REGISTRY, Set.of(Role.OWNER));
        // Re-imaging or removing one Swarm service changes a customer's workload the same way moving a
        // container does, so it sits with MANAGE_DOCKER. The cluster's own lifecycle is a later, owner-only
        // action - changing a service is not the same power as dissolving the cluster that runs it.
        GRANTS.put(Action.MANAGE_DOCKER_SWARM_SERVICE, Set.of(Role.OWNER, Role.OPERATOR));
        // The cluster's lifecycle is owner-only: leaving, joining, or removing a node changes who the fleet
        // is, not what one workload runs, so it does not share the service action's daily-operations grant.
        GRANTS.put(Action.MANAGE_DOCKER_SWARM_CLUSTER, Set.of(Role.OWNER));
        // The build domain's reads sit with the other product reads: a repository url and a build command
        // describe a customer's product, so the observer role stops at the platform's own records.
        GRANTS.put(Action.READ_BUILDS, Set.of(Role.OWNER, Role.OPERATOR));
        // Recording or forgetting a repository credential is the build domain's version of a registry row:
        // a build may use it, but adding one changes what every later build may clone. Owners only.
        GRANTS.put(Action.MANAGE_BUILD_REPOSITORY, Set.of(Role.OWNER));
        // The alert page is the operational picture, so the observer role reads it; writing rules and
        // silencing them sits with the daily operations role, and channel credentials stay with owners.
        GRANTS.put(Action.READ_ALERTS, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER));
        GRANTS.put(Action.MANAGE_ALERTS, Set.of(Role.OWNER, Role.OPERATOR));
        GRANTS.put(Action.MANAGE_ALERT_CHANNELS, Set.of(Role.OWNER));
        // Build configurations carry no secret of their own - the credential they reach sits behind the
        // repository row's owner-only door - so writing one sits with MANAGE_SCRIPTS: whoever may record
        // what a machine runs may record what the runner runs.
        GRANTS.put(Action.MANAGE_BUILDS, Set.of(Role.OWNER, Role.OPERATOR));
        GRANTS.put(Action.READ_PIPELINES, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER));
        GRANTS.put(Action.READ_PIPELINE_DETAILS, Set.of(Role.OWNER, Role.OPERATOR));
        // Writing the graph is an owner's pen: an operator starts, cancels, retries and approves what the
        // owner wrote, but editing a definition changes what every later run executes.
        GRANTS.put(Action.MANAGE_PIPELINES, Set.of(Role.OWNER));
        // Operating a run is the daily half of the pipeline domain, so it stays with OWNER+OPERATOR. Run,
        // rerun, pause and resume are one grant because they are the same "make this run move" judgement;
        // stopping it is its own action only because it also drives the cancellation ACK path.
        GRANTS.put(Action.RUN_PIPELINES, Set.of(Role.OWNER, Role.OPERATOR));
        GRANTS.put(Action.CANCEL_PIPELINES, Set.of(Role.OWNER, Role.OPERATOR));
        GRANTS.put(Action.APPROVE_PIPELINES, Set.of(Role.OWNER, Role.OPERATOR));
        // A trigger decides when work starts without a person present; an operator who may start a run may
        // also keep its schedule, while the definition itself stays owner-only.
        GRANTS.put(Action.MANAGE_PIPELINE_TRIGGERS, Set.of(Role.OWNER, Role.OPERATOR));
        // Chaining one pipeline to another rewrites what fires automatically after a run, so it sits with
        // the definition pen: owners only, alongside the graph edit it depends on.
        GRANTS.put(Action.MANAGE_PIPELINE_CHAINS, Set.of(Role.OWNER));
        // A grant authorizes another tenant to start work here, so approving or revoking one is an owner's
        // decision, not an operator's: the counterparty's triggers widen this tenant's blast radius.
        GRANTS.put(Action.MANAGE_PIPELINE_GRANTS, Set.of(Role.OWNER));
        // A template is a definition without a run history, so writing one keeps the definition pen;
        // sharing it across tenants is the same act as editing it, judged by the same administrators.
        GRANTS.put(Action.MANAGE_PIPELINE_TEMPLATES, Set.of(Role.OWNER));
        // Taking a release back is a write to a customer's machine that undoes an earlier write to the
        // same machine, so it sits with the daily operations role rather than with the observer's reads -
        // but it is its own action, because undoing a release is not the same power as starting one.
        GRANTS.put(Action.MANAGE_RELEASE_ROLLBACK, Set.of(Role.OWNER, Role.OPERATOR));
        // Keeping a constant service alive is a daily operational decision, the same company as writing a
        // build configuration: whoever may record what a machine runs may start and stop it. Reading the
        // definitions and their runtime mirror reuses READ_AGENTS, a service being a fact about a machine.
        GRANTS.put(Action.MANAGE_SERVICES, Set.of(Role.OWNER, Role.OPERATOR));
        // Tenant variables are injected into every script run and build command, so writing one is a decision
        // about what the tenant's automation executes rather than a daily operational toggle. The same company
        // as the asset registry's credentials, and the same role: OWNER.
        GRANTS.put(Action.MANAGE_TENANT_VARIABLES, Set.of(Role.OWNER));
        // The knowledge base and the MCP client registry are writes of their own rather than corners of the
        // variable store they used to share: a variable is injected into automation, a document is retrieved by
        // an assistant, and an MCP token acts as a tenant role. All three are OWNER judgements, but a custom
        // role written for one must not silently reach the others.
        GRANTS.put(Action.MANAGE_KB, Set.of(Role.OWNER));
        GRANTS.put(Action.USE_KB_SEARCH, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER));
        GRANTS.put(Action.MANAGE_MCP_CLIENTS, Set.of(Role.OWNER));
        GRANTS.put(Action.MANAGE_MCP_SERVERS, Set.of(Role.OWNER));
        GRANTS.put(Action.USE_EXTERNAL_MCP, Set.of(Role.OWNER, Role.OPERATOR));
        // Chat is available to every member; provider keys and model choices remain an OWNER decision.
        GRANTS.put(Action.USE_AI_CHAT, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER));
        GRANTS.put(Action.MANAGE_TENANT_AI_MODELS, Set.of(Role.OWNER));
        // MANAGE_AI_PROVIDERS is a platform action with no tenant-role grant.
        // Asset metadata is an inventory, and the secret is not in the read面: an observer may see which
        // hosts exist and which username a connection uses, the same reach READ_AGENTS gives. Managing an
        // asset is a credential decision and belongs with the powers that change who can do what.
        GRANTS.put(Action.READ_ASSETS, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER));
        GRANTS.put(Action.MANAGE_ASSETS, Set.of(Role.OWNER));
        GRANTS.put(Action.READ_SCRIPTS, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER));
        GRANTS.put(Action.MANAGE_SCRIPTS, Set.of(Role.OWNER, Role.OPERATOR));
        // Opening a terminal is writing to a customer machine's state, the same company as dispatching a command:
        // whoever may run it may hold a shell on it, and never the observer role.
        GRANTS.put(Action.OPEN_TERMINAL, Set.of(Role.OWNER, Role.OPERATOR));
        // Adding a person to a tenant hands out every role in it, so it sits with the other powers that
        // change who can do what rather than with the reads. It is also the one action whose resource
        // tenant is the tenant being entered: require() additionally refuses when the caller stands in a
        // different tenant, which is what makes 'you may only add people where you are an owner today'
        // one check instead of a second rule nobody wrote down.
        GRANTS.put(Action.MANAGE_MEMBERSHIP, Set.of(Role.OWNER));
        GRANTS.put(Action.READ_MEMBERSHIP, Set.of(Role.OWNER));
        // Founding a tenant is an OWNER act in the tenant the caller stands in, and the new tenant starts
        // with exactly one member: its founder. Checked against the caller's own tenant because that is the
        // only tenant this request can legitimately be about.
        GRANTS.put(Action.CREATE_TENANT, Set.of(Role.OWNER));
        GRANTS.put(Action.PROVISION_USER, Set.of(Role.OWNER));
        // Choosing somebody else's password is the same judgement as choosing their first one, so it sits with
        // PROVISION_USER rather than with MANAGE_MEMBERSHIP: it is not a statement about roles, and the person
        // it acts on is bounded by the caller's tenant in the use case, not here. Never the operator or
        // observer role: neither may decide whose credential moves.
        GRANTS.put(Action.RESET_MEMBER_PASSWORD, Set.of(Role.OWNER));
        // Suspending and reinstating share one action for the reason grant and revoke do: they are the same
        // judgement read in two directions, and splitting them lets a deployment grant one and forget the other
        // — which for this pair means an operator who can stop a person but cannot undo it. That is how an
        // account gets retired by mistake and stays retired.
        GRANTS.put(Action.MANAGE_USER_STATUS, Set.of(Role.OWNER));
        // A session list says who is signed in and from where; it is the same kind of roster as the member
        // list, so it sits with READ_MEMBERSHIP rather than with the reads every role may make. Ending a
        // session is the write half of the same judgement: whoever may see the roster is who may remove a row
        // from it, and it is never the role that only observes.
        GRANTS.put(Action.READ_SESSIONS, Set.of(Role.OWNER));
        GRANTS.put(Action.EVICT_SESSION, Set.of(Role.OWNER));
        // Clearing somebody else's second factor is the rescue half of the requirement, so it sits with the
        // password reset: only an OWNER decides that a person may start over with a new authenticator. Doing it
        // to yourself is refused by the use case, because the disable route is the one that proves the code.
        GRANTS.put(Action.RESET_MEMBER_MFA, Set.of(Role.OWNER));
        // A binding is a way to sign in as an account, so recording or removing one is the same judgement as
        // deciding whose credential moves. Self-binding goes through the session it proves and is deliberately
        // not this grant: an owner must not need somebody else's session to attach their own identity.
        GRANTS.put(Action.MANAGE_IDENTITIES, Set.of(Role.OWNER));
        // An invitation decides who will become what in this tenant, and the list of them is the same roster fact
        // before it happens. Three verbs, not one: minting takes PROVISION_USER because it is the first half of
        // creating an account (the same grant the create-user route needs), while listing and revoking take this
        // one. The split is deliberate - reading a pending membership and taking it back are one
        // judgement, and creating the person behind it is the judgement PROVISION_USER already names. Today all
        // three resolve to OWNER, so the split costs nothing; it exists so a later grant cannot hand out one half
        // without the other. The digest, not the secret, is all the list ever holds.
        GRANTS.put(Action.MANAGE_INVITATIONS, Set.of(Role.OWNER));
        // Browsing an SSH asset's filesystem reads a customer machine, not the platform's own records: an
        // observer may see which hosts exist and may open a shell on none of them, so it may read no file
        // either. The terminal and a file read hand an operator the same account's reach; granting one to
        // OBSERVER while refusing the other would be a rule about interfaces rather than about access.
        GRANTS.put(Action.READ_FILES, Set.of(Role.OWNER, Role.OPERATOR));
        // The write half of the same reach. Whoever may run a command on the host may change its files: the
        // terminal already gives that account a shell, and pretending the file manager is narrower would be a
        // claim about buttons, not about access. Never OBSERVER, for the same reason READ_FILES is not.
        GRANTS.put(Action.MANAGE_FILES, Set.of(Role.OWNER, Role.OPERATOR));
    }

    /** The effective row scope for one action and resource type, after the action itself is granted. */
    public static ResolvedScope requireRows(Principal caller, Action action, ResourceType type) {
        return requireRows(caller, action, type, caller.tenant());
    }

    /** The same decision with the resource tenant explicit, so a cross-tenant call cannot pass by accident. */
    public static ResolvedScope requireRows(Principal caller, Action action, ResourceType type, TenantId tenant) {
        require(caller, action, tenant);
        PermissionContext.Context context = PermissionContext.currentContext();
        if (context.state() == PermissionContext.ContextState.LEGACY_PERMITTED) {
            // The one sanctioned whole-tenant scope: an explicitly named background entry whose risk is
            // registered. Everything else that reaches here is BOUND, because require refused the rest.
            return ResolvedScope.all();
        }
        return context.snapshot().scopeOf(type);
    }

    /** The direct-row half: the action is granted and this row is inside the effective scope. */
    public static void requireRow(Principal caller, Action action, ResourceType type, UUID rowId, String ownerId) {
        requireRow(caller, action, type, caller.tenant(), rowId, ownerId);
    }

    public static void requireRow(
            Principal caller, Action action, ResourceType type, TenantId tenant, UUID rowId, String ownerId) {
        ResolvedScope scope = requireRows(caller, action, type, tenant);
        if (!scope.allows(rowId, ownerId, caller.id())) {
            throw new RowScopeDeniedException("row " + rowId + " is outside this caller's data scope");
        }
    }

    /**
     * The same question as {@link #require}, answered without throwing.
     *
     * <p>It exists for the one case where "not allowed" is not a refusal but a narrower request: a caller who
     * may run a command but not choose its environment still runs the command, with the environment overlay
     * dropped. A check that only throws cannot express that, and the alternative - refusing the command
     * outright - would take away a power the caller does have.
     */
    public static boolean allows(Principal caller, Action action, TenantId resourceTenant) {
        PermissionContext.Context context = PermissionContext.currentContext();
        boolean permitted;
        if (context.state() == PermissionContext.ContextState.BOUND) {
            permitted = context.snapshot().allows(action);
        } else if (context.state() == PermissionContext.ContextState.LEGACY_PERMITTED) {
            permitted = GRANTS.getOrDefault(action, Set.of()).stream().anyMatch(caller.roles()::contains);
        } else {
            // MISSING or INVALID narrows to nothing rather than opening up.
            permitted = false;
        }
        return permitted && caller.tenant().equals(resourceTenant);
    }

    /**
     * The actor's snapshot for write-side subset checks (role grants, MCP register). BOUND reads the bound
     * snapshot; a named legacy permit reconstructs the legacy grant from the caller's roles; anything else
     * refuses. This is what replaces the old "no context means the enum role table" default.
     */
    public static PermissionSnapshot requireActor(Principal caller) {
        PermissionContext.Context context = PermissionContext.currentContext();
        return switch (context.state()) {
            case BOUND -> context.snapshot();
            case LEGACY_PERMITTED -> RolePolicy.legacySnapshot(caller, false);
            default ->
                throw new AuthorizationException(
                        "principal " + caller.id() + " has no usable permission context: " + context.detail());
        };
    }

    /**
     * The platform-administrator gate: the one authorization that names no tenant role. The caller must be on
     * the global administrator list, the same store-backed question the platform-admin management use case
     * answers, with the same refusal sentence.
     */
    public static void requirePlatformAdmin(PlatformAdminStore admins, Principal caller) {
        if (!admins.exists(UUID.fromString(caller.id()))) {
            throw new AuthorizationException("principal " + caller.id() + " is not a platform administrator");
        }
    }

    /** The current static grant set for one built-in role; RoleBootstrap copies this into each tenant. */
    public static Set<Action> grantsOf(Role role) {
        Set<Action> out = EnumSet.noneOf(Action.class);
        GRANTS.forEach((action, roles) -> {
            if (roles.contains(role)) {
                out.add(action);
            }
        });
        return Set.copyOf(out);
    }

    private RoleBasedAuthorizer() {}

    /**
     * @throws AuthorizationException when the caller is not allowed, or belongs to another tenant
     */
    public static void require(Principal caller, Action action, TenantId resourceTenant) {
        PermissionContext.Context context = PermissionContext.currentContext();
        boolean legacyPermitted = context.state() == PermissionContext.ContextState.LEGACY_PERMITTED;
        PermissionSnapshot effective =
                context.state() == PermissionContext.ContextState.BOUND ? context.snapshot() : null;
        if (Action.platformOnly().contains(action)) {
            requirePlatformAction(caller, action, effective);
            // Platform actions name no tenant, so there is no tenant to compare against.
            return;
        } else if (legacyPermitted) {
            requireLegacyGrant(caller, action);
        } else if (context.state() == PermissionContext.ContextState.INVALID || effective == null) {
            // INVALID and MISSING share one refusal sentence, but they stay distinguished here: a parse
            // failure must read as unusable, never as absent.
            refuseUnusableContext(caller, action, context);
        } else if (!effective.allows(action)) {
            throw new AuthorizationException("principal " + caller.id() + " may not " + action);
        }
        if (!caller.tenant().equals(resourceTenant)) {
            throw new AuthorizationException("principal " + caller.id() + " is outside tenant " + resourceTenant);
        }
    }

    private static void requirePlatformAction(Principal caller, Action action, PermissionSnapshot effective) {
        // Platform actions are installation-wide and are never granted to a tenant role. The account's
        // platform-administrator flag is the whole authorization; a tenant grant for one of these actions
        // must not become a second, accidental way in. A legacy permit does not satisfy it either: the
        // fallback is for tenant-scoped background work, never for platform administration.
        if (effective == null || !effective.platformAdmin()) {
            throw new AuthorizationException("principal " + caller.id() + " may not " + action);
        }
    }

    private static void requireLegacyGrant(Principal caller, Action action) {
        Set<Role> allowed = GRANTS.get(action);
        if (allowed == null || caller.roles().stream().noneMatch(allowed::contains)) {
            throw new AuthorizationException("principal " + caller.id() + " may not " + action);
        }
    }

    private static void refuseUnusableContext(Principal caller, Action action, PermissionContext.Context context) {
        // Reached only when the state is neither BOUND nor LEGACY_PERMITTED, which is MISSING or INVALID.
        // MISSING fails closed with the reason, never the tenant-wide default; INVALID is bound but
        // unusable - a presented credential that failed to resolve is never treated as absent. Both carry
        // the same sentence, so one refusal covers them.
        throw new AuthorizationException("principal " + caller.id() + " may not " + action + ": " + context.detail());
    }
}

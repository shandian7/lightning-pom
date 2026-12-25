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

import java.util.EnumSet;
import java.util.Set;

/**
 * Actions an operator may be asked to authorize. Names are stable identifiers stored in nothing but
 * code and logs; adding one is a code change on purpose, so that the granting table has to be read.
 */
public enum Action {
    CREATE_ENROLLMENT_CODE,
    REVOKE_AGENT,
    DISPATCH_COMMAND,
    /**
     * Letting a command carry an environment of the caller's own choosing.
     *
     * <p>Separate from {@link #DISPATCH_COMMAND} because the two are different powers. Running a command is
     * the operator's everyday work; choosing the environment it runs in is the power to say what the child
     * process sees, and a name like {@code LD_PRELOAD} turns that into running the operator's own code. A
     * caller without this grant still runs commands - the environment overlay is dropped, not the command.
     */
    COMMAND_ENVIRONMENT,
    ABORT_COMMAND,
    READ_COMMANDS,
    PUSH_FILE,
    PULL_FILE,
    CANCEL_TRANSFER,
    READ_TRANSFERS,
    READ_AUDIT,
    READ_AGENTS,
    /** Writing a machine's labels: inventory metadata, not a credential or a workload change. OWNER+OPERATOR. */
    MANAGE_AGENT_LABELS,
    /**
     * Reading what a machine runs. Not READ_AGENTS: container names, images and ports describe a customer's
     * workload rather than the platform's inventory, the same reason reading a machine's files or opening a
     * terminal is not part of the observer role.
     */
    READ_DOCKER,
    /** Moving a container to a new state: a write to the machine's runtime, never the observer role. */
    MANAGE_DOCKER,
    /**
     * Recording or forgetting a private registry's credential. Owners only: a pull may use the row, but
     * adding one changes what every later pull is allowed to reach.
     */
    MANAGE_DOCKER_REGISTRY,
    /**
     * Changing an existing Swarm service: removing it or replacing its image. OWNER and OPERATOR, because
     * scaling and re-imaging a service are daily operations - the same company as moving a container. The
     * cluster's own lifecycle (init/join/leave, removing or draining a node) is a separate, owner-only action
     * in a later slice; making one flag cover both would let an operator who restarts containers dissolve a
     * cluster.
     */
    MANAGE_DOCKER_SWARM_SERVICE,
    /**
     * The cluster's own lifecycle: init, join, leave, and removing or changing a node. Owners only, because
     * this is the destructive half of Swarm - an operator who may re-image a service must not be able to
     * dissolve the cluster that runs it.
     */
    MANAGE_DOCKER_SWARM_CLUSTER,
    READ_ASSETS,
    MANAGE_ASSETS,
    READ_SCRIPTS,
    MANAGE_SCRIPTS,
    READ_FILES,
    MANAGE_FILES,
    OPEN_TERMINAL,
    MANAGE_MEMBERSHIP,
    READ_MEMBERSHIP,
    CREATE_TENANT,
    PROVISION_USER,
    RESET_MEMBER_PASSWORD,
    MANAGE_USER_STATUS,
    READ_SESSIONS,
    EVICT_SESSION,
    RESET_MEMBER_MFA,
    /**
     * Binding or unbinding an external identity. Owners only: the binding is a sign-in path for the account, so
     * adding one changes how a person is authenticated, and removing a contested one is the repair half of the
     * same decision. Binding yourself is not this action - that route proves the session and the issuer both.
     */
    MANAGE_IDENTITIES,
    MANAGE_INVITATIONS,
    /** Reading the build domain's rows: repositories, build configurations and history. Never the observer role:
     * a repository url and a build command describe a customer's product, the same reason reading a machine's
     * files is not. */
    READ_BUILDS,
    /**
     * Recording or forgetting a git repository credential. Owners only: a build may use the row, but adding
     * one changes what every later build is allowed to clone.
     */
    MANAGE_BUILD_REPOSITORY,
    /**
     * Writing the build domain's configurations: create, edit, delete. The same company as MANAGE_SCRIPTS -
     * a configuration decides what runs on the runner and what gets shipped, which is a write to the
     * product, not to the platform's own records.
     */
    MANAGE_BUILDS,

    /** Pipeline list and run status only; deliberately visible to OBSERVER. */
    READ_PIPELINES,

    /** Pipeline definitions, stages, logs and artifacts; never granted to OBSERVER. */
    READ_PIPELINE_DETAILS,

    /** Pipeline definition lifecycle: create, edit, delete, copy, import and format upgrade. */
    MANAGE_PIPELINES,

    /**
     * Starting a run, including a rerun and the manual pause/resume pair. Separate from
     * {@link #MANAGE_PIPELINES} because operating a definition is not the same judgement as editing it:
     * an operator may start what an owner wrote without gaining the pen.
     */
    RUN_PIPELINES,

    /** Stopping a run and driving the cancellation ACK path; never granted to the observer role. */
    CANCEL_PIPELINES,

    /** Deciding a pending pipeline approval gate. */
    APPROVE_PIPELINES,

    /**
     * Cron and webhook configuration for one definition. Its own action rather than part of
     * {@link #MANAGE_PIPELINES}: a trigger decides when work starts without a person present, which is an
     * operational schedule rather than a change to the graph.
     */
    MANAGE_PIPELINE_TRIGGERS,

    /** Pipeline chain edges: same-tenant and granted cross-tenant definition-to-definition triggers. */
    MANAGE_PIPELINE_CHAINS,

    /**
     * Cross-tenant pipeline grants: filing the INBOUND application, approving the counterparty's
     * mirror, and revoking either side. Owners only: an authorization between tenants widens who can
     * start work in this tenant, which is not an operator's day-to-day decision.
     */
    MANAGE_PIPELINE_GRANTS,

    /**
     * Tenant-local template lifecycle plus filing, approving, revoking and instantiating cross-tenant
     * template shares. It reuses the definition-management pair because a template is a definition that
     * has not been given a name in the run history yet; §17.12.1 asks for the same role mapping.
     */
    MANAGE_PIPELINE_TEMPLATES,

    /** Platform-only pipeline quotas, queue inspection and manual admission. */
    MANAGE_PIPELINE_QUOTA,
    /**
     * Taking a release's files back: putting the old content where the release overwrote it, and removing
     * the files the release created.
     *
     * <p>Its own action rather than a corner of {@link #MANAGE_BUILDS}, because it undoes a write on a
     * customer's machine rather than making one: the same operator who may ship an artifact may not be the
     * one who may take it back. OWNER and OPERATOR, like the release itself.
     */
    MANAGE_RELEASE_ROLLBACK,
    /**
     * Reading alert rules, channels and events. All three tenant roles may read: an alert page is the
     * operational picture, and a channel's answer never carries its sealed config.
     */
    READ_ALERTS,
    /**
     * Writing alert rules, silencing one and resending a dead delivery. OWNER and OPERATOR: these change who
     * gets paged, which is a daily operational decision.
     */
    MANAGE_ALERTS,
    /**
     * Recording or forgetting a notification channel's credential and sending a test. Owners only: the row
     * points the platform at an address and carries a secret.
     */
    MANAGE_ALERT_CHANNELS,

    /**
     * Writing the constant-service domain: create, edit, delete a service definition and
     * start/stop/restart its process. OWNER and OPERATOR: keeping a process alive is a daily operational
     * decision, the same company as MANAGE_BUILDS. Reading the definitions and their runtime mirror reuses
     * {@link #READ_AGENTS} — a service is a fact about a machine.
     */
    MANAGE_SERVICES,

    /**
     * The tenant-wide environment variables: read the name inventory, write or remove a value. OWNER
     * only, for the same reason the asset registry is: these values are injected into scripts and builds, so
     * whoever may write one may change what every automation in the tenant executes.
     */
    MANAGE_TENANT_VARIABLES,

    /**
     * The tenant's knowledge base (AI_MCP_KB): list, ingest and delete documents. OWNER only, the same
     * judgement the variable store carries, but its own action: a variable is injected into automation while a
     * document is retrieved by an assistant, and a custom role written to manage one must not silently reach
     * the other.
     */
    MANAGE_KB,

    /**
     * Reading the tenant's knowledge base. Every built-in role may search; writing remains an OWNER decision in
     * {@link #MANAGE_KB}. A custom role for chat retrieval must not silently receive ingestion rights.
     */
    USE_KB_SEARCH,

    /**
     * Registering, revoking and testing an MCP client token. OWNER only: the token names a tenant role and acts
     * with it, so minting one is a membership-shaped decision. It used to share {@link
     * #MANAGE_TENANT_VARIABLES}, which let a role written for environment variables reach that door.
     */
    MANAGE_MCP_CLIENTS,

    /** Configure and review outbound MCP servers and their tool allowlists. OWNER by default. */
    MANAGE_MCP_SERVERS,

    /** Use approved read-only external MCP tools from AI chat. OWNER and OPERATOR by default. */
    USE_EXTERNAL_MCP,

    /** Use an enabled chat model; granted to every built-in tenant role. */
    USE_AI_CHAT,

    /** Manage this tenant's provider keys and model preferences. OWNER only. */
    MANAGE_TENANT_AI_MODELS,

    /** Platform-side only: maintain the global provider/model catalog. */
    MANAGE_AI_PROVIDERS,

    /** Platform-side only: list tenant metadata; never a tenant role action. */
    READ_TENANTS,

    /** Platform-side only: create/disable tenants and grant platform admins. */
    MANAGE_TENANTS,

    /** Platform-side only: add/remove platform administrators. */
    MANAGE_PLATFORM_ADMINS;

    public static Set<Action> platformOnly() {
        return Set.of(READ_TENANTS, MANAGE_TENANTS, MANAGE_PLATFORM_ADMINS, MANAGE_PIPELINE_QUOTA, MANAGE_AI_PROVIDERS);
    }

    public static Set<Action> tenantOnly() {
        Set<Action> out = EnumSet.allOf(Action.class);
        out.removeAll(platformOnly());
        return Set.copyOf(out);
    }
}

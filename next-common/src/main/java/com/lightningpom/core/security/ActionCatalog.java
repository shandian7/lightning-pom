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

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The one registry that says, for every {@link Action}, what shape of authorization guards it, which row
 * scopes apply when it is row-scoped, and which tables hold the rows it talks about.
 *
 * <p>Three shapes. {@code ROW_SCOPED} actions answer {@code requireRows} with the resource types in
 * {@code rowScopes} - the pairing the use cases pass today, extracted from the tree and now enforced by
 * {@code ActionCatalogInventoryTest} against every {@code requireRows} call site, so a use case that starts
 * row-scoping differently must update this catalog in the same change. {@code ACTION_LEVEL} actions authorize
 * through {@code require} alone: no row scope applies, and their entry carries {@code rowScopes = Set.of()}.
 * {@code PLATFORM} actions belong to the platform administrator, who holds no tenant row scope by design.
 *
 * <p>The {@code tables} column is documentation with a guard of its own: every name must exist as a created
 * table in the migrations, and the list says where the rows this action guards live - the "which table does
 * this permission touch" question the audit side answers per event today. Docker, Swarm and terminal actions
 * carry empty table lists on purpose: the rows they guard live on the machine, not in this database.
 */
public final class ActionCatalog {

    /** What kind of authorization guards the action. */
    public enum Shape {
        ROW_SCOPED,
        ACTION_LEVEL,
        PLATFORM
    }

    /**
     * @param rowScopes the resource types a {@code requireRows} call may pair with this action; empty when
     *     the action is authorized at action level only
     * @param tables the migration tables holding the rows the action guards; empty when the rows live on the
     *     machine rather than in this database
     */
    public record Entry(Shape shape, Set<ResourceType> rowScopes, List<String> tables) {

        public static Entry rowScoped(ResourceType scope, String... tables) {
            return new Entry(Shape.ROW_SCOPED, Set.of(scope), List.of(tables));
        }

        public static Entry rowScopedIn(ResourceType first, ResourceType second, String... tables) {
            return new Entry(Shape.ROW_SCOPED, Set.of(first, second), List.of(tables));
        }

        /** A row-scoped action a call site may pair with more than two resource types. */
        public static Entry rowScopedFor(Set<ResourceType> scopes, String... tables) {
            return new Entry(Shape.ROW_SCOPED, Set.copyOf(scopes), List.of(tables));
        }

        public static Entry actionLevel(String... tables) {
            return new Entry(Shape.ACTION_LEVEL, Set.of(), List.of(tables));
        }

        public static Entry platform(String... tables) {
            return new Entry(Shape.PLATFORM, Set.of(), List.of(tables));
        }
    }

    private static final Map<Action, Entry> CATALOG = new EnumMap<>(Map.ofEntries(
            Map.entry(Action.CREATE_ENROLLMENT_CODE, Entry.actionLevel("enrollment_code")),
            Map.entry(Action.REVOKE_AGENT, Entry.rowScoped(ResourceType.AGENT, "agent", "enrollment_code")),
            Map.entry(Action.COMMAND_ENVIRONMENT, Entry.actionLevel("command_running")),
            Map.entry(
                    Action.DISPATCH_COMMAND,
                    Entry.rowScopedIn(
                            ResourceType.AGENT,
                            ResourceType.SCRIPT,
                            "agent",
                            "script",
                            "command_batch",
                            "command_batch_target",
                            "command_run")),
            Map.entry(
                    Action.ABORT_COMMAND, Entry.rowScoped(ResourceType.AGENT, "agent", "command_run", "command_abort")),
            Map.entry(Action.READ_COMMANDS, Entry.rowScoped(ResourceType.AGENT, "agent", "command_run")),
            Map.entry(Action.PUSH_FILE, Entry.rowScoped(ResourceType.AGENT, "agent", "file_transfer")),
            Map.entry(Action.PULL_FILE, Entry.rowScoped(ResourceType.AGENT, "agent", "file_transfer")),
            Map.entry(Action.CANCEL_TRANSFER, Entry.rowScoped(ResourceType.TRANSFER, "file_transfer")),
            Map.entry(Action.READ_TRANSFERS, Entry.rowScoped(ResourceType.TRANSFER, "file_transfer")),
            Map.entry(Action.READ_AUDIT, Entry.rowScoped(ResourceType.AUDIT_EVENT, "audit_event", "audit_action")),
            Map.entry(Action.READ_AGENTS, Entry.rowScoped(ResourceType.AGENT, "agent", "agent_label", "agent_upgrade")),
            Map.entry(Action.MANAGE_AGENT_LABELS, Entry.rowScoped(ResourceType.AGENT, "agent_label")),
            Map.entry(
                    Action.READ_DOCKER,
                    Entry.rowScopedIn(ResourceType.AGENT, ResourceType.DOCKER_REGISTRY, "agent", "docker_registry")),
            Map.entry(
                    Action.MANAGE_DOCKER,
                    Entry.rowScopedFor(
                            Set.of(ResourceType.AGENT, ResourceType.DOCKER_REGISTRY), "agent", "docker_registry")),
            Map.entry(Action.MANAGE_DOCKER_REGISTRY, Entry.rowScoped(ResourceType.DOCKER_REGISTRY, "docker_registry")),
            Map.entry(Action.MANAGE_DOCKER_SWARM_SERVICE, Entry.rowScoped(ResourceType.AGENT, "agent")),
            Map.entry(Action.MANAGE_DOCKER_SWARM_CLUSTER, Entry.rowScoped(ResourceType.AGENT, "agent")),
            Map.entry(Action.READ_ASSETS, Entry.rowScoped(ResourceType.ASSET, "asset")),
            Map.entry(Action.MANAGE_ASSETS, Entry.rowScoped(ResourceType.ASSET, "asset")),
            Map.entry(
                    Action.READ_SCRIPTS,
                    Entry.rowScoped(ResourceType.SCRIPT, "script", "script_run", "script_trigger")),
            Map.entry(Action.MANAGE_SCRIPTS, Entry.rowScoped(ResourceType.SCRIPT, "script", "script_trigger")),
            Map.entry(Action.READ_FILES, Entry.rowScopedIn(ResourceType.ASSET, ResourceType.AGENT, "asset", "agent")),
            Map.entry(Action.MANAGE_FILES, Entry.rowScopedIn(ResourceType.ASSET, ResourceType.AGENT, "asset", "agent")),
            Map.entry(Action.OPEN_TERMINAL, Entry.rowScoped(ResourceType.ASSET, "asset", "terminal_ticket")),
            Map.entry(
                    Action.MANAGE_MEMBERSHIP,
                    Entry.rowScoped(ResourceType.MEMBERSHIP, "app_membership", "tenant_member_rbac")),
            Map.entry(
                    Action.READ_MEMBERSHIP,
                    Entry.rowScoped(ResourceType.MEMBERSHIP, "app_membership", "tenant_member_rbac")),
            Map.entry(Action.CREATE_TENANT, Entry.actionLevel("tenant", "app_user")),
            Map.entry(
                    Action.PROVISION_USER,
                    Entry.rowScoped(
                            ResourceType.MEMBERSHIP,
                            "app_user",
                            "account_invitation",
                            "app_membership",
                            "tenant_member_rbac")),
            Map.entry(Action.RESET_MEMBER_PASSWORD, Entry.rowScoped(ResourceType.MEMBERSHIP, "app_user")),
            Map.entry(
                    Action.MANAGE_USER_STATUS, Entry.rowScoped(ResourceType.MEMBERSHIP, "app_user", "app_membership")),
            Map.entry(Action.READ_SESSIONS, Entry.rowScoped(ResourceType.SESSION, "operator_session")),
            Map.entry(Action.EVICT_SESSION, Entry.rowScoped(ResourceType.SESSION, "operator_session")),
            Map.entry(Action.RESET_MEMBER_MFA, Entry.rowScoped(ResourceType.MEMBERSHIP, "app_user_mfa")),
            Map.entry(Action.MANAGE_IDENTITIES, Entry.actionLevel("app_user_oidc")),
            Map.entry(Action.MANAGE_INVITATIONS, Entry.rowScoped(ResourceType.INVITATION, "account_invitation")),
            Map.entry(
                    Action.READ_BUILDS,
                    Entry.rowScopedIn(
                            ResourceType.BUILD_CONFIG,
                            ResourceType.GIT_REPOSITORY,
                            "git_repository",
                            "build_config",
                            "build_run",
                            "build_hook",
                            "build_schedule")),
            Map.entry(Action.MANAGE_BUILD_REPOSITORY, Entry.rowScoped(ResourceType.GIT_REPOSITORY, "git_repository")),
            Map.entry(
                    Action.MANAGE_BUILDS,
                    Entry.rowScopedFor(
                            Set.of(ResourceType.AGENT, ResourceType.BUILD_CONFIG, ResourceType.GIT_REPOSITORY),
                            "agent",
                            "git_repository",
                            "build_config",
                            "build_run",
                            "build_release",
                            "build_release_batch")),
            Map.entry(
                    Action.MANAGE_RELEASE_ROLLBACK,
                    Entry.rowScoped(ResourceType.BUILD_CONFIG, "build_release_rollback", "build_release_file")),
            Map.entry(
                    Action.READ_PIPELINES,
                    Entry.actionLevel(
                            "pipeline_definition",
                            "pipeline_stage_definition",
                            "pipeline_run",
                            "pipeline_stage_run",
                            "pipeline_stage_log_chunk",
                            "pipeline_artifact_index",
                            "pipeline_notification_delivery")),
            Map.entry(
                    Action.READ_PIPELINE_DETAILS,
                    Entry.actionLevel(
                            "pipeline_definition",
                            "pipeline_stage_definition",
                            "pipeline_run",
                            "pipeline_stage_run",
                            "pipeline_stage_log_chunk",
                            "pipeline_artifact_index",
                            "pipeline_notification_delivery")),
            Map.entry(
                    Action.MANAGE_PIPELINES,
                    Entry.actionLevel(
                            "pipeline_definition",
                            "pipeline_stage_definition",
                            "pipeline_run",
                            "pipeline_stage_run",
                            "pipeline_stage_log_chunk",
                            "pipeline_artifact_index",
                            "pipeline_notification_delivery")),
            Map.entry(
                    Action.RUN_PIPELINES,
                    Entry.actionLevel(
                            "pipeline_definition",
                            "pipeline_run",
                            "pipeline_stage_run",
                            "pipeline_queue_item",
                            "pipeline_subrun_event")),
            Map.entry(
                    Action.CANCEL_PIPELINES,
                    Entry.actionLevel("pipeline_run", "pipeline_stage_run", "pipeline_stage_retry_request")),
            Map.entry(
                    Action.APPROVE_PIPELINES,
                    Entry.actionLevel(
                            "pipeline_definition", "pipeline_run", "pipeline_stage_run", "pipeline_approval")),
            Map.entry(Action.MANAGE_PIPELINE_TRIGGERS, Entry.actionLevel("pipeline_trigger")),
            Map.entry(
                    Action.MANAGE_PIPELINE_CHAINS, Entry.actionLevel("pipeline_chain_trigger", "pipeline_chain_event")),
            Map.entry(Action.MANAGE_PIPELINE_GRANTS, Entry.actionLevel("pipeline_grant")),
            Map.entry(
                    Action.MANAGE_PIPELINE_TEMPLATES,
                    Entry.actionLevel("pipeline_template", "pipeline_template_share")),
            Map.entry(
                    Action.MANAGE_PIPELINE_QUOTA,
                    Entry.platform("pipeline_queue_item", "pipeline_resource_lock", "pipeline_concurrency_policy")),
            Map.entry(
                    Action.READ_ALERTS,
                    Entry.actionLevel("alert_rule", "alert_event", "alert_delivery", "alert_state")),
            Map.entry(Action.MANAGE_ALERTS, Entry.actionLevel("alert_rule", "alert_state")),
            Map.entry(Action.MANAGE_ALERT_CHANNELS, Entry.actionLevel("alert_channel")),
            Map.entry(Action.MANAGE_SERVICES, Entry.actionLevel("service_definition", "service_runtime")),
            Map.entry(Action.MANAGE_TENANT_VARIABLES, Entry.actionLevel("tenant_variable")),
            Map.entry(Action.MANAGE_KB, Entry.actionLevel("kb_dataset", "kb_document", "kb_chunk")),
            Map.entry(Action.USE_KB_SEARCH, Entry.actionLevel("kb_dataset", "kb_document", "kb_chunk")),
            Map.entry(Action.MANAGE_MCP_CLIENTS, Entry.actionLevel("mcp_client", "mcp_confirmation")),
            Map.entry(Action.MANAGE_MCP_SERVERS, Entry.actionLevel("mcp_server", "mcp_server_tool")),
            Map.entry(Action.USE_EXTERNAL_MCP, Entry.actionLevel("mcp_server", "mcp_server_tool")),
            Map.entry(
                    Action.USE_AI_CHAT,
                    Entry.actionLevel("ai_provider", "ai_model", "ai_provider_credential", "ai_tenant_model")),
            Map.entry(Action.MANAGE_TENANT_AI_MODELS, Entry.actionLevel("ai_provider_credential", "ai_tenant_model")),
            Map.entry(Action.MANAGE_AI_PROVIDERS, Entry.platform("ai_provider", "ai_model")),
            Map.entry(Action.READ_TENANTS, Entry.platform("tenant")),
            Map.entry(Action.MANAGE_TENANTS, Entry.platform("tenant", "tenant_status")),
            Map.entry(Action.MANAGE_PLATFORM_ADMINS, Entry.platform("platform_admin"))));

    private ActionCatalog() {}

    public static Entry of(Action action) {
        Entry entry = CATALOG.get(action);
        if (entry == null) {
            throw new IllegalStateException("action " + action + " is not in the catalog; register it in "
                    + "ActionCatalog with its shape, row scopes and tables");
        }
        return entry;
    }

    public static Set<Map.Entry<Action, Entry>> all() {
        return CATALOG.entrySet();
    }
}

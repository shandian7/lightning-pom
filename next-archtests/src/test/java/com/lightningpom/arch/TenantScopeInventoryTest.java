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
package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Which statements in the JDBC layer can reach a row that is not the caller's, and why that is allowed.
 *
 * <p>Tenant scoping in this project lives in the {@code WHERE} clause rather than in a read before the write -
 * the handoff records that choice as the thing the suspend, revoke, cancel and progress guards all share. A
 * write whose predicate omits the tenant is therefore not a missing nicety, it is the missing check. The
 * row-scope rule found one such statement by accident: {@code JdbcTransferLedger} reopened a transfer keyed on the id alone,
 * which would let a second tenant presenting that id retarget the first tenant's row.
 *
 * <p>The statements are read off the loaded classes - {@code javac} folds the literals, so what the scan sees
 * is exactly what the driver receives - and the classes themselves are discovered from the built module, not
 * copied into a list here, because a hand-copied list of files to check is how the first version of this class
 * managed to leave the audit adapter out. The hand-written half is only the reasons.
 */
class TenantScopeInventoryTest {

    /** Tables whose rows belong to a tenant, so an insert into one has to carry the column. */
    private static final Set<String> TENANT_BEARING = Set.of(
            "agent",
            "agent_session_task",
            "app_membership",
            "audit_event",
            "enrollment_code",
            "file_transfer",
            "operator_session",
            "account_invitation",
            "docker_registry",
            "asset",
            "command_abort",
            "command_running",
            "script",
            "script_run",
            "script_trigger",
            "build_trigger",
            "tenant_variable",
            "ai_provider_credential",
            "ai_tenant_model",
            "kb_dataset",
            "terminal_ticket",
            "tenant_status",
            "pipeline_definition",
            "pipeline_stage_definition",
            "pipeline_run",
            "pipeline_stage_run",
            "pipeline_stage_log_chunk",
            "pipeline_artifact_index",
            "pipeline_notification_delivery",
            "pipeline_trigger",
            "pipeline_trigger_request",
            "pipeline_approval",
            "pipeline_stage_upstream_artifact",
            "pipeline_template",
            "pipeline_chain_trigger",
            "pipeline_chain_event",
            "pipeline_grant",
            "pipeline_template_share",
            "pipeline_queue_item",
            "pipeline_resource_lock",
            "pipeline_concurrency_policy",
            "pipeline_subrun_event",
            "pipeline_cross_tenant_run_link",
            "pipeline_cross_tenant_artifact_link",
            "pipeline_approval_vote",
            "pipeline_definition_revision",
            "pipeline_simulation",
            "pipeline_stage_retry_request");

    private static final Set<String> UNWRITTEN_TENANT_TABLES = Set.of();

    /** Writes whose predicate names no tenant, and the argument each one was made on. */
    private static final Map<String, String> UNSCOPED_WRITES = unscopedWrites();

    /** Reads whose predicate names no tenant - global by design, and named so the set has one answer. */
    private static final Map<String, String> UNSCOPED_READS = unscopedReads();

    /**
     * Adapters that contribute no CRUD statement for the field scan to see, each with the reason it is still
     * a legitimate part of the JDBC layer. Such a class is still opened by the inline-literal check below, so
     * registering one here only excuses the "must contribute a statement" half - it never hides a literal query.
     */
    private static final Map<String, String> NO_STATEMENT_ADAPTERS = Map.ofEntries(
            Map.entry(
                    "JdbcPipelineRows",
                    "the pipeline row mappers: they read a ResultSet row into a record and hold no statement of"
                            + " their own, so there is nothing for the scan to find here"),
            Map.entry(
                    "JdbcPipelineAdmissionRows",
                    "the queue and concurrency-policy row mappers read a ResultSet into records and issue no"
                            + " statement of their own"),
            Map.entry(
                    "JdbcPipelineChainStore",
                    "the chain store issues its statements through the JdbcChainSql constants companion and keeps"
                            + " no SQL literal of its own to scan"),
            Map.entry(
                    "JdbcChainRows",
                    "the chain row mappers and event-claim copies read rows and compose records without issuing a"
                            + " statement of their own"),
            Map.entry(
                    "JdbcAiCatalogStore",
                    "the AI catalog store issues its statements through the JdbcAiCatalogSql constants companion"
                            + " and keeps no SQL literal of its own to scan"),
            Map.entry(
                    "JdbcAiCatalogMapping",
                    "the AI catalog row mappers and JSON codecs read ResultSet columns and encode values without"
                            + " issuing a statement of their own"),
            Map.entry(
                    "JdbcPipelineJson",
                    "the pipeline JSON boundary maps parameter and concurrency documents into records and holds no"
                            + " SQL statement of its own"),
            Map.entry(
                    "JdbcPipelineSql",
                    "the shared pipeline SQL plumbing - vendor read hints, placeholder lists and scalar encodings -"
                            + " composes fragments rather than issuing a statement, so the scan finds no SELECT or"
                            + " write here by design"),
            Map.entry(
                    "JdbcPipelineStore",
                    "the pipeline facade forwards every call to the definitions, run, stage and artifact stores and"
                            + " issues no statement of its own - those four declare their own reads and writes"),
            Map.entry(
                    "JdbcPlatformDatabase",
                    "backup runs VACUUM INTO through jdbc.execute with a constants-only SQL fragment, not a"
                            + " SELECT/INSERT/UPDATE/DELETE statement; the target path is quoted by this adapter, and"
                            + " the whole operation is installation-wide with no tenant dimension"),
            Map.entry(
                    "JdbcMcpToolGateway",
                    "the MCP tool gateway is named for the JDBC-backed MCP service it wires, but delegates every"
                            + " read and write to McpServerStore and the client provider and issues no SQL of its own"));

    private static Map<String, String> unscopedWrites() {
        Map<String, String> out = new LinkedHashMap<>();
        // V154 AI catalog: provider and model rows are installation-wide, so every catalog write names a
        // catalog id rather than a tenant. AiCatalogService requires a platform administrator before any of
        // them runs; tenant-owned state lives in ai_provider_credential / ai_tenant_model and is bound by
        // tenant_id in the same adapter.
        out.put(
                "JdbcAiCatalogSql.UPDATE_PROVIDER",
                "the catalog is shared by every tenant and only a platform administrator may edit it; the"
                        + " provider id is the scope, and no tenant row may retarget another tenant's provider");
        out.put(
                "JdbcAiCatalogSql.DELETE_PROVIDER",
                "an unreferenced catalog provider is deleted globally by a platform administrator; the delete"
                        + " predicates on provider_id and the reference counts decide whether it is permitted");
        out.put(
                "JdbcAiCatalogSql.UPDATE_PROVIDER_SORT",
                "provider order is an installation-wide presentation property set by a platform administrator,"
                        + " not tenant state");
        out.put(
                "JdbcAiCatalogSql.CLEAR_PROVIDER_DEFAULTS",
                "disabling a shared provider must clear every tenant's default and enablement for its models;"
                        + " the rows changed are tenant-owned preferences, but the trigger is a platform decision");
        out.put(
                "JdbcAiCatalogSql.UPDATE_MODEL",
                "model rows belong to the shared catalog and are edited only by a platform administrator; the"
                        + " model id is the scope and provider_id/modelType are immutable after creation");
        out.put(
                "JdbcAiCatalogSql.DELETE_MODEL",
                "an unreferenced catalog model is deleted globally by a platform administrator after the tenant"
                        + " preference count is checked");
        out.put(
                "JdbcAiCatalogSql.UPDATE_MODEL_SORT",
                "model order is an installation-wide presentation property set by a platform administrator");
        out.put(
                "JdbcAiCatalogSql.CLEAR_MODEL_DEFAULT",
                "disabling a shared model clears every tenant's default and enablement for that model; the"
                        + " trigger is a platform decision, not a tenant's own request");
        out.put(
                "JdbcPipelineStageStore.DELETE_EXPIRED_LOG_CHUNKS",
                "the log retention task deletes by age across every tenant on purpose: a chunk older than the"
                        + " retention window is nobody's history any more, and the rows it removes carry the"
                        + " tenant they belonged to");
        out.put(
                "JdbcChainSql.DELETE_EVENTS",
                "terminal chain events age out after thirty days across every tenant on purpose; pending and"
                        + " claimed events are never deleted, and audit remains independent of this retention");
        out.put(
                "JdbcPipelineSimulationStore.DELETE_EXPIRED_SIMULATIONS",
                "simulation predictions expire after twenty-four hours across every tenant on purpose; the"
                        + " deadline is the only predicate and no live run or definition is changed");
        out.put(
                "JdbcPipelineTriggerStore.CLEANUP_REQUESTS",
                "webhook replay rows age out after the signed timestamp window across every tenant; deleting by"
                        + " age cannot retarget a live trigger decision");
        out.put(
                "JdbcBuildHookStore.CLEANUP_REQUESTS",
                "the build hook's delivery claims age out the same way and for the same reason: past the"
                        + " signature window the row defends nothing, and deleting by age cannot retarget a live"
                        + " hook");
        out.put(
                "JdbcRunningCommandStore.COLLECT",
                "the same fleet-wide aging as the other two collectors: a row whose machine stopped beating has"
                        + " stopped being evidence for its own tenant too, and pruning per tenant would need a tenant"
                        + " still beating to do it. Rows this statement can reach were all written by a beat, so it cannot"
                        + " retarget anybody's live claim.");
        out.put(
                "JdbcCommandAbortStore.EXPIRE",
                "the same fleet-wide aging as the transfer ledger's collector: an instruction whose command ended"
                        + " without anybody consuming it has stopped being evidence for every tenant, and pruning per"
                        + " tenant would need somebody per tenant alive to do it. The statement carries no tenant in its"
                        + " WHERE on purpose; it only ever moves a pending row whose own window expired to expired, and it"
                        + " cannot retarget anybody's decision.");
        out.put(
                "JdbcCommandAbortStore.COLLECT_TERMINAL",
                "the retention half of the same collector: a delivered or expired row is evidence for one window and"
                        + " then garbage for every tenant alike. It names no tenant because the rows it can reach are only"
                        + " terminal rows whose own state timestamp is older than the window - a pending row is never"
                        + " deletable here, so no live claim can be removed.");
        out.put(
                "JdbcSystemBackupStore.UPDATE_STATUS",
                "same platform-level row: a restore mark is a fact about the installation, not a tenant");
        out.put(
                "JdbcSystemBackupStore.DELETE",
                "same platform-level row: deleting a backup removes an installation-wide artifact");
        out.put(
                "JdbcSystemCertificateStore.DELETE",
                "same platform-level row: removing a certificate cannot retarget a tenant's data");
        out.put(
                "JdbcSystemSettingsStore.UPDATE",
                "system_config is installation-wide and has no tenant column; SystemSettingsService.update calls"
                        + " requirePlatformAdmin() before this write, and the row is keyed by config_key alone, so it"
                        + " cannot retarget any tenant's data");
        out.put(
                "JdbcPlatformAdminStore.DELETE",
                "platform administrators are the one identity list that deliberately has no tenant column:"
                        + " the row is keyed by the account id alone, and the caller's right to remove it was checked"
                        + " against the same global list before this statement runs");
        out.put(
                "JdbcPlatformAdminStore.LOCK_GUARD",
                "the single platform_admin_guard row is installation-wide and serialises the last-admin check"
                        + " with every grant/revoke; it carries no tenant dimension by design");
        out.put(
                "JdbcCredentialRotationStore.LOCK_GUARD",
                "the single credential_rotation_guard row is installation-wide and serialises credential"
                        + " rotations, so two concurrent rotate calls cannot both pass the expected-version check"
                        + " and re-seal every row twice; a rotation moves rows of every tenant in one transaction,"
                        + " so there is no single tenant this statement could be scoped to");
        out.put(
                "JdbcMcpConfirmationStore.CONSUME",
                "the confirmation table is keyed by the token's own random jti, whose signed payload already"
                        + " binds tenant, client, tool and arguments; spending one token is a conditional delete"
                        + " by that globally unique id, so there is no tenant column to add to the predicate");
        out.put(
                "JdbcMcpConfirmationStore.SWEEP",
                "expired confirmation tokens are swept across the whole table on every remember; the rows carry"
                        + " no tenant column and the TTL is the only predicate, so cleanup is deliberately"
                        + " installation-wide rather than per tenant");
        out.put(
                "JdbcPlatformAdminStore.BUMP_VERSIONS_FOR_USER",
                "the version lives on tenant_member_rbac rows of one account across every tenant they stand"
                        + " in: the platform-admin flag is part of each of those snapshots, so a change must move"
                        + " all of them at once - there is no single tenant this statement could be scoped to");
        out.put(
                "JdbcTenantStore.UPDATE_VISIBILITY",
                "the tenant row's own listing switch; the write only ever names the id it was handed, and the"
                        + " right to flip it is checked before the statement runs (self-service ceiling or"
                        + " platform governance), so it cannot retarget another tenant's row");
        out.put(
                "JdbcTransferLedger.COLLECT",
                "the expired-row collector is deliberately fleet-wide: a row"
                        + " nobody has reported on inside the window has stopped being evidence for its own tenant too,"
                        + " and pruning per tenant would need somebody per tenant to be alive to do it (a companion rule"
                        + " is what wired this statement to a caller)");
        out.put(
                "JdbcEnrollmentCodeStore.REDEEM",
                "the digest is the capability, so whoever presents it is"
                        + " answered by the row holding it and the tenant is read out of that row rather than supplied"
                        + " by the caller - V8 added the index for exactly this lookup, and single-use-ness is enforced"
                        + " in the same WHERE");
        out.put(
                "JdbcScriptTriggerStore.CLAIM",
                "the claim is the public door's own rate limit: the caller presents a token and has no tenant to"
                        + " name, so the digest identifies the row and every condition that follows - not revoked, not"
                        + " expired, minimum interval elapsed - is read from that row. It moves only the row's own"
                        + " last-used stamp, never a row another tenant could present a different digest for");
        out.put(
                "JdbcBuildTriggerStore.CLAIM",
                "the bearer-token door's own rate limit: the caller presents a token and has no tenant to name, so"
                        + " the digest identifies the row and every condition - not revoked, not expired, interval"
                        + " elapsed - is read from that row. It moves only that row's last-used stamp");
        out.put(
                "JdbcUserStore.UPDATE_PASSWORD",
                "accounts are global while rosters are per tenant (the V3"
                        + " carve-out): who may move a credential is the use case's question, and the tenant's view of"
                        + " the same person is a separate membership row");
        out.put(
                "JdbcUserStore.UPDATE_PASSWORD_REQUIRING_ROTATION",
                "same carve-out as UPDATE_PASSWORD, with"
                        + " the flag written in the same statement so the two cannot disagree");
        out.put(
                "JdbcUserStore.REINSTATE",
                "same carve-out; the counterpart suspension is not on this list"
                        + " because its own statement carries the last-active-owner guard");
        out.put(
                "JdbcUserStore.SUSPEND_UNLESS_LAST_ACTIVE_OWNER",
                "the row it writes is the global account"
                        + " (V3's carve-out), and the tenant condition inside it is not a scope but the strand-check"
                        + " itself: it deliberately spans EVERY tenant this person is an OWNER of, because suspending"
                        + " them would strand each of those too. That is why no tenant is bound with an equals - the"
                        + " guard is allowed to refuse for a tenant the caller is not standing in, never to write for"
                        + " one (a companion rule, and SnapshotOrderProbeTest measured what a preceding count would have cost)");
        out.put(
                "JdbcLoginThrottle.DELETE_EXPIRED",
                "the throttle key is a digest of address, login name and"
                        + " tenant, so the tenant is inside the key - and the counter exists precisely for attempts"
                        + " that never resolved to a user (V4's own comment)");
        out.put(
                "JdbcLoginThrottle.DELETE_EXPIRED_ANYWHERE",
                "the global half of the same prune: it deletes only rows"
                        + " whose failure is older than the longest window any caller asks about, so it can never"
                        + " touch a counter that could still block somebody. The keys it removes are the ones"
                        + " no successful login will ever clear - random names an unauthenticated guesser made up"
                        + " - and the tenant is already inside each of those rows' digested keys");
        out.put(
                "JdbcLoginThrottle.DELETE_RESERVATION",
                "a refund deletes only the exact global failure event reserved by this request");
        out.put(
                "JdbcLoginThrottle.CLEAR_THROUGH",
                "success clears global failures through its own sequence while preserving later concurrent attempts");
        out.put(
                "JdbcLoginThrottle.DELETE_EXPIRED_GUARDS",
                "expired guard keys are global litter and cannot belong to a live tenant-scoped decision");
        out.put(
                "JdbcTerminalTicketStore.DELETE",
                "the token digest is the scope: the row was minted for one"
                        + " tenant, user and asset, and the handshake validates that binding from the row it deleted");
        out.put(
                "JdbcTerminalTicketStore.DELETE_EXPIRED",
                "ticket pruning is global by design - an expired"
                        + " ticket is worthless in every tenant, and the digest is not an address anybody can aim");
        out.put(
                "JdbcOperatorSessionRegistry.TOUCH",
                "the row is found by the token digest, which names exactly"
                        + " one session; a last-seen write has no tenant question because the row already carries it");
        out.put(
                "JdbcOperatorSessionRegistry.DELETE_BY_DIGEST",
                "logout is the digest's own act: the token is"
                        + " the capability, and the row it names is the one being ended - no tenant is consulted");
        out.put(
                "JdbcOperatorSessionRegistry.DELETE_FOR_USER",
                "suspension is a global account fact: it has to"
                        + " end every session the person holds, in every tenant they could be standing in");
        out.put(
                "JdbcOperatorSessionRegistry.DELETE_FOR_USER_EXCEPT_DIGEST",
                "adding or removing a second factor ends the account's"
                        + " other browsers while keeping the one that made the change; the digest names that one row"
                        + " and the user id is the global account, so no tenant narrows it");
        out.put(
                "JdbcOperatorSessionRegistry.DELETE_STALE",
                "the collector removes rows whose own last-seen is older than the platform's generous ceiling; an"
                        + " expired row is garbage in every tenant alike");
        out.put(
                "JdbcMfaStore.UPDATE_PENDING",
                "replacing a pending enrollment is a global per-account state change fenced by its opaque ciphertext");
        out.put(
                "JdbcMfaStore.CONFIRM",
                "confirmation writes the global registration row identified by user id and the exact pending"
                        + " ciphertext that was proved, not a tenant predicate");
        out.put(
                "JdbcMfaStore.CONSUME_STEP",
                "spending a TOTP step is a global per-account fact: the code is the same in"
                        + " every tenant, and the conditional update is what stops a concurrent replay");
        out.put(
                "JdbcMfaStore.DELETE_IF_MATCHES",
                "self-service removal deletes only the global confirmed enrollment whose ciphertext was proved");
        out.put(
                "JdbcMfaStore.DELETE",
                "removing a registration is the end of a global account fact, reached only by"
                        + " the account itself or by an OWNER whose target is checked in the use case");
        out.put(
                "JdbcOidcIdentityStore.RECORD_LOGIN",
                "the last-login stamp is evidence on the same global row, updated by the"
                        + " issuer and subject that name it rather than by a tenant the session has not entered yet");
        out.put(
                "JdbcOidcIdentityStore.UNBIND",
                "the binding row is global, keyed by user id and issuer like every other"
                        + " credential row; the tenant boundary is the use case's OWNER authorization and roster"
                        + " check (BindOidcIdentityUseCase.unbind), not a predicate on this delete");
        out.put(
                "JdbcCrossTenantInviteStore.REDEEM",
                "the claim is guarded by the row's own state (not revoked, not expired, uses remaining) and by"
                        + " the same-tenant refusal in ManageCrossTenantInvitesUseCase: the hash names the code, the"
                        + " code names both tenants, so the update cannot retarget another tenant's row");
        out.put(
                "JdbcAccountInvitationStore.REDEEM",
                "the accepting caller is not signed in and cannot name a tenant: the"
                        + " digest names the row, the row names the tenant, and the condition is unaccepted, unrevoked,"
                        + " unexpired and ACTIVE - claiming it cannot retarget any other tenant's row because the id,"
                        + " the digest and the claim all have to agree");
        out.put(
                "JdbcIpGeoStore.UPDATE",
                "the geo dataset is a platform-wide single row keyed by the fixed id 'default'; it has no tenant"
                        + " column and this update can only replace that one dataset row");
        out.put(
                "JdbcMonitorStore.PRUNE_CHECKS",
                "retention is a deployment-wide age: the statement deletes only monitor_check rows older than the"
                        + " caller's cutoff, so no tenant's live history is reachable regardless of tenant");
        out.put(
                "JdbcMetricHistoryStore.CLAIM_CLEANUP",
                "the metric cleanup lease is a single installation-wide row (V90): it names no tenant because"
                        + " the work it gates - deleting expired samples for every tenant - is deployment-wide, and the"
                        + " conditional update cannot retarget any tenant's row");
        out.put(
                "JdbcMetricHistoryStore.DELETE_RAW",
                "retention is a deployment-wide age: the statement deletes only samples older than the caller's"
                        + " cutoff, and a sample inside its window is never reachable regardless of tenant");
        out.put(
                "JdbcMetricHistoryStore.DELETE_ROLLUP",
                "the rollup half of the same age-based retention; it can only remove buckets older than the"
                        + " caller's cutoff, so no tenant's live curve is touched");
        out.put(
                "JdbcMetricHistoryStore.FINISH_CLEANUP",
                "the same installation-wide lease row: the owner condition is the lock, and the row carries no"
                        + " tenant because the cleanup is one job for the deployment");
        for (String keyed : List.of("JdbcCommandBatchStore.UPDATE_LINK", "JdbcCommandBatchStore.UPDATE_FAIL")) {
            out.put(
                    keyed,
                    "keyed by batch_id and agent_id, and the key is the scope: the batch was resolved under the"
                            + " caller's tenant before the dispatcher links or fails a target, so this write can only"
                            + " move a target row of a batch this tenant already owns");
        }
        out.put(
                "JdbcCommandBatchStore.UPDATE_CLAIM",
                "the dispatcher's lease claim is fleet-wide, the same shape as the alert lease and build cron: the"
                        + " WHERE binds the lease window (unleased or expired), the owner it writes is the lock, and a"
                        + " second instance cannot claim a batch another holds until the lease expires");
        out.put(
                "JdbcCommandBatchStore.UPDATE_RENEW_LEASE",
                "the lease renewal half of the same claim: the dispatch_owner condition is the lock, so only the"
                        + " instance that claimed the batch can extend its lease");
        for (String keyed : List.of(
                "JdbcAgentSessionTaskStore.ACK",
                "JdbcAgentSessionTaskStore.CANCEL",
                "JdbcAgentSessionTaskStore.CLAIM",
                "JdbcAgentSessionTaskStore.FAIL",
                "JdbcAgentSessionTaskStore.FAIL_WITH_DETAIL",
                "JdbcAgentSessionTaskStore.RENEW_LEASE",
                "JdbcAgentSessionTaskStore.SUCCEED")) {
            out.put(
                    keyed,
                    "keyed by the task UUID and, for owner transitions, the target instance/state: the id is minted"
                            + " from a tenant-scoped route and is never accepted from an operator, so this write cannot"
                            + " retarget another tenant's task");
        }
        for (String maintenance : List.of(
                "JdbcAgentSessionTaskStore.EXPIRE_PENDING",
                "JdbcAgentSessionTaskStore.EXPIRE_LEASED",
                "JdbcAgentSessionTaskStore.SWEEP")) {
            out.put(
                    maintenance,
                    "fleet-wide queue maintenance: only expired PENDING/LEASED rows or terminal rows older than the"
                            + " retention cutoff are reachable, so no live task can be removed");
        }
        return out;
    }

    private static Map<String, String> unscopedReads() {
        Map<String, String> out = new LinkedHashMap<>();
        // The keyring rotation is an installation-wide operation: it re-seals every tenant's sealed row in
        // one pass, which is why the statement walks mcp_server without a tenant predicate. Each row keeps
        // its own tenant, and the re-seal binds the new ciphertext to that tenant and server id, so the
        // rotation cannot move a row into another tenant's scope.
        out.put(
                "JdbcCredentialRotationStore.MCP_SERVER_ROWS",
                "the rotation walks every tenant's sealed header rows in one installation-wide pass; each row"
                        + " carries its own tenant and the re-seal binds it to that tenant and server id");
        out.put(
                "JdbcCredentialRotationStore.MCP_SERVER_COUNTS",
                "the same installation-wide walk counted by key version, for the rotation's own report");
        // V154 AI catalog: provider/model rows are installation-wide catalog data. The service refuses
        // catalog reads/writes to non-admins except for the tenant-filtered views, so these global reads
        // cannot retarget another tenant's row - the tenant boundary lives in the credential/preference
        // tables, whose statements bind tenant_id.
        out.put(
                "JdbcAiCatalogSql.FIND_PROVIDER",
                "a provider id addresses the installation-wide catalog; the service's read path requires either a"
                        + " platform administrator or the USE_AI_CHAT action, and tenant ownership is in the key row");
        out.put(
                "JdbcAiCatalogSql.LIST_PROVIDERS",
                "the catalog is shared by design; non-admins see only enabled providers and tenant state is read"
                        + " separately through the tenant-bound credential/preference statements");
        out.put(
                "JdbcAiCatalogSql.FIND_MODEL",
                "a model id addresses the shared catalog; visibility is decided by the service against the"
                        + " tenant's own preference and credential rows, not by a tenant predicate here");
        out.put(
                "JdbcAiCatalogSql.LIST_MODELS",
                "model discovery is installation-wide; the service filters by the tenant's enablement and key"
                        + " before a model is offered to a caller");
        out.put(
                "JdbcAiCatalogSql.COUNT_PROVIDER_MODELS",
                "an installation-wide reference count used by the provider-delete guard; it counts catalog rows"
                        + " and is never a tenant-facing list");
        out.put(
                "JdbcAiCatalogSql.COUNT_PROVIDER_CREDENTIALS",
                "the other installation-wide reference count for provider deletion; a key from any tenant can"
                        + " block the delete, which is why the count deliberately has no tenant predicate");
        out.put(
                "JdbcAiCatalogSql.COUNT_MODEL_PREFERENCES",
                "an installation-wide reference count used by the model-delete guard; the tenant rows it counts"
                        + " carry their own tenant_id and are never returned by this read");
        out.put(
                "JdbcBuildTriggerStore.SELECT_BY_HASH",
                "the public token door has no session and therefore no tenant to search within; the digest is the"
                        + " address and the row it resolves to carries the tenant (same shape as the script trigger)");
        out.put(
                "JdbcAgentStore.SELECT_BY_KEY",
                "identity is resolved from the key before any tenant context"
                        + " exists (AgentStore's javadoc names this as the one read in that interface that is not"
                        + " tenant scoped, and the unique index on the key is what makes the answer unambiguous)");
        out.put(
                "JdbcBuildConfigStore.SELECT_BY_ID",
                "the webhook door cannot know the tenant before it has read the configuration: the id in the"
                        + " URL is a UUID the platform minted rather than a name a caller can guess, and the"
                        + " tenant is read out of the row, then every later read and the run itself are scoped"
                        + " to it. Enrollment codes resolve the same way - the capability names the row, the"
                        + " row names the tenant");
        out.put(
                "JdbcScriptTriggerStore.SELECT_BY_HASH",
                "a trigger's public door has no session and therefore no tenant to search within: the token"
                        + " digest is the address, the row it resolves to names the tenant, and every later read"
                        + " and the run itself are scoped to that row's tenant. The digest is 256 bits minted by"
                        + " this platform, not a name a caller can aim at another tenant");
        out.put(
                "JdbcUserStore.SELECT_MEMBERSHIP_TENANT_IDS",
                "account suspension spans every tenant the person belongs to; the query loads those tenant ids"
                        + " so the write can lock them in a stable order before changing the global account status");
        out.put(
                "JdbcPermissionResolver.PLATFORM_ADMIN",
                "a platform administrator is a global identity: the lookup has no tenant column by design,"
                        + " and the answer only flips a boolean; every tenant row query in the same resolver is scoped");
        out.put(
                "JdbcRbacBootstrapStore.TENANT_IDS",
                "the startup backfill has to enumerate every tenant before it can initialize one; the query"
                        + " reads only ids, and every following write in the same store is tenant-scoped");
        out.put(
                "JdbcBuildScheduleStore.SELECT_DUE",
                "a scheduled scan is fleet-wide by design: every instance must see every tenant's due row,"
                        + " and the row carries the tenant that the claim, the start and the advance then use;"
                        + " no caller supplies or sees another tenant's schedule");
        out.put(
                "JdbcBuildRunStore.CANCELLATIONS_DUE",
                "the cancellation sweep is fleet-wide by design: every instance has to notice the runs whose"
                        + " confirmation deadline passed, and the row it writes is the tenant's own run, read"
                        + " back through the tenant-scoped claim that follows");
        out.put(
                "JdbcPipelineRunStore.SELECT_ACTIVE_RUNS",
                "the pipeline reconciliation sweep is fleet-wide by design: every instance has to see the runs"
                        + " that are still live so it can take the ones nobody holds a lease on, and every write"
                        + " that follows is fenced by the run's own tenant");
        out.put(
                "JdbcPipelineRunStore.SELECT_QUEUED_RUNS",
                "the v2 admission sweep is fleet-wide by design: queued runs are ordered by priority across"
                        + " tenants, and every subsequent claim or cancellation is fenced by the run's own tenant");
        out.put(
                "JdbcPipelineSubRunEventStore.SELECT_DUE_EVENTS",
                "the ASYNC replay sweep is fleet-wide by design: every instance must see terminal child-run"
                        + " events, while the event id, tenant id and claim token fence the row it applies");
        out.put(
                "JdbcPipelineCrossTenantRunLinkStore.SELECT_DUE",
                "the cross-tenant ASYNC replay sweep is fleet-wide by design: every instance must see terminal"
                        + " child runs, while the parent tenant, stage id and claim token fence the row it applies");
        out.put(
                "JdbcPipelineStageStore.SELECT_DUE_STAGES",
                "the stage watchdog is fleet-wide by design: a stage that timed out on another instance's"
                        + " machine still has to be noticed, and the row it closes is the tenant's own stage");
        out.put(
                "JdbcNotificationSql.SELECT_DUE_NOTIFICATIONS",
                "the notification retry sweep is fleet-wide by design: a delivery nobody sent has to be picked"
                        + " up by whichever instance is awake, and the row it advances is the tenant's own"
                        + " delivery");
        out.put(
                "JdbcPipelineRunStore.SELECT_RUNS_WITH_STAGES",
                "the run summary sweep is fleet-wide by design: it reports what the fleet is doing, and the"
                        + " stage rows it reads carry the tenant they belong to");
        out.put(
                "JdbcUserStore.SELECT_USER",
                "authentication resolves a person before a tenant is"
                        + " known, so the login lookup is global for the same reason as the key lookup - the roster is"
                        + " where the tenant comes back in");
        out.put(
                "JdbcUserStore.COUNT_USERS",
                "the bootstrap question is 'does this deployment have any account"
                        + " at all', which is a fleet-wide question by construction");
        out.put(
                "JdbcEnrollmentCodeStore.SELECT",
                "the digest is the capability, so the row is found by it and"
                        + " the tenant is read out of the row - the same carve-out as REDEEM above, and the reason the"
                        + " code never resolves a redeeming machine by name");
        out.put(
                "JdbcMfaStore.SELECT",
                "the second factor is a global account fact read before a tenant is"
                        + " chosen, the same carve-out as JdbcUserStore.SELECT_USER; a tenant predicate here would"
                        + " make enrollment depend on where the person happened to be standing");
        out.put(
                "JdbcSessionAccountStateStore.SELECT_LIVE_SESSION",
                "the session digest is the capability and the caller's account id is the other half of the same"
                        + " binding, so the row found is the one live session of the person making the request - the"
                        + " session-side carve-out already recorded for JdbcOperatorSessionRegistry.SELECT_LIVE, extended"
                        + " with the account and registration rows it joins. It is read before any tenant is chosen (the"
                        + " guards run before the authorization decision), and the join exists so the request asks the"
                        + " database once instead of three times");
        out.put(
                "JdbcUserStore.SELECT_MEMBERSHIPS",
                "which tenants a person belongs to is the question the"
                        + " tenant chooser answers, and it cannot be answered inside one tenant - the rows it returns"
                        + " are memberships, each carrying its own tenant, rather than one tenant's rows");
        out.put(
                "JdbcUserStore.SELECT_MEMBERSHIP_TENANTS",
                "the paged half of the same chooser question: the tenant ids come from the caller's own"
                        + " membership rows, so binding a tenant would be binding the answer; the page is cut on"
                        + " distinct tenants and each returned row carries its own tenant");
        out.put(
                "JdbcUserStore.SELECT_MEMBERSHIP_TENANTS_BY_NAME",
                "the name-filtered half of that chooser: the tenant comes from the caller's own membership"
                        + " rows (EXISTS against app_membership) and the display name only narrows which of them"
                        + " are listed - the account id is still the sole outer predicate, so the filter cannot"
                        + " reach a tenant the caller did not join");
        out.put(
                "JdbcUserStore.COUNT_MEMBERSHIPS_OF_BY_NAME",
                "the total for that same filtered chooser; same EXISTS shape, same argument");
        out.put(
                "JdbcTenantStore.SELECT_VISIBILITY",
                "a listing switch looked up by the tenant's own id - the login directory filters hidden"
                        + " tenants before offering them, and the platform list carries the value; the id is the"
                        + " key being read, so there is no second copy of it to bind");
        out.put(
                "JdbcUserStore.COUNT_MEMBERSHIPS_OF",
                "the exact total of that same chooser list; keyed by the account id alone because the tenants"
                        + " are the answer, not the filter");
        out.put(
                "JdbcUserStore.SELECT_MEMBERSHIP_ROLES",
                "the roles for a page of tenant ids the query above already bounded to the caller's own"
                        + " memberships; its IN list is a page filter over those ids, not a tenant supplied by the"
                        + " caller, and the answer never crosses into a tenant the caller did not join");
        out.put(
                "JdbcPlatformAdminStore.EXISTS",
                "the platform administrator identity is global by design; the account id is the whole key and"
                        + " there is no tenant column to bind");
        out.put(
                "JdbcPlatformAdminStore.USER_EXISTS",
                "app_user is the identity table, global before any tenant membership chooses a roster; this is"
                        + " the same carve-out as JdbcUserStore.SELECT_USER");
        out.put(
                "JdbcPlatformAdminStore.LIST",
                "the platform administrator list is intentionally not scoped to one tenant; seeing it is itself"
                        + " the platform-admin decision, checked before this read");
        out.put(
                "JdbcPlatformAdminStore.COUNT",
                "the last-administrator invariant counts the global platform list; a per-tenant count would"
                        + " answer a different question");
        out.put(
                "JdbcTenantStore.SELECT_ALL",
                "the platform tenant registry is global by design: the caller is a platform administrator, and"
                        + " the rows are tenant metadata rather than any tenant's business rows");
        out.put(
                "JdbcTenantStore.SELECT_NAME",
                "the tenant id is the scope itself, so a lookup by id needs no" + " second copy of it");
        out.put(
                "JdbcLoginThrottle.COUNT_WINDOW",
                "keyed by the same digest as the rows it counts, so the" + " tenant is inside the key");
        out.put(
                "JdbcTerminalTicketStore.SELECT_LIVE",
                "the digest is the capability, exactly like the"
                        + " enrollment code's: the row is found by it and the tenant/user/asset binding is read out of"
                        + " the row and checked by the handshake");
        out.put(
                "JdbcTransferLedger.SELECT_BY_ID",
                "the spool reconciler holds a transfer id and nothing else -"
                        + " the row it finds carries its tenant, and the close it enables is written back with that"
                        + " tenant, so this read answers whose the row is rather than stepping around the question");
        out.put(
                "JdbcOperatorSessionRegistry.SELECT_LIVE",
                "the token digest is the capability: the session"
                        + " filter has no tenant to bind before it knows whether the row exists, and the row it finds"
                        + " carries the tenant the session stands in");
        out.put(
                "JdbcOidcIdentityStore.SELECT_USER_ID",
                "an external sign-in resolves a person before a tenant is chosen,"
                        + " the same carve-out as JdbcUserStore.SELECT_USER and JdbcMfaStore.SELECT; the binding's"
                        + " own tenant is read from the memberships afterwards");
        out.put(
                "JdbcSystemBackupStore.SELECT",
                "backups are installation-wide; the table has no tenant column, and the platform-admin check"
                        + " sits in SystemBackupService before this read");
        out.put(
                "JdbcSystemCertificateStore.SELECT",
                "certificates are installation-wide; the platform-admin check sits in SystemCertificateService"
                        + " before this read");
        out.put(
                "JdbcSystemSettingsStore.SELECT_ALL",
                "system_config is installation-wide and has no tenant column; SystemSettingsService.list calls"
                        + " requirePlatformAdmin() before this read");
        out.put(
                "JdbcSystemSettingsStore.SELECT_VALUE",
                "the single-key read of the same installation-wide table, behind the same requirePlatformAdmin()"
                        + " in SystemSettingsService; the row is named by config_key alone");
        out.put(
                "JdbcSystemSettingsStore.COUNT_KEY",
                "the existence check inside the same platform-admin settings write; it counts rows of the"
                        + " tenant-free system_config table by config_key");
        out.put(
                "JdbcUpgradeJobStore.SELECT",
                "upgrade_job carries a nullable tenant: a platform job has none, and the fleet sweep asks for"
                        + " every job of a target. The tenant-narrowed read is a separate constant"
                        + " (BY_TARGET_TENANT); this unscoped form is reached only after requirePlatformAdmin()"
                        + " or a REVOKE_AGENT check in UpgradeJobService.list.");
        out.put(
                "JdbcUpgradeJobStore.BY_TARGET",
                "the fleet sweep's own statement: every job of a target across all tenants, reached only from"
                        + " UpgradeJobService.list after requirePlatformAdmin(). A tenant caller gets"
                        + " BY_TARGET_TENANT instead, so this constant is the platform-administrator path and"
                        + " nothing else.");
        out.put(
                "JdbcCrossTenantInviteStore.SELECT_BY_TOKEN_HASH",
                "a lookup whose key is the secret itself: only whoever holds the code can name it, the row then"
                        + " carries both tenant ids, and the conditional claim is what decides whether that holder"
                        + " may act - the same shape as the enrollment digest above");
        out.put(
                "JdbcSagaStore.SELECT",
                "the saga ledger is keyed only by the saga id, a UUID minted by the coordinator for one"
                        + " cross-service write; the id is the whole scope, the row has no tenant column, and"
                        + " callers only ever ask for the saga they are running or inspecting");
        out.put(
                "JdbcAccountInvitationStore.SELECT_BY_DIGEST",
                "the accepting caller is anonymous and cannot name a tenant, so the"
                        + " secret has to answer which tenant invited them - the same carve-out as the enrollment"
                        + " code's SELECT, and the reason REDEEM above is also tenant-free");
        for (String rows : List.of(
                "JdbcCredentialRotationStore.ASSET_ROWS",
                "JdbcCredentialRotationStore.REGISTRY_ROWS",
                "JdbcCredentialRotationStore.GIT_ROWS",
                "JdbcCredentialRotationStore.SVN_ROWS",
                "JdbcCredentialRotationStore.HOOK_ROWS",
                "JdbcCredentialRotationStore.CHANNEL_ROWS",
                "JdbcCredentialRotationStore.VARIABLE_ROWS",
                "JdbcCredentialRotationStore.PIPELINE_TRIGGER_ROWS")) {
            out.put(
                    rows,
                    "key rotation is a platform-wide operation: the platform administrator re-seals every"
                            + " tenant's rows in one transaction, so each table read is deliberately cross-tenant"
                            + " and the use case is the only caller; the statements are per table rather than a"
                            + " UNION because the trigger's version is VARCHAR and the others are integers");
        }
        out.put(
                "JdbcCommandBatchStore.SELECT_BATCH",
                "the shared batch column list: find and page append the caller's tenant_id = ? predicate to it,"
                        + " so the constant itself names no tenant while every query built from it is scoped");
        for (String keyed : List.of(
                "JdbcCommandBatchStore.SELECT_TARGETS",
                "JdbcCommandBatchStore.SELECT_TARGETS_FOR_BASE",
                "JdbcCommandBatchStore.SELECT_ACTIVE_COUNT",
                "JdbcCommandBatchStore.SELECT_PENDING")) {
            out.put(
                    keyed,
                    "keyed by batch_id, and the key is the scope: the batch row is resolved under the caller's"
                            + " tenant (find/page/requestCancel all bind tenant_id = ?) before any target statement"
                            + " runs, so a batch id belonging to another tenant is unreachable from this read");
        }
        out.put(
                "JdbcCommandBatchStore.SELECT_CLAIM_DUE",
                "the dispatcher's fairness query is fleet-wide by design, the same shape as JdbcAlertLeaseStore.DUE"
                        + " and JdbcBuildScheduleStore.SELECT_DUE: it picks which unleased batches are due across every"
                        + " tenant, then claims one batch at a time under a DB row lease; the tenant is read from the"
                        + " claimed row, not supplied by a caller");
        out.put(
                "JdbcAgentSessionTaskStore.SELECT_ONE",
                "keyed by the task UUID minted from a tenant-scoped route; the id is not an operator-supplied scope");
        out.put(
                "JdbcAgentSessionTaskStore.SELECT_DUE",
                "the owner dispatcher scans due tasks for one control-plane instance across tenants; the task row"
                        + " carries its tenant and generation, and claim/execute revalidate both");
        out.put(
                "JdbcAgentSessionTaskStore.SELECT_TERMINAL",
                "the origin dispatcher drains terminal tasks for one control-plane instance across tenants; only the"
                        + " instance holding the matching local future may complete it");
        out.put(
                "JdbcCommandBatchStore.SELECT_STALE_QUEUED",
                "the stale-queued sweep is fleet-wide for the same reason as the claim scan: it finds linked runs"
                        + " whose executor died before they started, across every tenant, and reads each row's tenant"
                        + " from the joined batch row to close it");
        for (String counts : List.of(
                "JdbcCredentialRotationStore.ASSET_COUNTS",
                "JdbcCredentialRotationStore.REGISTRY_COUNTS",
                "JdbcCredentialRotationStore.GIT_COUNTS",
                "JdbcCredentialRotationStore.SVN_COUNTS",
                "JdbcCredentialRotationStore.HOOK_COUNTS",
                "JdbcCredentialRotationStore.CHANNEL_COUNTS",
                "JdbcCredentialRotationStore.PIPELINE_TRIGGER_COUNTS",
                "JdbcCredentialRotationStore.VARIABLE_COUNTS")) {
            out.put(
                    "JdbcAlertLeaseStore.DUE",
                    "the evaluator's fairness query is fleet-wide by design: it picks which tenants are due"
                            + " across every tenant, then claims one tenant at a time");
            out.put(
                    counts,
                    "the keyring read surface is platform-wide: it reports how many rows of every tenant still"
                            + " name each key version, so the operator can decide when an old key may leave the ring");
        }
        out.put(
                "JdbcIpGeoStore.SELECT_META",
                "the geo dataset is a platform-wide single row with no tenant column, read for every instance's"
                        + " lookup-table cache and gated to platform administrators on the maintenance routes");
        out.put(
                "JdbcIpGeoStore.SELECT_CONTENT",
                "the same platform-wide dataset row by its revision: one dataset serves every tenant's audit"
                        + " view, and the content has no tenant dimension by design");
        out.put(
                "JdbcMonitorStore.SELECT_TENANTS_DUE",
                "the monitor scheduler's fairness scan is fleet-wide by design, the same shape as"
                        + " JdbcAlertLeaseStore.DUE: it picks which tenants have due items, then claims one item at a"
                        + " time with next_check_at compare-and-set before reading its tenant");
        out.put(
                "JdbcMonitorStore.SELECT_PENDING",
                "the monitor notification worker scans queued notifications across tenants, like"
                        + " JdbcNotificationSql.SELECT_DUE_NOTIFICATIONS; each row carries its own tenant and the"
                        + " settle statement is scoped by that tenant");
        out.put(
                "JdbcPipelineTriggerStore.SELECT_DUE_CRON",
                "the cron fairness scan is fleet-wide by design: it finds due triggers across tenants, then the"
                        + " scheduler claims one row with a conditional token update before reading its tenant");
        out.put(
                "JdbcPipelineApprovalStore.SELECT_DUE",
                "the approval watchdog scans expired pending gates across tenants; each decision rechecks the"
                        + " stage, run and fencing token before writing");
        out.put(
                "JdbcChainSql.CLAIM_DUE_MYSQL",
                "the MySQL claim takes due outbox events for the fleet in one transaction with FOR UPDATE SKIP"
                        + " LOCKED; each row's tenant is rechecked by the conditional token update before any"
                        + " definition or run write");
        out.put(
                "JdbcChainSql.SELECT_DUE_EVENTS",
                "the chain dispatcher scans due outbox events across tenants, then claims one event with a"
                        + " conditional token before its tenant is used for any definition or run write");
        out.put(
                "JdbcChainSql.SELECT_TERMINAL_RUNS",
                "the chain outbox repair scan is fleet-wide and keyset-paged; each run is re-read with its tenant"
                        + " before the enqueue marker or any chain event is written");
        out.put(
                "JdbcPipelineTriggerStore.SELECT_HOOK",
                "the public webhook route is keyed by a globally unique random hook id; the row it resolves carries"
                        + " the tenant used for every later check");
        out.put(
                "JdbcPipelineAdmissionStore.SELECT_QUEUE_GLOBAL",
                "platform quota administration resolves a queue id before reading its tenant; every tenant-facing"
                        + " lookup uses SELECT_QUEUE_BY_ID or SELECT_QUEUE_BY_SUBJECT");
        for (String global : List.of(
                "JdbcPipelineAdmissionStore.SELECT_QUEUE_ALL",
                "JdbcPipelineAdmissionStore.COUNT_QUEUE_ALL",
                "JdbcPipelineAdmissionStore.SELECT_POLICIES",
                "JdbcPipelineAdmissionStore.COUNT_POLICIES",
                "JdbcPipelineRunStore.COUNT_ACTIVE_RUNS_ALL",
                "JdbcPipelineRunStore.COUNT_ACTIVE_STAGES_ALL",
                "JdbcPipelineRunStore.SELECT_RUN_GLOBAL")) {
            out.put(
                    global,
                    "the platform administrator's fleet-wide queue/policy inventory, the executor's global"
                            + " admission counters, and the grant read's random run-id lookup; ManagePipelineQuotaUseCase"
                            + " checks requirePlatformAdmin before platform reads, ViewPipelineUseCase validates both"
                            + " grant mirrors before returning foreign data, and tenant callers use scoped forms");
        }
        return out;
    }

    @Test
    void everyWriteWhosePredicateNamesNoTenantIsListedHereWithAReason() {
        Map<String, String> statements = statements();
        Set<String> unscoped = new TreeSet<>();
        statements.forEach((name, sql) -> {
            if (isWrite(sql) && !predicateMentionsTenant(sql)) {
                unscoped.add(name);
            }
        });
        assertEquals(
                UNSCOPED_WRITES.keySet(),
                unscoped,
                "the set of tenant-unscoped writes moved. A new one"
                        + " is either a statement that can retarget another tenant's row - which is what the ledger's"
                        + " reopen did until that rule - or a decision that belongs here with its reason; a disappeared one"
                        + " means this account is defending a statement that no longer exists. scan=" + unscoped
                        + " account=" + UNSCOPED_WRITES.keySet());
    }

    @Test
    void theCrossTenantReadsAreNamed() {
        Set<String> reads = new TreeSet<>();
        statements().forEach((name, sql) -> {
            if (sql.strip().toUpperCase().startsWith("SELECT") && !predicateMentionsTenant(sql)) {
                reads.add(name);
            }
        });
        Set<String> named = new TreeSet<>(UNSCOPED_READS.keySet());
        assertEquals(
                named,
                reads,
                "the set of reads carrying no tenant condition moved; each one below is"
                        + " global by design (identity before scope, accounts global, the fleet-wide bootstrap"
                        + " question, a lookup whose key is the scope), and a new one has to be argued the same way."
                        + " scan=" + reads + " account=" + named);
    }

    /**
     * The other half of the same rule: a tenant-owned row cannot be created without saying whose it is. This is
     * also what makes the reopen refusal in that rule answerable at all - there is an owner on the row to
     * disagree with.
     */
    @Test
    void everyInsertIntoATenantBearingTableCarriesTheTenant() {
        List<String> missing = new ArrayList<>();
        Set<String> checked = new TreeSet<>();
        Set<String> checkedTables = new TreeSet<>();
        statements().forEach((name, sql) -> {
            String table = insertTarget(sql);
            if (table == null || !TENANT_BEARING.contains(table)) {
                return;
            }
            checked.add(name);
            checkedTables.add(table);
            if (!sql.toLowerCase().contains("tenant_id")) {
                missing.add(name + " -> " + sql);
            }
        });
        System.out.println("[scope] writes=" + UNSCOPED_WRITES.size() + " reads=" + UNSCOPED_READS.size()
                + " tenantBearingInserts=" + checked);
        assertTrue(
                missing.isEmpty(),
                "these inserts write a tenant-owned table without the tenant column:" + " " + missing);
        Set<String> expected = new TreeSet<>(TENANT_BEARING);
        expected.removeAll(UNWRITTEN_TENANT_TABLES);
        assertEquals(
                expected,
                checkedTables,
                "the scan read inserts for " + checked
                        + ", one per written tenant-bearing table expected - a table with no insert here means"
                        + " the scan is not reading every adapter class; later-batch tables are named above");
    }

    /**
     * The reflection scan reads static constants; a complete SQL literal assigned to a local variable is the
     * other way a statement can hide from it. Such a literal that names a tenant-bearing table has to carry the
     * tenant predicate too - the one exception would be a global maintenance statement, which belongs in a
     * registered constant with its reason, not inline in a method.
     */
    @Test
    void aLocalCompleteQueryLiteralStillNamesTheTenant() throws IOException {
        Pattern local = Pattern.compile(
                "(?m)^\\s*((?:(?:public|private|protected|final|static)\\s+)*)String\\s+(\\w+)\\s*=\\s*\"((?:[^\"\\\\]|\\\\.)*)\"\\s*;");
        Pattern target =
                Pattern.compile("\\b(?:FROM|INTO|UPDATE|DELETE\\s+FROM)\\s+([a-zA-Z_]\\w*)", Pattern.CASE_INSENSITIVE);
        List<String> unscoped = new ArrayList<>();
        for (String source : adapterSources()) {
            String text = Files.readString(Path.of(source));
            Matcher statement = local.matcher(text);
            while (statement.find()) {
                if (statement.group(1).contains("static")) {
                    continue;
                }
                String sql = statement.group(3);
                Matcher table = target.matcher(sql);
                if (table.find()
                        && TENANT_BEARING.contains(table.group(1))
                        && !sql.toLowerCase().contains("tenant_id")) {
                    unscoped.add(source + "#" + statement.group(2) + " -> " + table.group(1));
                }
            }
        }
        assertTrue(
                unscoped.isEmpty(),
                "these local SQL literals name a tenant-bearing table without a tenant predicate: " + unscoped
                        + " - bind tenant_id in the statement, or move a deliberate global statement into a"
                        + " registered constant with its reason");
    }

    /**
     * Both claims above are only as wide as the scan, and the scan reads named constants. This is the check
     * that the constants are the whole layer: no call hands the driver a literal, and every adapter class in
     * the built module was opened. A new adapter with an inline statement would otherwise be invisible here
     * and green in every gate.
     */
    @Test
    void theScanCannotMissAStatement() throws IOException {
        List<String> inline = new ArrayList<>();
        Map<String, String> statements = statements();
        for (String source : adapterSources()) {
            Matcher calls = Pattern.compile("jdbc\\.(update|query|queryForObject)\\s*\\(\\s*\"")
                    .matcher(Files.readString(Path.of(source)));
            while (calls.find()) {
                inline.add(source + " passes a literal straight to the driver");
            }
        }
        assertTrue(
                inline.isEmpty(),
                "these statements are not constants, so the field scan above cannot see"
                        + " them and the two sets would be quietly incomplete: " + inline);
        Set<String> classes = new TreeSet<>();
        statements.keySet().forEach(name -> classes.add(name.substring(0, name.indexOf('.'))));
        List<String> walkedAdapters = adapterClassNames().stream()
                .map(name -> name.substring(name.lastIndexOf('.') + 1))
                .toList();
        long walked = walkedAdapters.size();
        List<String> statementless = new ArrayList<>(walkedAdapters);
        statementless.removeAll(classes);
        statementless.removeAll(NO_STATEMENT_ADAPTERS.keySet());
        System.out.println(
                "[scope] adapters=" + classes + " statements=" + statements.size() + " statementless=" + statementless);
        assertTrue(
                classes.size() >= 6,
                "the scan read SQL from " + classes + "; the module has more adapters"
                        + " than that, so a class holding statements is being skipped");
        assertTrue(
                statementless.isEmpty(),
                "the walk saw adapter classes that neither contributed a statement nor were registered as"
                        + " statementless with a reason: " + statementless
                        + " - one of them may be holding an inline query nothing is claiming");
        assertTrue(
                statements.size() >= 35,
                "read " + statements.size() + " statements - below the point where"
                        + " this module's layer is described, so the instrument is reading the wrong thing");
    }

    /** An adapter's own simple name joined with a field name -> the statement, as the driver will receive it. */
    private static Map<String, String> statements() {
        Map<String, String> out = new TreeMap<>();
        for (String className : adapterClassNames()) {
            Class<?> adapter;
            try {
                adapter = Class.forName(className);
            } catch (ClassNotFoundException missing) {
                throw new AssertionError(className + " was found on disk but cannot be loaded", missing);
            }
            for (Field field : adapter.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) || field.getType() != String.class) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    if (field.get(null) instanceof String sql && isStatement(sql)) {
                        out.put(adapter.getSimpleName() + "." + field.getName(), sql.trim());
                    }
                } catch (ReflectiveOperationException unreadable) {
                    throw new AssertionError(
                            "cannot read " + adapter.getSimpleName() + "." + field.getName()
                                    + " - the scan has no view of the layer it is meant to check",
                            unreadable);
                }
            }
        }
        return out;
    }

    /** Every adapter class compiled into the JDBC module, discovered rather than listed. */
    private static List<String> adapterClassNames() {
        List<String> out = new ArrayList<>();
        for (Path root : builtClassRoots()) {
            try (var walk = Files.walk(root)) {
                walk.filter(path -> path.getFileName().toString().endsWith(".class"))
                        .filter(path -> path.getFileName().toString().startsWith("Jdbc"))
                        .filter(path -> !path.getFileName().toString().contains("$"))
                        .forEach(path -> out.add(relative(root, path)));
            } catch (IOException unreadable) {
                throw new UncheckedIOException("cannot walk " + root, unreadable);
            }
        }
        assertTrue(
                !out.isEmpty(),
                "no Jdbc* classes found under */target/classes - the module was not built"
                        + " here, so every claim in this class would be vacuous");
        return out;
    }

    private static List<String> adapterSources() {
        List<String> out = new ArrayList<>();
        try {
            for (Path path : MainSources.javaFiles()) {
                if (path.getFileName().toString().startsWith("Jdbc")) {
                    out.add(path.toString());
                }
            }
        } catch (IOException unreadable) {
            throw new UncheckedIOException("cannot walk main sources", unreadable);
        }
        assertTrue(!out.isEmpty(), "no Jdbc* sources found in the main tree");
        return out;
    }

    /** After the split the JDBC adapters live with their owning services, so every built module is a root. */
    private static List<Path> builtClassRoots() {
        Path here = Path.of(System.getProperty("user.dir"));
        List<Path> roots = new ArrayList<>();
        for (Path root : List.of(here, here.getParent() == null ? here : here.getParent())) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (var modules = Files.list(root)) {
                modules.filter(Files::isDirectory).forEach(module -> {
                    Path built = module.resolve("target").resolve("classes");
                    if (Files.isDirectory(built)) {
                        roots.add(built);
                    }
                });
            } catch (IOException unreadable) {
                throw new UncheckedIOException("cannot walk " + root, unreadable);
            }
        }
        assertTrue(
                !roots.isEmpty(),
                "no */target/classes on disk - this class compares the built layer and has nothing to read");
        return roots;
    }

    private static String relative(Path root, Path classFile) {
        return root.relativize(classFile)
                .toString()
                .replace(File.separatorChar, '.')
                .replaceAll("\\.class$", "");
    }

    private static boolean isStatement(String sql) {
        String head = sql.strip().toUpperCase();
        return head.startsWith("SELECT")
                || head.startsWith("UPDATE")
                || head.startsWith("DELETE")
                || head.startsWith("INSERT");
    }

    private static boolean isWrite(String sql) {
        String head = sql.strip().toUpperCase();
        return head.startsWith("UPDATE") || head.startsWith("DELETE");
    }

    /**
     * Scoped means the predicate binds the caller's tenant: a {@code tenant_id = ?} comparison. Mentioning the
     * column anywhere else - in a projection, or inside a subquery that only compares one tenant's id to
     * another's - is not scoping, and the last-owner guard in {@code JdbcUserStore} is the example: it names
     * {@code mine.tenant_id} deliberately across every tenant the person holds, so it is on the account below
     * rather than passing for a scoped write.
     */
    private static boolean predicateMentionsTenant(String sql) {
        return Pattern.compile("tenant_id\\s*=\\s*\\?", Pattern.CASE_INSENSITIVE)
                .matcher(sql)
                .find();
    }

    private static String insertTarget(String sql) {
        String flat = sql.replaceAll("\\s+", " ");
        if (!flat.toUpperCase().startsWith("INSERT INTO ")) {
            return null;
        }
        String rest = flat.substring("INSERT INTO ".length());
        int space = rest.indexOf(' ');
        return space < 0 ? rest : rest.substring(0, space);
    }
}

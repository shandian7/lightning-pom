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

import static com.lightningpom.core.system.SystemBackup.Status;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.ai.core.kb.KbSourceType;
import com.lightningpom.ai.core.mcp.McpServerTool;
import com.lightningpom.asset.core.agent.AgentUpgradeStatus;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.alert.AlertChannelKind;
import com.lightningpom.core.asset.AssetAuthType;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseFileRollbackState;
import com.lightningpom.core.build.BuildReleaseRollbackStatus;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.build.BuildReleaseStepKind;
import com.lightningpom.core.build.BuildReleaseStepStatus;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildType;
import com.lightningpom.core.build.RepositoryKind;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantVisibility;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.core.port.AgentSessionTaskStore;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptRunStatus;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.SessionTokens;
import com.lightningpom.core.system.UpgradeStage;
import com.lightningpom.core.system.UpgradeTarget;
import com.lightningpom.identity.controlplane.security.Argon2PasswordHasher;
import com.lightningpom.identity.core.identity.AccountPolicy;
import com.lightningpom.observability.core.alert.AlertDeliveryKind;
import com.lightningpom.observability.core.alert.AlertDeliveryStatus;
import com.lightningpom.observability.core.alert.AlertEventState;
import com.lightningpom.observability.core.alert.AlertRuleType;
import com.lightningpom.observability.core.alert.AlertSeverity;
import com.lightningpom.observability.core.alert.AlertStateValue;
import com.lightningpom.observability.core.observation.AgentMetricKind;
import com.lightningpom.pipeline.core.build.BuildReleaseFileAction;
import com.lightningpom.pipeline.core.enroll.EnrollmentCode;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelResult;
import com.lightningpom.pipeline.core.pipeline.PipelineExecutionMode;
import com.lightningpom.pipeline.core.pipeline.PipelineLogEncoding;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineTargetKind;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerKind;
import com.lightningpom.protocol.FileChunk;
import com.lightningpom.protocol.FileDirection;
import com.lightningpom.protocol.ServiceActualState;
import com.lightningpom.protocol.ServiceDesiredState;
import com.lightningpom.protocol.ServiceHealth;
import com.lightningpom.protocol.ServiceProbeKind;
import com.lightningpom.protocol.ServiceRestartPolicy;
import com.lightningpom.protocol.ServiceRunMode;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Every column that declares a width, and what keeps a write inside it.
 *
 * <p>Two earlier passes fixed three columns by naming a bound in code and comparing it with the
 * declaration, and the second then surveyed the whole schema by hand and wrote the result into the handoff as
 * prose: forty bounded columns, exactly one dialect divergence. A sentence like that goes wrong the day someone
 * adds a column, and it carries no citation to fail against. This class makes the survey itself the input: the
 * columns are enumerated from the migrations, and the only hand-written part is the reason each one is safe.
 *
 * <p>Two of those reasons are measured rather than asserted, which is the part worth defending: the digest
 * columns are proven by running the digest functions, and the three CHECK-constrained vocabularies are compared
 * against the Java enums whose names are written into them. A fourth — {@code file_transfer.state} — is
 * registered as deliberately unchecked, and the companion width rule owns that claim.
 *
 * <p>What this does <em>not</em> do is re-compare the numeric bounds with the declarations: that lives in
 * {@link RowTextWidthInventoryTest}, and the reasons below name it, so the same number is never kept in two
 * places.
 */
class BoundedColumnInventoryTest {

    private static final List<String> DIALECTS = List.of("mysql", "sqlite");

    /**
     * A floor, not a target: the scan reading fewer columns than the schema has is a broken instrument, not a
     * smaller schema.
     */
    private static final int BOUNDED_COLUMNS_FLOOR = 40;

    private static final Pattern CREATE_BLOCK = Pattern.compile("CREATE TABLE (\\w+) \\((.*?)\\n\\)", Pattern.DOTALL);
    private static final Pattern COLUMN_VARCHAR =
            Pattern.compile("^[ ]{4}`?(\\w+)`? +VARCHAR\\((\\d+)\\)", Pattern.MULTILINE);
    private static final Pattern COLUMN_TEXT =
            Pattern.compile("^[ ]{4}`?(\\w+)`? +(?:LONG|MEDIUM)?TEXT\\b", Pattern.MULTILINE);
    private static final Pattern ALTER_ADD = Pattern.compile("ALTER TABLE (\\w+)\\s+ADD COLUMN\\s+(\\w+)");
    private static final Pattern ADDED_VARCHAR = Pattern.compile("ADD COLUMN\\s+(\\w+)\\s+VARCHAR\\((\\d+)\\)");
    /**
     * How MySQL widens a column: a CHECK is not replaceable there without rebuilding the table, so a
     * migration that only needs a wider reason states it in place. The account has to read that shape too,
     * or the two engines would look as though they declared the same column at two widths.
     */
    private static final Pattern MODIFIED_VARCHAR =
            Pattern.compile("ALTER TABLE (\\w+)\\s+MODIFY COLUMN\\s+(\\w+)\\s+VARCHAR\\((\\d+)\\)");

    private static final Pattern ADDED_TEXT = Pattern.compile("ADD COLUMN\\s+(\\w+)\\s+(?:LONG|MEDIUM)?TEXT\\b");
    /**
     * Both spellings of an enumerated column: {@code CHECK (col IN (...))} and the nullable form
     * {@code CHECK (col IS NULL OR col IN (...))}. The second is how mcp_server_tool.risk_class declares its
     * domain (NULL before a reviewer picks a class), and without accepting it the account would silently miss
     * exactly the columns that allow the out-of-domain NULL.
     */
    private static final Pattern CHECK_LIST =
            Pattern.compile("CHECK \\((\\w+)(?: IS NULL OR \\1)? IN \\(([^)]*)\\)\\)");

    /** The one place the two engines are allowed to disagree about a width. */
    private static final String REGISTERED_WIDTH_DIVERGENCE = "file_transfer.cancel_requested";

    /** SQLite keeps the historical failure-policy projection; v2 values live in orchestration JSON. */
    private static final Map<String, Set<String>> REGISTERED_ENUM_PROJECTIONS =
            Map.of("pipeline_stage_definition.failure_policy", Set.of("STOP", "CONTINUE"));

    /**
     * {@code table.column} -> why a write cannot exceed the declared width. The first token names the family, so
     * the claims that are measured here can be driven off this list instead of a second copy of it; the rest of
     * the text says where a claim lives that this class cannot measure itself.
     */
    private static final Map<String, String> REASONS = reasons();

    private static Map<String, String> reasons() {
        Map<String, String> out = new LinkedHashMap<>();
        for (String column : List.of(
                "tenant.id",
                "enrollment_code.tenant_id",
                "audit_event.tenant_id",
                "audit_event.event_id",
                "agent.tenant_id",
                "agent.id",
                "agent_session_task.id",
                "agent_session_task.tenant_id",
                "agent_session_task.agent_id",
                "app_user.id",
                "app_membership.user_id",
                "app_membership.tenant_id",
                "chain_head.tenant_id",
                "file_transfer.tenant_id",
                "file_transfer.agent_id",
                "command_abort.tenant_id",
                "command_abort.agent_id",
                "asset.tenant_id",
                "asset.id",
                "docker_registry.tenant_id",
                "docker_registry.id",
                "mcp_client.tenant_id",
                "mcp_client.id",
                "kb_dataset.tenant_id",
                "kb_dataset.id",
                "kb_dataset.created_by",
                "kb_dataset.name",
                "kb_dataset.description",
                "kb_dataset.status",
                "kb_document.tenant_id",
                "kb_document.id",
                "kb_document.dataset_id",
                "kb_document.created_by",
                "ai_provider.id",
                "ai_model.id",
                "ai_model.provider_id",
                "ai_provider_credential.tenant_id",
                "ai_provider_credential.provider_id",
                "ai_tenant_model.tenant_id",
                "ai_tenant_model.model_id",
                "kb_chunk.tenant_id",
                "kb_chunk.id",
                "kb_chunk.dataset_id",
                "kb_chunk.document_id",
                "alert_channel.tenant_id",
                "alert_channel.id",
                "alert_rule.tenant_id",
                "alert_rule.id",
                "alert_rule_owner.tenant_id",
                "alert_rule_owner.rule_id",
                "alert_rule_owner.user_id",
                "alert_rule_channel.tenant_id",
                "alert_rule_channel.rule_id",
                "alert_rule_channel.channel_id",
                "alert_state.tenant_id",
                "alert_state.rule_id",
                "alert_event.id",
                "alert_event.tenant_id",
                "alert_event.rule_id",
                "alert_eval_lease.tenant_id",
                "alert_delivery.id",
                "alert_delivery.tenant_id",
                "alert_delivery.event_id",
                "alert_delivery.channel_id",
                "system_backup.id",
                "system_certificate.id",
                "git_repository.tenant_id",
                "git_repository.id",
                "build_config.tenant_id",
                "build_config.id",
                "build_config.repository_id",
                "build_hook.tenant_id",
                "build_hook.config_id",
                "build_hook_request.tenant_id",
                "build_hook_request.config_id",
                "build_run.tenant_id",
                "build_run.id",
                "build_run.config_id",
                "build_run.runner_id",
                "build_release.tenant_id",
                "build_release.id",
                "build_release.batch_id",
                "build_release.config_id",
                "build_release.run_id",
                "build_release.running_run_id",
                "build_release.target_agent_id",
                "build_release.pre_script_id",
                "build_release.post_script_id",
                "build_release_batch.tenant_id",
                "build_release_batch.id",
                "build_release_batch.config_id",
                "build_release_batch.run_id",
                "build_release_batch.running_run_id",
                "build_release_batch.pre_script_id",
                "build_release_batch.post_script_id",
                "build_schedule.tenant_id",
                "build_schedule.config_id",
                "terminal_ticket.tenant_id",
                "terminal_ticket.asset_id",
                "script.tenant_id",
                "script.id",
                "script_run.tenant_id",
                "script_run.id",
                "script_run.script_id",
                "script_run.agent_id",
                "operator_session.id",
                "operator_session.user_id",
                "operator_session.tenant_id",
                "account_invitation.id",
                "account_invitation.tenant_id",
                "account_invitation.created_by",
                "app_user_oidc.user_id",
                "pipeline_definition.id",
                "pipeline_definition.tenant_id",
                "pipeline_stage_definition.id",
                "pipeline_stage_definition.tenant_id",
                "pipeline_stage_definition.definition_id",
                "pipeline_run.id",
                "pipeline_run.tenant_id",
                "pipeline_run.definition_id",
                "pipeline_run.rerun_of",
                "pipeline_run.parent_run_id",
                "pipeline_run.root_run_id",
                "pipeline_run.parent_stage_run_id",
                "pipeline_run.chain_trigger_id",
                "pipeline_stage_run.id",
                "pipeline_stage_run.tenant_id",
                "pipeline_stage_run.run_id",
                "pipeline_stage_run.stage_definition_id",
                "pipeline_stage_run.upstream_stage_run_id",
                "pipeline_stage_run.aggregate_stage_run_id",
                "pipeline_stage_run.parent_stage_run_id",
                "pipeline_stage_run.sub_run_id",
                "pipeline_stage_run.build_run_id",
                "pipeline_stage_run.release_batch_id",
                "pipeline_stage_run.script_run_id",
                "pipeline_stage_run.notification_delivery_id",
                "pipeline_stage_run.command_run_id",
                "pipeline_stage_run.runner_id",
                "pipeline_stage_run.target_id",
                "pipeline_artifact_index.id",
                "pipeline_artifact_index.tenant_id",
                "pipeline_artifact_index.run_id",
                "pipeline_artifact_index.stage_run_id",
                "pipeline_artifact_index.build_run_id",
                "pipeline_artifact_index.config_id",
                "pipeline_artifact_index.runner_id",
                "pipeline_notification_delivery.id",
                "pipeline_notification_delivery.tenant_id",
                "pipeline_notification_delivery.stage_run_id",
                "pipeline_notification_delivery.channel_id",
                "pipeline_stage_log_chunk.id",
                "pipeline_stage_log_chunk.tenant_id",
                "pipeline_stage_log_chunk.run_id",
                "pipeline_stage_log_chunk.stage_run_id",
                "pipeline_trigger.id",
                "pipeline_trigger.tenant_id",
                "pipeline_trigger.definition_id",
                "pipeline_trigger_request.tenant_id",
                "pipeline_trigger_request.trigger_id",
                "pipeline_approval.id",
                "pipeline_approval.tenant_id",
                "pipeline_approval.stage_run_id",
                "pipeline_stage_upstream_artifact.id",
                "pipeline_stage_upstream_artifact.tenant_id",
                "pipeline_stage_upstream_artifact.run_id",
                "pipeline_stage_upstream_artifact.stage_run_id",
                "pipeline_stage_upstream_artifact.upstream_stage_run_id",
                "pipeline_stage_upstream_artifact.artifact_index_id",
                "pipeline_template.id",
                "pipeline_template.tenant_id")) {
            out.put(column, "uuid|minted from a java.util.UUID; the length is measured in this class");
        }
        for (String column : List.of(
                "enrollment_code.digest",
                "audit_event.prev_hash",
                "audit_event.hash",
                "chain_head.last_hash",
                "file_transfer.path_digest",
                "file_transfer.sha256",
                "login_failure.throttle_key",
                "login_throttle_state.throttle_key",
                "terminal_ticket.token_digest",
                "terminal_ticket.session_digest",
                "operator_session.session_digest",
                "account_invitation.digest",
                "pipeline_trigger_request.body_sha256")) {
            out.put(column, "digest|sha-256 rendered as hex; each producer is measured in this class");
        }
        out.put(
                "agent.kind",
                "enum|SubjectKind, checked against the column and its CHECK (V48): both kinds"
                        + " share the roster table and the handshake, and part ways at the frames");
        out.put(
                "agent.active_session_state",
                "enum|AgentSessionRegistry.SessionState, checked against the column and its CHECK (V115)");
        out.put(
                "agent_session_task.task_type",
                "enum|AgentSessionTaskStore.Type, checked against the column and its CHECK (V116)");
        out.put(
                "agent_session_task.state",
                "enum|AgentSessionTaskStore.State, checked against the column and its CHECK (V116)");
        out.put(
                "agent_session_task.failure_kind",
                "enum|the machine-refusal outcome vocabulary, widened by V158 with REFUSED and POLICY_UNSUPPORTED");
        out.put("app_user.identity_source", "enum|UserAccount.Origin, checked against the column and its CHECK");
        out.put("app_user.status", "enum|UserAccount.Status, checked against the column and its CHECK");
        out.put("app_membership.role", "enum|Role, checked against the column and its CHECK");
        out.put("file_transfer.direction", "enum|FileDirection, checked against the column and its CHECK");
        out.put("file_transfer.state", "enum|TransferLedger.State, checked against the column and its CHECK");
        out.put(
                "command_abort.state",
                "enum|CommandAbortStore.InstructionState, checked against the column and its CHECK");
        out.put("asset.auth_type", "enum|AssetAuthType, checked against the column and its CHECK");
        out.put("asset.name", "bound|Asset.MAX_NAME_CHARS, compared in RowTextWidthInventoryTest");
        out.put("asset.host", "bound|Asset.MAX_HOST_CHARS, compared in RowTextWidthInventoryTest");
        out.put("asset.username", "bound|Asset.MAX_USERNAME_CHARS, compared in RowTextWidthInventoryTest");
        out.put("asset.remark", "bound|Asset.MAX_REMARK_CHARS, compared in RowTextWidthInventoryTest");
        out.put(
                "asset.host_key_fingerprint",
                "bound|Asset.MAX_FINGERPRINT_CHARS, compared in" + " RowTextWidthInventoryTest");
        out.put("script.name", "bound|Script.MAX_NAME_CHARS, compared in RowTextWidthInventoryTest");
        out.put("script.description", "bound|Script.MAX_DESCRIPTION_CHARS, compared in RowTextWidthInventoryTest");
        out.put("script.kind", "enum|ScriptKind, checked against the column and its CHECK");
        out.put("script.default_args", "bound|Script.MAX_DEFAULT_ARGS_CHARS, compared in RowTextWidthInventoryTest");
        out.put(
                "script.body",
                "bound|Script.MAX_BODY_CHARS, refused in the record before the write because"
                        + " this engine's STRICT mode would otherwise truncate where SQLite accepts");
        out.put(
                "script.created_by",
                "bound|Principal.id, a 36-character UUID string in production; the column"
                        + " leaves room for a future actor shape");
        out.put(
                "script.updated_by",
                "bound|Principal.id, a 36-character UUID string in production; the column"
                        + " leaves room for a future actor shape");
        out.put(
                "script_run.command_id",
                "minted|RunScriptUseCase mints the command id as a UUID; the column"
                        + " leaves room for a future command-id shape, the same allowance command_running makes");
        out.put(
                "script_run.actor",
                "bound|Principal.id, a 36-character UUID string in production; the column"
                        + " leaves room for a future actor shape");
        out.put("script_run.status", "enum|ScriptRunStatus, checked against the column and its CHECK");
        out.put(
                "script_trigger.tenant_id",
                "uuid|the tenant id every tenant-scoped row carries; written by the trigger store");
        out.put("build_trigger.tenant_id", "uuid|the tenant id every tenant-scoped row carries; P2#17 trigger store");
        out.put("build_trigger.id", "uuid|the trigger id minted by CreateBuildTriggerUseCase");
        out.put(
                "build_trigger.config_id",
                "uuid|the build configuration the trigger starts, validated before the write");
        out.put("build_trigger.name", "bound|BuildTrigger.MAX_NAME_CHARS, refused by the record constructor");
        out.put("build_trigger.token_hash", "bound|64 hex characters of SHA-256, enforced by the CHECK");
        out.put("build_trigger.token_prefix", "bound|BuildTrigger.MAX_PREFIX_CHARS, display only");
        out.put(
                "build_trigger.created_by",
                "bound|the operator id that minted it; the door re-reads this person rights");
        out.put("script_trigger.id", "uuid|the trigger id minted by CreateScriptTriggerUseCase");
        out.put(
                "script_trigger.script_id",
                "uuid|the script row the trigger fires, validated by the use case before the row is written");
        out.put(
                "script_trigger.agent_id",
                "uuid|the one machine a trigger may target, fixed at creation so the public route cannot choose one");
        out.put(
                "script_trigger.name",
                "bound|ScriptTrigger.MAX_NAME_CHARS, refused by the record constructor before the row is written");
        out.put(
                "script_trigger.token_hash",
                "digest|ScriptTriggerTokens.digest, the SHA-256 hex of the token the public door presents");
        out.put(
                "script_trigger.token_prefix",
                "bound|ScriptTriggerTokens.prefix, eight characters; the column leaves room for a future prefix shape");
        out.put(
                "script_trigger.variables_json",
                "bound|ScriptTriggerVariables, at most 32 entries of at most 2048 characters each, refused before"
                        + " the write; TEXT because the map's total is bounded by those two counts rather than by a"
                        + " second column width");
        out.put("ai_provider.provider_code", "bound|validated provider code, at most 64 ASCII characters");
        out.put("ai_provider.name", "bound|validated provider display name, at most 128 characters");
        out.put("ai_provider.logo_key", "bound|validated logo key, at most 200 characters");
        out.put("ai_provider.base_url", "bound|non-empty absolute URI, at most 500 characters");
        out.put("ai_model.model_type", "enum|AiModelType, checked against the V154 CHECK");
        out.put(
                "ai_model.model_name",
                "bound|at most 200 characters; the catalogue row a platform administrator maintains");
        out.put("ai_model.display_name", "bound|validated model display name, at most 200 characters");
        out.put("ai_tenant_model.default_type", "bound|AiModelType when is_default=1, NULL otherwise; V154 CHECK");
        out.put("tenant_variable.tenant_id", "uuid|the tenant the variable belongs to");
        out.put(
                "tenant_variable.var_key",
                "bound|TenantVariable.MAX_KEY_CHARS, refused by the record constructor before the row is written");
        out.put(
                "tenant_variable.plain_value",
                "bound|TenantVariable.MAX_VALUE_CHARS, refused by the record constructor before the row is written");
        out.put(
                "tenant_variable.sealed_value",
                "bound|TenantVariableCipher's envelope: TEXT in both dialects, because the ciphertext length is the"
                        + " envelope format's business rather than a column this record can measure");
        out.put(
                "tenant_variable.created_by",
                "bound|Principal.id, a 36-character UUID string in production; the column"
                        + " leaves room for a future actor shape");
        out.put(
                "tenant_variable.updated_by",
                "bound|Principal.id, a 36-character UUID string in production; the column"
                        + " leaves room for a future actor shape");
        out.put(
                "script_trigger.created_by",
                "bound|Principal.id, a 36-character UUID string in production; the column"
                        + " leaves room for a future actor shape");
        out.put(
                "asset.created_by",
                "bound|Principal.id, a 36-character UUID string in production; the column"
                        + " leaves room for a future actor shape");
        out.put(
                "asset.updated_by",
                "bound|Principal.id, a 36-character UUID string in production; the column"
                        + " leaves room for a future actor shape");
        out.put(
                "asset.secret_ciphertext",
                "bound|AesGcmAssetSecretCipher's v1: envelope; TEXT in both dialects,"
                        + " as the column carries the variable-length nonce and ciphertext");
        out.put(
                "terminal_ticket.user_id",
                "bound|Principal.id, a 36-character UUID string in production; the"
                        + " column leaves room for a future actor shape");
        out.put(
                "tenant.display_name",
                "bound|AccountPolicy.MAX_DISPLAY_NAME_CHARS, compared in" + " RowTextWidthInventoryTest");
        out.put(
                "tenant.visibility",
                "enum|TenantVisibility, checked against the column's CHECK: PUBLIC or HIDDEN - HIDDEN only"
                        + " keeps the tenant off the pre-sign-in directory; sign-in by id still admits it");
        out.put(
                "app_user.display_name",
                "bound|AccountPolicy.MAX_DISPLAY_NAME_CHARS, compared in" + " RowTextWidthInventoryTest");
        out.put(
                "account_invitation.display_name",
                "bound|AccountPolicy.MAX_DISPLAY_NAME_CHARS, checked by"
                        + " CreateInvitationUseCase before the row is written and compared in"
                        + " RowTextWidthInventoryTest");
        out.put(
                "app_user_mfa.user_id",
                "bound|Principal.id, a 36-character UUID string in production; the"
                        + " column leaves room for a future actor shape, like every other user-id column");
        out.put(
                "app_user_mfa.secret_ciphertext",
                "bound|AesGcmMfaSecretCipher's v1: envelope; the column carries a"
                        + " variable-length nonce and ciphertext, and 512 is the same headroom the asset secret"
                        + " column takes for the identical shape");
        out.put(
                "app_user_oidc.issuer",
                "bound|the configured discovery issuer, refused above 255 characters by OidcIdentity before"
                        + " anything is written - the same ceiling the OIDC discovery document names");
        out.put(
                "app_user_oidc.subject",
                "bound|the ID Token's sub claim, refused above 255 characters by OidcIdentity before anything"
                        + " is written; the claim is the issuer's stable identifier for the person");
        out.put(
                "app_user_oidc.email",
                "bound|RFC 5321's 320-character forward-path ceiling, refused by OidcIdentity; the column is"
                        + " evidence of the address seen, never a matching input after the first sign-in");
        out.put(
                "enrollment_code.agent_name",
                "bound|AgentRecord.MAX_NAME_CHARS, compared in" + " RowTextWidthInventoryTest");
        out.put("agent.name", "bound|AgentRecord.MAX_NAME_CHARS, compared in RowTextWidthInventoryTest");
        out.put(
                "build_config.name",
                "bound|BuildConfig.MAX_NAME_CHARS, refused by the record's canonical constructor before"
                        + " anything is written; the same bound the script name takes");
        out.put(
                "build_config.branch",
                "bound|BuildConfig.MAX_BRANCH_CHARS and the ref charset, refused by the record before"
                        + " anything is written - a ref is a clone argument, not free text");
        out.put(
                "build_config.artifact_paths",
                "bound|newline-joined declared paths, each at most BuildConfig.MAX_ARTIFACT_PATH_CHARS"
                        + " and at most MAX_ARTIFACT_PATHS of them, traversal refused, by the record");
        out.put(
                "build_config.build_command",
                "bound|BuildConfig.MAX_COMMAND_CHARS, the same ceiling the script body takes, refused by"
                        + " the record before anything is written");
        out.put(
                "build_config.build_type",
                "enum|BuildType, checked against the column and its CHECK (V53): a configuration is either a"
                        + " shell build or a container build, and a third value would be an executor nobody wrote");
        out.put(
                "build_config.dockerfile",
                "bound|BuildConfig.MAX_DOCKERFILE_CHARS, relative and traversal-free, null for a shell build;"
                        + " the record refuses the path the runner would join to its workspace");
        out.put(
                "build_config.image_tag",
                "bound|BuildConfig.MAX_IMAGE_TAG_CHARS, a lower-case Docker reference with an optional tag,"
                        + " null for a shell build; the record refuses anything the engine could not tag");
        out.put(
                "build_run.status",
                "enum|BuildRunStatus, checked against the column and its CHECK (V51, widened by V56 for the"
                        + " up-to-date terminal): the six states are the state machine, and a value outside them would"
                        + " be a row no reader can place");
        out.put(
                "build_release.status",
                "enum|BuildReleaseStatus, checked against the column and its CHECK (V57): a release is running"
                        + " or it has ended well or badly, and a fourth value would be a row no reader can place");
        out.put(
                "build_release.root_id",
                "bound|BuildRelease.MAX_ROOT_CHARS, refused by the record before anything is written; the id is"
                        + " one the target agent itself configured and travels on the file wire");
        out.put(
                "build_release.target_path",
                "bound|BuildRelease.MAX_TARGET_PATH_CHARS, refused by the record before anything is written -"
                        + " relative, traversal-free and without a trailing slash, the same shape the agent's"
                        + " FileRoots enforces on the far end");
        out.put(
                "build_release.requested_by",
                "bound|caller.id() at StartBuildReleaseUseCase, a UUID string; the id column's family measures"
                        + " the same shape, and the column leaves room for a future actor shape");
        out.put(
                "build_release.failure_reason",
                "bound|BuildRelease's platform codes (NOT_SUCCEEDED, RUNNER_LOST, MANIFEST_MISSING,"
                        + " MANIFEST_INVALID, PULL_FAILED, PUSH_FAILED, PRE_SCRIPT_FAILED, POST_SCRIPT_FAILED,"
                        + " TARGET_UNREACHABLE, INTERNAL), each at most the column's width by construction; the code"
                        + " is a word, not free text");
        out.put(
                "build_release.failure_detail",
                "bound|BuildRelease.MAX_DETAIL_CHARS, clipped by FinishBuildReleaseUseCase before the write and"
                        + " refused by the record above that width; the sentence is the operator's explanation, the"
                        + " code is what the console branches on");
        out.put(
                "build_release_batch.status",
                "enum|BuildReleaseBatchStatus, checked against the column and its CHECK (V58): the batch is running,"
                        + " all targets succeeded, some did, or all failed; a value outside those four would be a row"
                        + " the console cannot place");
        out.put(
                "build_release_batch.requested_by",
                "bound|caller.id() at StartBuildReleaseUseCase, a UUID string; the id column's family measures"
                        + " the same shape, and the column leaves room for a future actor shape");
        out.put(
                "build_release_batch.failure_reason",
                "bound|BuildReleaseBatch's platform codes (TARGETS_FAILED and the shared target codes), each at"
                        + " most the column's width by construction; the code is a word, not free text");
        out.put(
                "build_release_batch.failure_detail",
                "bound|BuildReleaseBatch.MAX_DETAIL_CHARS, clipped by FinishBuildReleaseUseCase before the write and"
                        + " refused by the record above that width; the sentence is the operator's explanation");
        out.put(
                "build_release_file.tenant_id",
                "uuid|the rollback capture runs under the caller's tenant, the same 36-character shape measured here");
        out.put(
                "build_release_file.id",
                "uuid|BuildReleaseRunner mints one id per captured file, the same java.util.UUID string measured here");
        out.put(
                "build_release_file.batch_id",
                "uuid|the release batch the capture belongs to; the record takes the same UUID string");
        out.put(
                "build_release_file.target_id",
                "uuid|the target row the file was captured on; the record takes the same UUID string");
        out.put(
                "build_release_file.relative_path",
                "bound|BuildReleaseFile.MAX_RELATIVE_PATH_CHARS, refused by the record before the write -"
                        + " relative, traversal-free and without empty or '.' segments, the same shape the"
                        + " agent's FileRoots enforces on the far end");
        out.put(
                "build_release_file.file_action",
                "enum|BuildReleaseFileAction, checked against the column and its CHECK (V88): a file was either"
                        + " created by the release or replaced by it, and a third value would be a rollback that"
                        + " cannot decide whether to push or delete");
        out.put(
                "build_release_file.old_sha256",
                "bound|BuildReleaseFile.MAX_SHA256_CHARS, refused by the record for a replaced file; a created"
                        + " file carries null, which the CHECK also states");
        out.put(
                "build_release_file.backup_path",
                "bound|BuildReleaseFile.MAX_BACKUP_PATH_CHARS, refused by the record and resolved by the spool"
                        + " store against its release ground; a created file carries null");
        out.put(
                "build_release_file.rollback_state",
                "enum|BuildReleaseFileRollbackState, checked against the column and its CHECK (V88): pending,"
                        + " rolled back or failed, and the record carries the time for the two terminal values");
        out.put(
                "build_release_rollback.tenant_id",
                "uuid|the rollback is filed under the caller's tenant, the same 36-character shape measured here");
        out.put(
                "build_release_rollback.id",
                "uuid|RollbackBuildReleaseUseCase mints one id per attempt, the same java.util.UUID string measured here");
        out.put(
                "build_release_rollback.batch_id",
                "uuid|the release the rollback undoes; the record takes the same UUID string");
        out.put(
                "build_release_rollback.running_batch_id",
                "uuid|null while no rollback runs, the batch id while one does; the unique index over"
                        + " (tenant_id, running_batch_id) is the one-at-a-time claim");
        out.put(
                "build_release_rollback.status",
                "enum|BuildReleaseRollbackStatus, checked against the column and its CHECK (V88): running,"
                        + " succeeded, partial or failed, and the record's counts have to agree with the state");
        out.put(
                "build_release_rollback.requested_by",
                "bound|BuildReleaseRollback.MAX_REQUESTED_BY_CHARS, refused by the record; caller.id() is a UUID"
                        + " string, and the column leaves room for a future actor shape");
        out.put(
                "build_release_rollback.failure_reason",
                "bound|the platform's one batch code (TARGETS_FAILED), a word by construction; the record refuses"
                        + " a blank actor but the code is written by the runner");
        out.put(
                "build_release_rollback.failure_detail",
                "bound|BuildReleaseRollback.MAX_DETAIL_CHARS, the runner's bounded summary of how many targets"
                        + " could not be taken back; the code is what the console branches on");
        out.put(
                "build_release_rollback_target.tenant_id",
                "uuid|the rollback's tenant, copied into the target association by JdbcBuildReleaseRollbackStore");
        out.put(
                "build_release_rollback_target.rollback_id",
                "uuid|RollbackBuildReleaseUseCase mints one id per attempt, the same java.util.UUID string measured here");
        out.put(
                "build_release_rollback_target.target_id",
                "uuid|the selected BuildRelease id, validated by the use case and persisted by the rollback store");
        out.put(
                "agent_metric_sample.tenant_id",
                "uuid|the session that received the sample supplies its tenant, the same 36-character shape measured here");
        out.put(
                "agent_metric_sample.id",
                "uuid|JdbcMetricHistoryStore mints one id per append, the same java.util.UUID string measured here");
        out.put(
                "agent_metric_sample.agent_id",
                "uuid|the authenticated session's AgentId, the same 36-character shape measured here");
        out.put(
                "agent_metric_rollup.tenant_id",
                "uuid|the sample's tenant, carried into the bucket row by the same writer");
        out.put(
                "agent_metric_rollup.agent_id",
                "uuid|the sample's machine id, carried into the bucket row by the same writer");
        out.put(
                "agent_metric_rollup.metric",
                "enum|AgentMetricKind, checked against the column and its CHECK (V89): a bucket is one of the seven"
                        + " named metrics, and a value outside them would be a row the history chart cannot label");
        out.put(
                "agent_metric_cleanup.id",
                "bound|the one literal this table is seeded with ('metrics'), refused by no code path because"
                        + " no code inserts a second row; the primary key is the row's identity");
        out.put(
                "agent_metric_cleanup.lease_owner",
                "bound|an instance's UUID string from MetricHistoryCleanupScheduler, at most 36 characters against"
                        + " the column's 64; null while no cleanup is running");
        out.put(
                "build_release_step.tenant_id",
                "uuid|minted by StartBuildReleaseUseCase from the caller's tenant, the same 36-character shape"
                        + " measured in this class");
        out.put(
                "build_release_step.batch_id",
                "uuid|StartBuildReleaseUseCase mints one batch id per request; the record and the column take the"
                        + " same java.util.UUID string measured in this class");
        out.put(
                "build_release_step.target_id",
                "uuid|StartBuildReleaseUseCase mints one target id per row and the orchestrator copies it; null is"
                        + " the shared pull, which names no target");
        out.put(
                "build_release_step.step",
                "enum|BuildReleaseStepKind, checked against the column and its CHECK (V59, widened by V88): the seven named points"
                        + " are the log's vocabulary, and a value outside them would be a line the console cannot label");
        out.put(
                "build_release_step.status",
                "enum|BuildReleaseStepStatus, checked against the column and its CHECK (V59): a step is written when"
                        + " it ends, and SKIPPED says a script was configured away rather than failed");
        out.put(
                "build_release_step.detail",
                "bound|BuildReleaseStep.MAX_DETAIL_CHARS, clipped by BuildReleaseRunner before the record is built;"
                        + " the text names exit codes, output digests and artifact sizes, never the output itself");
        out.put(
                "build_hook.updated_by",
                "composition|caller.id() at ConfigureBuildHookUseCase, a UUID string; the id column's family"
                        + " measures the same shape");
        out.put(
                "build_hook.secret_ciphertext",
                "bound|AesGcmBox's v1 envelope around the base64 hook secret; TEXT in both dialects, the"
                        + " same variable-length nonce and ciphertext the git and registry secret columns carry");
        out.put(
                "build_hook_request.idempotency_key",
                "bound|'hook:' plus a SHA-256 hex digest, built at BuildHookReceiverController.idempotencyKey;"
                        + " 128 leaves room for the prefix and a future digest change, and the primary key"
                        + " measures the same shape");
        out.put(
                "build_hook_request.body_sha256",
                "bound|HexFormat of a SHA-256 digest at BuildHookReceiverController.sha256, 64 characters by"
                        + " construction; the CHECK constraint states the same width");
        out.put(
                "build_run.requested_by",
                "bound|caller.id() at StartBuildRunUseCase, a UUID string; the id column's family measures the"
                        + " same shape");
        out.put(
                "build_run.failure_reason",
                "bound|the platform's reason codes (BUSY, CANCELLED, TIMED_OUT, GIT_FAILED, RUNNER_LOST...),"
                        + " each at most the column's width by construction; the code is a word, not free text");
        out.put(
                "build_run.commit_sha",
                "bound|git rev-parse HEAD prints 40 or 64 lower-case hex characters, and BuildEnd refuses any"
                        + " other shape before the recorder writes the row (V56), so the column's 64 is the widest"
                        + " object name git can emit");
        out.put(
                "build_config.schedule_cron",
                "bound|CronSchedule refuses an expression longer than its MAX_CHARS before the record is"
                        + " stored, and the same parser decides the fire times, so the column never carries text the"
                        + " scheduler could not read");
        out.put(
                "build_schedule.lease_owner",
                "composition|UUID.randomUUID().toString() at BuildCronScheduler, the same 36-character shape"
                        + " every id column in this file carries; a lease owner is an instance identity, not a name");
        out.put(
                "build_config.created_by",
                "composition|caller.id() at CreateBuildConfigUseCase, a UUID string; the id column's family"
                        + " measures the same shape");
        out.put(
                "build_config.updated_by",
                "composition|caller.id() at UpdateBuildConfigUseCase, a UUID string; the id column's family"
                        + " measures the same shape");
        out.put(
                "git_repository.url",
                "bound|GitUrls.MAX_CHARS, refused by GitUrls.require before anything is"
                        + " written; the host inside the url is lower-cased, so the ceiling is on the normalized form");
        out.put(
                "git_repository.username",
                "bound|GitCredentials.MAX_USERNAME_CHARS, refused by the record constructor before anything is"
                        + " sealed - the same constructor bounds the password and private key secrets, whose"
                        + " encrypted form is what this column actually carries");
        out.put(
                "git_repository.kind",
                "enum|RepositoryKind, parsed by RepositoryKind.parse before anything is written; V91's CHECK"
                        + " holds the same GIT/SVN set and the enum check below compares both dialects");
        out.put(
                "git_repository.svn_url",
                "bound|SvnUrls.MAX_CHARS, refused by SvnUrls.require before anything is written; the host inside"
                        + " the url is lower-cased, so the ceiling is on the normalized form");
        out.put(
                "git_repository.svn_username",
                "bound|GitCredentials.MAX_USERNAME_CHARS, refused by the credentials record before anything is"
                        + " sealed - the same constructor the git username uses");
        out.put(
                "git_repository.svn_secret_ciphertext",
                "bound|AesGcmBox's v1: envelope; this column carries the same variable-length nonce and ciphertext"
                        + " as git_repository.secret_ciphertext, for the same reason");
        out.put(
                "git_repository.svn_trust_anchor",
                "bound|GitRepository.MAX_TRUST_ANCHOR_CHARS, refused by the record constructor before the row is"
                        + " written; null when the operator did not configure one");
        out.put(
                "service_definition.tenant_id",
                "uuid|the tenant id every control-plane row carries; written by the service store");
        out.put("service_definition.id", "uuid|the service id minted by the control-plane service store");
        out.put(
                "service_definition.agent_id",
                "uuid|the agent id the definition targets, parsed before the row is written in the service store");
        out.put(
                "service_definition.name",
                "bound|ServiceDefinitionPayload.MAX_NAME_CHARS, refused by the frame and to be refused by the service store write");
        out.put(
                "service_definition.run_mode",
                "enum|ServiceRunMode, parsed by the frame and V93's CHECK; JAR/FILE/SCRIPT");
        out.put(
                "service_definition.main_class",
                "bound|ServiceDefinitionPayload.MAX_CLASS_CHARS, refused by the frame before the row exists");
        out.put(
                "service_definition.jvm_args",
                "bound|ServiceDefinitionPayload.MAX_JVM_ARGS_CHARS, refused by the frame before the row exists");
        out.put(
                "service_definition.args",
                "bound|ServiceDefinitionPayload.MAX_ARGS_CHARS, refused by the frame before the row exists");
        out.put(
                "service_definition.command",
                "bound|ServiceDefinitionPayload.MAX_COMMAND_CHARS, refused by the frame before the row exists");
        out.put(
                "service_definition.script_id",
                "uuid|the script row a SCRIPT definition names, validated by the frame and the service store");
        out.put(
                "service_definition.working_directory",
                "bound|ServiceDefinitionPayload.MAX_WORKING_DIRECTORY_CHARS, refused by the frame before the row exists");
        out.put(
                "service_definition.environment_ciphertext",
                "bound|AesGcmBox's v1: envelope, the same variable-length shape every environment/secret column takes");
        out.put(
                "service_definition.restart_policy",
                "enum|ServiceRestartPolicy, parsed by the frame and V93's CHECK; ON_FAILURE/ALWAYS/NEVER");
        out.put(
                "service_definition.probe_kind",
                "enum|ServiceProbeKind, parsed by the frame and V97's CHECK; NONE/TCP/HTTP");
        out.put(
                "service_definition.probe_path",
                "bound|ServiceProbe.MAX_PATH_CHARS, refused by the record before the row exists; null for"
                        + " NONE and TCP");
        out.put(
                "service_runtime.health",
                "enum|ServiceHealth, parsed by the frame and V97's CHECK; UNKNOWN/HEALTHY/UNHEALTHY");
        out.put(
                "service_runtime.probe_error",
                "bound|ServiceRuntimeReport.MAX_LAST_ERROR_CHARS, refused by the frame before the row exists");
        out.put(
                "service_definition.created_by",
                "uuid|the caller id the service store records, a UUID string like every other created_by");
        out.put(
                "service_definition.updated_by",
                "uuid|the caller id the service store records, a UUID string like every other updated_by");
        out.put(
                "service_runtime.tenant_id",
                "uuid|the tenant id every runtime mirror row carries; written by the service store");
        out.put(
                "service_runtime.service_id",
                "uuid|the service id the report names, parsed by ServiceRuntimeReport before it reaches the row");
        out.put(
                "service_runtime.agent_id",
                "uuid|the reporting agent id, parsed by ServiceRuntimeReport before it reaches the row");
        out.put(
                "service_runtime.desired_state",
                "enum|ServiceDesiredState, parsed by the frame and V93's CHECK; RUNNING/STOPPED");
        out.put(
                "service_runtime.actual_state",
                "enum|ServiceActualState, parsed by the frame and V93's CHECK; five observed states");
        out.put(
                "service_runtime.crash_timestamps",
                "bound|ServiceRuntimeReport.MAX_CRASH_TIMESTAMPS, the frame refuses more before the JSON reaches the row");
        out.put(
                "service_runtime.last_error",
                "bound|ServiceRuntimeReport.MAX_LAST_ERROR_CHARS, refused by the frame before the row exists");
        out.put(
                "git_repository.svn_depth",
                "enum|the four SVN checkout depths (empty/files/immediates/infinity), parsed by GitRepository before"
                        + " anything is written; null is the old/infinity shape and V92's CHECK holds the set");
        out.put(
                "git_repository.created_by",
                "composition|caller.id() at CreateGitRepositoryUseCase, a UUID string; the id column's family"
                        + " measures the same shape");
        out.put(
                "git_repository.secret_ciphertext",
                "bound|AesGcmBox's v1: envelope; the column carries a variable-length nonce and ciphertext, the"
                        + " same headroom the asset, MFA and registry secret columns take for the identical shape");
        out.put(
                "docker_registry.host",
                "bound|DockerRegistryHosts.MAX_CHARS, refused by DockerRegistryHosts.require before anything is"
                        + " written; the host is lower-cased, so the ceiling is on the normalized form");
        out.put(
                "docker_registry.username",
                "bound|DockerRegistryCredentials.MAX_USERNAME_CHARS, refused by the record constructor before"
                        + " anything is sealed - the same constructor bounds the secret, whose encrypted form is"
                        + " what this column actually carries");
        out.put(
                "docker_registry.created_by",
                "composition|caller.id() at CreateDockerRegistryUseCase, a UUID string; the id column's family"
                        + " measures the same shape");
        out.put(
                "docker_registry.secret_ciphertext",
                "bound|AesGcmBox's v1: envelope; the column carries a variable-length nonce and ciphertext, the"
                        + " same headroom the asset and MFA secret columns take for the identical shape");
        out.put("mcp_client.role", "enum|Role");
        out.put(
                "mcp_client.client_id",
                "bound|McpToken's client-id rule is 1-32 lowercase letters, digits or dashes; the service calls it"
                        + " before the token is minted");
        out.put(
                "mcp_client.name",
                "bound|McpClientService.register refuses a blank name or one longer than 128 before the row exists");
        out.put(
                "mcp_client.token_prefix",
                "bound|McpClientService keeps at most the first 12 characters of the token, and the token itself is"
                        + " at least that long");
        out.put(
                "mcp_client.token_sha256",
                "digest|SHA-256 hex of the token, 64 characters by construction; the column's width is the digest's");
        out.put(
                "mcp_client.token_ciphertext",
                "bound|AesGcmBox's v1: envelope with the tenant/client id as AAD; the same headroom the asset, MFA"
                        + " and registry secret columns take for the identical shape");
        out.put(
                "mcp_client.created_by",
                "composition|caller.id() at McpClientService.register, a UUID string; the id column's family"
                        + " measures the same shape");
        out.put("mcp_server.tenant_id", "uuid|the tenant the outbound server belongs to; the id family measures 36");
        out.put("mcp_server.id", "uuid|McpServerService.create mints the server UUID with UUID.randomUUID()");
        out.put(
                "mcp_server.name",
                "bound|McpServerService.validate refuses a blank name or one longer than 128 before the row exists");
        out.put(
                "mcp_server.description",
                "bound|McpServerService.validate refuses a description longer than 500 before the row exists");
        out.put(
                "mcp_server.transport",
                "enum|the P0 transport vocabulary is the single value STREAMABLE; the CHECK fixes it");
        out.put(
                "mcp_server.url",
                "bound|McpNetworkGuard validates the absolute URL against max-url-length (1000) and rejects"
                        + " userinfo, query and fragment before the row exists");
        out.put(
                "mcp_server.headers_ciphertext",
                "bound|AesGcmBox's v1 envelope of the Header JSON; McpHeaderPolicy caps that JSON at"
                        + " max-header-json-bytes (16 KiB), the same headroom the other secret columns take");
        out.put(
                "mcp_server.created_by",
                "composition|caller.id() at McpServerService.create, a UUID string; the id column's family"
                        + " measures the same shape");
        out.put(
                "mcp_server.updated_by",
                "composition|caller.id() at McpServerService.update, a UUID string; the id column's family"
                        + " measures the same shape");
        out.put(
                "mcp_server_tool.tenant_id",
                "uuid|the tool row repeats the tenant of its server; the id family measures 36");
        out.put("mcp_server_tool.server_id", "uuid|foreign key to mcp_server.id, cascaded on delete");
        out.put(
                "mcp_server_tool.id",
                "uuid|the stable review UUID, retained across re-discovery of the same tool name");
        out.put(
                "mcp_server_tool.tool_name",
                "bound|McpToolCatalogService.sync refuses a blank name or one longer than 128, and enforces"
                        + " uniqueness within the server");
        out.put(
                "mcp_server_tool.description",
                "bound|part of the complete tool definition whose serialized size McpToolCatalogService.sync"
                        + " caps at max-tool-definition-bytes before any row is written");
        out.put(
                "mcp_server_tool.input_schema",
                "bound|part of the complete tool definition capped at max-tool-definition-bytes by the sync");
        out.put(
                "mcp_server_tool.definition_json",
                "bound|McpToolCatalogService.sync serializes the whole tool object and refuses the sync when"
                        + " it exceeds max-tool-definition-bytes (64 KiB)");
        out.put(
                "mcp_server_tool.annotations_json",
                "bound|part of the complete tool definition capped at max-tool-definition-bytes by the sync");
        out.put(
                "mcp_server_tool.approved_by",
                "composition|caller.id() at review time when the decision is APPROVED, otherwise NULL");
        out.put("mcp_server_tool.review_status", "enum|McpServerTool.ReviewStatus");
        out.put("mcp_server_tool.risk_class", "enum|McpServerTool.RiskClass");
        out.put("kb_dataset.status", "enum|KbDatasetStatus ACTIVE/ARCHIVED");
        out.put("kb_dataset.name", "bound|KbService dataset validation refuses a blank name or one longer than 200");
        out.put("kb_dataset.description", "bound|KbService dataset validation refuses a description longer than 500");
        out.put("kb_document.source_type", "enum|KbSourceType");
        out.put(
                "kb_document.title",
                "bound|KbService.ingest refuses a blank title or one longer than 200 before the row exists");
        out.put(
                "kb_document.source_ref",
                "bound|KbService.ingest refuses a source reference longer than 200 before the row exists");
        out.put(
                "kb_chunk.heading",
                "bound|KbEmbedding.split takes a heading from a title (at most 200) or a heading line (at most 40)");
        out.put(
                "kb_chunk.content",
                "bound|KbEmbedding.split emits chunks of at most 600 characters; the column carries exactly that text");
        out.put(
                "kb_chunk.embedding",
                "bound|KbEmbedder.dimensions() is 256 and every implementation refuses a different width;"
                        + " PostgreSQL stores vector(256), MySQL/SQLite the same fixed-length JSON array");
        out.put(
                "alert_channel.name",
                "bound|AlertChannelNames.MAX_CHARS, refused before anything is sealed; names are unique per tenant");
        out.put("alert_channel.kind", "enum|AlertChannelKind");
        out.put(
                "alert_channel.provider",
                "enum|the channel provider vocabulary GENERIC/DINGTALK/WECOM; NULL exactly on EMAIL channels");
        out.put(
                "alert_channel.endpoint_hint",
                "bound|AlertChannelConfig's endpointHint: a host of at most 253 characters plus an optional"
                        + " colon and port, so 300 is the declared headroom");
        out.put(
                "alert_channel.config_ciphertext",
                "bound|AesGcmBox's A1 envelope over the typed config; the column carries a variable-length nonce"
                        + " and ciphertext, the same headroom the registry and hook secrets take");
        out.put(
                "alert_channel.created_by",
                "composition|caller.id() at CreateAlertChannelUseCase, a UUID string; the id column's family"
                        + " measures the same shape");
        out.put(
                "alert_channel.updated_by",
                "composition|caller.id() at UpdateAlertChannelUseCase, a UUID string; the id column's family"
                        + " measures the same shape");
        out.put(
                "alert_rule.name",
                "bound|AlertRuleNames.MAX_CHARS, refused before anything is written; names are unique per tenant");
        out.put("alert_rule.rule_type", "enum|AlertRuleType");
        out.put("alert_rule.severity", "enum|AlertSeverity");
        out.put(
                "alert_rule.params_json",
                "bound|AlertRuleParamsCodec's compact fields: six rule types carry at most four integers,"
                        + " SERVICE_FAILED carries none, and the 512-character column is far above the longest encoding");
        out.put(
                "alert_rule.created_by",
                "composition|caller.id() at CreateAlertRuleUseCase, a UUID string; the id column's family"
                        + " measures the same shape");
        out.put(
                "alert_rule.updated_by",
                "composition|caller.id() at UpdateAlertRuleUseCase, a UUID string; the id column's family"
                        + " measures the same shape");
        out.put("alert_state.state", "enum|AlertStateValue");
        out.put(
                "alert_state.target_key",
                "bound|the evaluator's target ids are UUID strings (agents, configurations, batches) or transfer"
                        + " ids; 64 characters is the widest of them");
        out.put("alert_state.last_value", "bound|a decimal count or a state name, bounded by the evaluator at 128");
        out.put("alert_state.last_threshold", "bound|a decimal count or a window label, bounded at 128");
        out.put(
                "alert_state.last_evaluator",
                "composition|the scheduled scan's owner UUID, the same shape as the id columns");
        out.put("alert_event.state", "enum|AlertEventState");
        out.put("alert_event.target_key", "bound|the same target ids the state row carries, at most 64 characters");
        out.put("alert_event.value", "bound|a decimal count or a state name, bounded by the evaluator at 128");
        out.put("alert_event.threshold", "bound|a decimal count or a window label, bounded at 128");
        out.put(
                "alert_event.evaluator_instance",
                "composition|the scheduled scan's owner UUID, the same shape as the id columns");
        out.put(
                "alert_eval_lease.owner",
                "composition|the scheduled scan's owner UUID, the same shape as the id columns");
        out.put("system_backup.id", "composition|a platform backup UUID, the same shape as the id columns");
        out.put("system_backup.status", "enum|SystemBackup.Status");
        out.put("system_config.config_key", "bound|one of the two registered keys, each under 64 characters");
        out.put("system_config.config_value", "bound|the validator caps the value at 512 characters before the table");
        out.put("system_config.updated_by", "bound|Principal.id, the same 64-character actor column");
        out.put("system_certificate.id", "composition|a platform certificate UUID, the same shape as the id columns");
        out.put("system_certificate.name", "bound|SystemCertificateService caps the name at 128 characters");
        out.put("system_certificate.purpose", "bound|SystemCertificateService caps the purpose at 64 characters");
        out.put("system_certificate.fingerprint", "bound|64 hex characters from the certificate DER");
        out.put(
                "system_certificate.sealed_certificate",
                "bound|AES-GCM envelope of the certificate PEM, length bounded by the input");
        out.put(
                "system_certificate.sealed_private_key",
                "bound|AES-GCM envelope of the PKCS#8 PEM, length bounded by the key");
        out.put("system_certificate.created_by", "bound|Principal.id, the same 64-character actor column");
        out.put("system_certificate.updated_by", "bound|Principal.id, the same 64-character actor column");
        out.put("system_backup.sha256", "bound|64 hex characters, verified before restore");
        out.put(
                "system_backup.storage_path",
                "bound|Path.toString of the archive under the configured backup directory");
        out.put("system_backup.created_by", "bound|Principal.id, the same 64-character actor column");
        out.put("system_backup.note", "bound|SystemBackupService clips the operator note at 256 characters");
        out.put(
                "system_backup.remote_key",
                "bound|the object key under the configured S3 prefix, at most 512 characters");
        out.put("command_batch.id", "composition|a batch UUID, the same shape as the id columns");
        out.put("command_batch.tenant_id", "bound|TenantId.value, at most 64 characters");
        out.put("command_batch.script_id", "composition|the script UUID being fanned out");
        out.put("command_batch.requested_by", "bound|Principal.id, the same 64-character actor column");
        out.put("command_batch.dispatch_owner", "bound|the control-plane instance id, at most 64 characters");
        out.put("agent.active_session_id", "bound|the websocket session UUID, at most 64 characters");
        out.put("agent.active_session_owner_instance_id", "bound|the control-plane instance id, at most 64 characters");
        out.put("agent_session_task.origin_instance_id", "bound|the control-plane instance id, at most 64 characters");
        out.put("agent_session_task.target_instance_id", "bound|the control-plane instance id, at most 64 characters");
        out.put("agent_session_task.session_id", "bound|the websocket session UUID, at most 64 characters");
        out.put(
                "agent_session_task.payload_ciphertext",
                "bound|AES-GCM envelope sealed only after FrameCodec.MAX_FRAME_CHARS bounds the plaintext");
        out.put(
                "agent_session_task.result_ciphertext",
                "bound|AES-GCM envelope sealed only after FrameCodec.MAX_FRAME_CHARS bounds the plaintext");
        out.put("command_batch_target.batch_id", "composition|the parent batch UUID");
        out.put("command_batch_target.agent_id", "composition|an agent UUID");
        out.put("command_batch_target.run_id", "composition|the command run UUID, nullable until dispatched");
        out.put("command_batch_target.error", "bound|a launch refusal, clipped to the 256-character column");
        out.put("agent_upgrade.tenant_id", "uuid|the tenant the attempt belongs to");
        out.put("agent_upgrade.id", "uuid|the attempt id the agent reports against");
        out.put("agent_upgrade.agent_id", "uuid|the machine being upgraded");
        out.put("agent_upgrade.package_name", "bound|AgentUpgradeOffer.MAX_PACKAGE_NAME_CHARS, a bare file name");
        out.put("agent_upgrade.from_version", "bound|AgentUpgradeOffer.MAX_VERSION_CHARS, semver");
        out.put("agent_upgrade.to_version", "bound|AgentUpgradeOffer.MAX_VERSION_CHARS, semver");
        out.put("agent_upgrade.package_sha256", "bound|a SHA-256 is 64 hex characters");
        out.put("agent_upgrade.status", "enum|AgentUpgradeStatus, checked by ck_agent_upgrade_status in both dialects");
        out.put("agent_upgrade.detail", "bound|AgentUpgradeRecord.MAX_DETAIL_CHARS, written by the use case");
        out.put("agent_upgrade.lease_owner", "uuid|the opaque lease holder string, at most 64 characters");
        out.put("agent_upgrade.created_by", "bound|the caller id, at most 64 characters");
        out.put("agent_label.tenant_id", "uuid|the tenant every label row carries");
        out.put("agent_label.agent_id", "uuid|the machine the label belongs to, parsed before the row exists");
        out.put(
                "agent_label.label_key",
                "bound|AgentLabel.MAX_KEY_CHARS, refused by the record before the row is written");
        out.put(
                "agent_label.label_value",
                "bound|AgentLabel.MAX_VALUE_CHARS, refused by the record before the row is written");
        out.put(
                "command_batch.variables_json",
                "bound|CommandBatchVariables.validate caps the map at MAX_VARIABLES and each value at"
                        + " MAX_VALUE_CHARS before the row exists; the JSON's own size is the product of those"
                        + " two bounds plus names");
        out.put(
                "command_batch.secret_refs_json",
                "bound|CommandBatchVariables.validate caps the map at MAX_SECRET_REFS and every value is a UUID"
                        + " string, so the JSON's size is bounded by that count and the name rule");
        out.put("alert_delivery.kind", "enum|AlertDeliveryKind");
        out.put("alert_delivery.status", "enum|AlertDeliveryStatus");
        out.put(
                "alert_delivery.last_error",
                "bound|AlertChannelSender.Delivery's 400-character detail, clipped at the sender boundary");
        out.put(
                "agent.agent_version",
                "bound|AgentRecord.MAX_VERSION_CHARS, compared in" + " RowTextWidthInventoryTest");
        out.put("audit_event.detail", "bound|AuditEvent.MAX_DETAIL_CHARS, compared in RowTextWidthInventoryTest");
        out.put(
                "file_transfer.detail",
                "bound|TransferLedger.MAX_ROW_TEXT_CHARS, compared in" + " RowTextWidthInventoryTest");
        out.put(
                "file_transfer.cancel_requested",
                "bound|TransferLedger.MAX_ROW_TEXT_CHARS, clipped at both"
                        + " adapters and compared in RowTextWidthInventoryTest; SQLite declares it widthless");
        out.put(
                "audit_event.action",
                "verb|the audit vocabulary, measured against this width by"
                        + " AuditActionVocabularyInventoryTest; since V43 the list itself lives in the audit_action"
                        + " reference table and this column is the foreign key into it, so the engine refuses a verb"
                        + " Java never declares without a CHECK list to widen");
        out.put(
                "audit_action.code",
                "verb|the audit vocabulary's only source: the primary key V43 seeds with exactly the verbs"
                        + " AuditActionVocabularyInventoryTest lists, and the parent of audit_event.action's foreign"
                        + " key. A row outside the seed is what the FK (MySQL) and V43's triggers (SQLite) refuse; the"
                        + " seed rows are written by migrations, never by the runtime account");
        out.put(
                "audit_event.target",
                "composition|AuditTargets prefix plus an id, the prefixes are owned by"
                        + " AuditActionVocabularyInventoryTest's neighbour AuditTargets and the reader in"
                        + " ListFormerTenantMembersUseCase");
        out.put(
                "audit_event.actor",
                "composition|the caller id (a UUID string, measured here) or the words"
                        + " system / enrollment:+caller id; LocalAuthentication.java:61 is the only production mint");
        out.put(
                "audit_event.service",
                "composition|the deployment's spring.application.name, configured per delivered service"
                        + " (next-identity-access, next-asset-operations, ...); 64 characters covers every shipped"
                        + " service name and JdbcAuditRecorder refuses a blank service at construction");
        out.put(
                "chain_head.service",
                "composition|the same spring.application.name keying one chain head per service; 64 characters"
                        + " matches audit_event.service and the audit service's cross-service chain reader");
        out.put(
                "enrollment_code.created_by",
                "composition|caller.id() at CreateEnrollmentCodeUseCase:55, a UUID" + " string, measured here");
        out.put(
                "app_user.password_hash",
                "hash|the Argon2 encoded form, whose length does not grow with the"
                        + " password; produced and measured in this class");
        out.put(
                "app_user.login_name",
                "bound|AccountPolicy.MAX_LOGIN_LENGTH, the rule the two account doors"
                        + " share; compared in this class against the column");
        out.put(
                "account_invitation.login_name",
                "bound|AccountPolicy.MAX_LOGIN_LENGTH, the same rule the account doors"
                        + " share: CreateInvitationUseCase calls validLoginName before writing, and the invitation"
                        + " can never hold a name the account it creates could not");
        out.put(
                "account_invitation.roles",
                "bound|the three Role enum names joined by commas, at most 22 characters;"
                        + " CreateInvitationUseCase refuses an empty set and the names come from the enum rather"
                        + " than from free text, so the column's 64 cannot be reached");
        out.put(
                "agent.public_key",
                "hexkey|the enrollment door caps it at 256 hex characters (AgentEnrollmentController.java:44), and"
                        + " AgentEnrollmentApiTest's malformed-request case now pins both sides of that width");
        out.put("command_run.tenant_id", "uuid|minted from a java.util.UUID; the length is measured in this class");
        out.put(
                "command_run.id",
                "uuid|UUID.randomUUID().toString() at StartCommandRunUseCase, the same 36-character shape every id column carries");
        out.put(
                "command_run.agent_id",
                "uuid|AgentId.value() at StartCommandRunUseCase, the same 36-character shape every agent id carries");
        out.put(
                "command_run.actor",
                "composition|caller.id() at StartCommandRunUseCase, a UUID string; the id column's family measures the same shape");
        out.put(
                "command_run.command_id",
                "minted|the dispatcher's UUID string (CommandController.java:81), the same 64-character column and allowance command_running makes");
        out.put(
                "command_run.script_id",
                "uuid|the script id when the run came from the library, null for a raw command; the same 36-character shape every id column carries");
        out.put(
                "command_run.status",
                "enum|CommandRunStatus, checked against the column and its CHECK (V65): queued, running, succeeded, failed, aborted or timed out");
        out.put(
                "command_run.failure_reason",
                "bound|the platform's transport codes (EXIT_CODE, RESULT_LOST, AGENT_UNREACHABLE, ERROR), the"
                        + " POLICY_REFUSED:<code> refusal prefix and AGENT_POLICY_UNSUPPORTED - each a fixed enumeration or a"
                        + " code the agent names from its own list, so nothing longer than the column reaches it; null for"
                        + " every non-failed state");
        out.put(
                "command_run.stdout_sha256",
                "digest|SHA-256 hex, 64 lower-case characters, the same width every digest column carries; null until a result arrives");
        out.put(
                "command_run.stderr_sha256",
                "digest|SHA-256 hex, 64 lower-case characters, the same width every digest column carries; null until a result arrives");
        out.put(
                "command_run.policy_id",
                "minted|the id of the rulebook the agent decided under, chosen from its own local ids; null when the machine reported no proof");
        out.put(
                "command_run.cwd_root_id",
                "minted|an ExecRoots id from --exec-roots, the same 36-character allowance the ids carry; null when no root was used");
        out.put(
                "command_run.cwd_relative",
                "bound|the directory relative to the root, produced by resolveRooted and rejected when absolute, so it stays below the column's width");
        out.put(
                "command_run.env_names",
                "bound|comma-joined sorted environment names; TEXT because a machine's whole baseline can be wider than any fixed allowance, and the digest beside it is what a reader actually compares");
        out.put(
                "command_run.env_sha256",
                "digest|SHA-256 hex, 64 lower-case characters, the same width every digest column carries");
        out.put(
                "command_run.refusal_code",
                "bound|one of the agent's EXEC_* codes; the machine mints them from a list that grows with its policy, so no CHECK here - an engine-side list would have to move in lockstep with every release");
        out.put(
                "command_run.refusal_field",
                "bound|the field the refusal named: workingDirectory, environment, timeout or command");
        out.put("command_running.tenant_id", "uuid|minted from a java.util.UUID; the length is measured in this class");
        out.put(
                "command_running.command_id",
                "minted|the id the dispatcher minted (CommandController.java:81), mirrored from the machine's own"
                        + " report - the writer never takes an id from a caller here, so nothing longer than this column"
                        + " can reach it");
        for (String column : List.of(
                "member_role.role_id",
                "member_role.tenant_id",
                "member_role.user_id",
                "platform_admin.created_by",
                "platform_admin.user_id",
                "platform_role_template.id",
                "platform_role_template_action.template_id",
                "tenant_member_rbac.tenant_id",
                "tenant_status.tenant_id",
                "tenant_member_rbac.user_id",
                "tenant_rbac_lock.tenant_id",
                "tenant_role.created_by",
                "tenant_role.id",
                "tenant_role.template_id",
                "tenant_role.tenant_id",
                "tenant_role_action.role_id",
                "tenant_role_action.tenant_id",
                "tenant_role_menu.role_id",
                "tenant_role_menu.tenant_id",
                "tenant_role_scope.role_id",
                "tenant_role_scope.tenant_id",
                "tenant_role_scope_resource.role_id",
                "tenant_role_scope_resource.resource_id",
                "tenant_role_scope_resource.tenant_id")) {
            out.put(
                    column,
                    "uuid|minted by java.util.UUID.toString() or copied from a UUID column; the exact width, not a caller string");
        }
        out.put(
                "menu_item.code",
                "bound|MenuCatalog's fixed code list; a code is a stable machine identifier, never free text");
        out.put(
                "menu_item.parent_code",
                "bound|MenuCatalog's fixed page code that the button names; same fixed list as menu_item.code");
        out.put(
                "menu_item.route",
                "bound|the fixed client route table; a page route is authored in MenuCatalog, not accepted from a request");
        out.put(
                "menu_item.title_key",
                "bound|the i18n dictionary key prefix plus a menu code, both from the fixed catalog");
        out.put(
                "menu_item.action_code",
                "bound|Action.name() for a button whose action is fixed in MenuCatalog; no caller text reaches this column");
        out.put(
                "menu_item.kind",
                "enum|MenuKind, checked against the column's CHECK: PAGE or BUTTON, and a third value would be a menu nobody can render");
        out.put(
                "platform_role_template.slug",
                "bound|RoleRules validates the lowercase slug shape and a 64-character ceiling before the row is written");
        out.put(
                "platform_role_template.name_key",
                "bound|the fixed role dictionary keys the migration and RoleBootstrap author; not a request value");
        out.put(
                "platform_role_template_action.action",
                "bound|Action.name() from the tree's own enum; a value outside it cannot be written by the bootstrap");
        out.put(
                "tenant_role.name_key",
                "bound|RoleRules validates the role dictionary key; the copy is authored from a platform template");
        out.put(
                "tenant_role.slug",
                "bound|RoleRules validates the lowercase slug shape and a 64-character ceiling before the row is written");
        out.put(
                "tenant_role_action.action",
                "bound|Action.name() from the tree's own enum; no request body is copied into this column");
        out.put(
                "tenant_role_menu.menu_code",
                "bound|menu_item.code from the fixed catalog, with a foreign key to menu_item.code");
        out.put(
                "tenant_status.status",
                "enum|TenantStatus, checked against the column's CHECK: ACTIVE or SUSPENDED; a third state would be a lifecycle the login/filter pair does not implement");
        out.put(
                "tenant_role_scope.kind",
                "enum|ScopeKind, checked against the column's CHECK: TENANT, SELF or CUSTOM, and a fourth value would be a scope no query builder can honour");
        out.put(
                "tenant_role_scope.resource_type",
                "bound|ResourceType.name() from the tree's own enum; no request string is stored here");
        out.put(
                "tenant_role_scope_resource.resource_type",
                "bound|ResourceType.name() from the tree's own enum; no request string is stored here");
        out.put("command_running.agent_id", "uuid|minted from a java.util.UUID; the length is measured in this class");
        out.put(
                "command_abort.command_id",
                "minted|CommandController mints a UUID (CommandController.java:81). The operator-facing abort path"
                        + " takes a command id as a path variable and nothing bounds its length today, so no caller may"
                        + " file an instruction from a raw path value until the writer checks it - that check is open work"
                        + " for the slice that wires the writer, and filing an over-long id against this column would be"
                        + " refused by MySQL rather than silently shortened.");
        out.put(
                "command_abort.reason",
                "bound|CommandAbortStore.MAX_ROW_TEXT_CHARS, clipped at both adapters; compared in"
                        + " RowTextWidthInventoryTest once a production caller exists to drive it.");
        out.put(
                "file_transfer.transfer_id",
                "minted|FileController accepts the caller's transfer id (FileController.java:91) and builds"
                        + " the answer from the id the use case minted (FileController.java:104); a resume"
                        + " that names an id nobody owns is refused as unknown before anything is written, which is what"
                        + " aResumeNamingSomebodyElsesTransferReachesNoMachine in FileApiTest pins, including an id longer"
                        + " than this column");
        out.put(
                "SPRING_SESSION_ATTRIBUTES.ATTRIBUTE_NAME",
                "framework|Spring Session's own column: it holds the HTTP session attribute's name, and the tree"
                        + " writes no caller-supplied string there - the names are the fixed constants in"
                        + " SessionTokens, OidcFlow and Spring Security's CSRF repository, the longest of which is the"
                        + " CSRF token's 78-character key. The VARCHAR(200) is the framework's declared shape, kept"
                        + " verbatim from its schema script so a later Spring Session upgrade finds the table it"
                        + " expects");
        out.put(
                "SPRING_SESSION.PRINCIPAL_NAME",
                "framework|Spring Session fills this from the authenticated principal's name; the control plane's"
                        + " Principal is a java.security.Principal whose name is its 36-character UUID id (not the"
                        + " record's wider toString), and that id is what the resolver writes. The VARCHAR(100) is the"
                        + " framework's own declaration, kept so a session save can never be refused for a longer"
                        + " value on MySQL - the same shape Spring Session's schema-mysql.sql ships");
        out.put("upgrade_job.id", "uuid|the job id minted by UpgradeJobService");
        out.put(
                "upgrade_job.tenant_id",
                "uuid|the owning tenant for an agent job; NULL for a platform job, and the store filters on it");
        out.put("upgrade_job.agent_id", "uuid|the machine an agent job upgrades; NULL for a platform job");
        out.put(
                "upgrade_job.from_version",
                "bound|AgentRecord.MAX_VERSION_CHARS, the same bound both halves enforce before the row is"
                        + " written");
        out.put(
                "upgrade_job.to_version",
                "bound|AgentRecord.MAX_VERSION_CHARS, the same bound both halves enforce before the row is"
                        + " written");
        out.put("upgrade_job.stage", "enum|UpgradeStage, checked against the column and its CHECK");
        out.put("upgrade_job.target", "enum|UpgradeTarget, checked against the column and its CHECK");
        out.put(
                "upgrade_job.detail",
                "bound|512; a stage's one-line explanation, written by the executor and the frame handler");
        out.put(
                "upgrade_job.package_name",
                "bound|255; the release's file name as the channel names it, never a caller-supplied path");
        out.put(
                "upgrade_job.package_sha256",
                "digest|sha-256 rendered as hex; compared by UpgradePackage before the pointer is switched");
        out.put(
                "upgrade_job.created_by",
                "bound|Principal.id, a 36-character UUID string in production; the column leaves room for a"
                        + " future actor shape");
        // Pipelines (V119, V120): the orchestration layer. The ids are UUIDs and are registered above; the
        // columns below carry a name, a bounded text, or one of the small vocabularies the CHECKs name.
        out.put(
                "pipeline_definition.name",
                "bound|64 characters, the length the definition validator accepts and refuses past");
        out.put(
                "pipeline_definition.description",
                "bound|512 characters, the length the definition validator accepts and refuses past");
        out.put(
                "pipeline_definition.default_failure_policy",
                "bound|16 characters, the widest v2 failure-policy enum name");
        out.put(
                "pipeline_definition.parameters_json",
                "text|typed parameter declarations, bounded by the 4 MiB definition snapshot limit");
        out.put(
                "pipeline_definition.concurrency_json",
                "text|one bounded concurrency policy with a 128-character interpolated key");
        out.put("pipeline_definition.created_by", "uuid|the caller who created the definition");
        out.put("pipeline_definition.updated_by", "uuid|the caller who last edited the definition");
        out.put(
                "pipeline_stage_definition.stage_key",
                "bound|64 characters, the stage key pattern [a-z][a-z0-9_-]{0,63} the validator enforces");
        out.put(
                "pipeline_stage_definition.parallel_group",
                "bound|64 characters, the group name a later parallel group would carry; empty in phase one");
        out.put(
                "pipeline_stage_definition.config_json",
                "text|the stage configuration as JSON, capped at 16 KiB by the validator and frozen into the"
                        + " stage run's own snapshot");
        out.put(
                "pipeline_stage_definition.depends_on_json",
                "text|at most 32 dependency edges per stage and 512 per definition");
        out.put(
                "pipeline_stage_definition.orchestration_json",
                "text|conditions, retry, join and advanced stage policy, capped at 64 KiB per stage");
        out.put("pipeline_stage_definition.kind", "enum|PipelineStageKind, checked against the column and its CHECK");
        out.put("pipeline_stage_definition.run_if", "enum|PipelineRunIf, checked against the column and its CHECK");
        out.put(
                "pipeline_stage_definition.failure_policy",
                "enum|PipelineFailurePolicy, checked against the column and its CHECK");
        out.put("pipeline_run.status", "enum|PipelineRunStatus, checked against the column and its CHECK");
        out.put("pipeline_run.trigger_source", "enum|PipelineTriggerSource, checked against the column and its CHECK");
        out.put("pipeline_run.execution_mode", "enum|PipelineExecutionMode, checked against the column and its CHECK");
        out.put("pipeline_run.queue_state", "bound|16 characters, WAITING/ADMITTED/EXPIRED/CANCELLED or null");
        out.put("pipeline_run.concurrency_key", "bound|128 characters, the resolved tenant-local admission key");
        out.put(
                "pipeline_run.parent_run_id",
                "uuid|the same-tenant parent run, when this run was called by another run");
        out.put("pipeline_run.root_run_id", "uuid|the root run of this execution lineage");
        out.put("pipeline_run.parent_stage_run_id", "uuid|the calling stage, when this run was invoked by a stage");
        out.put("pipeline_run.chain_trigger_id", "uuid|the chain trigger that created this run, when applicable");
        out.put("pipeline_run.parameters_json", "text|frozen trigger parameters, capped at 1 MiB by the resolver");
        out.put("pipeline_run.outputs_json", "text|run outputs, capped at 1 MiB by the orchestration contract");
        out.put(
                "pipeline_run.definition_snapshot_json",
                "text|the definition as it was when the run started, so a later edit cannot change what the"
                        + " run meant");
        out.put("pipeline_run.error_code", "bound|64 characters, the platform's own reason code");
        out.put("pipeline_run.error_message", "bound|512 characters, the readable half of the reason");
        out.put(
                "pipeline_run.idempotency_key",
                "bound|128 characters, the caller's own key; the unique index is what makes a replay one run");
        out.put(
                "pipeline_run.lease_owner_instance_id",
                "bound|64 characters, the instance that holds the lease and writes the run");
        out.put(
                "pipeline_run.triggered_by",
                "uuid|the caller who triggered the run; the audit trail records the same id");
        out.put("pipeline_stage_run.status", "enum|PipelineStageStatus, checked against the column and its CHECK");
        out.put("pipeline_stage_run.row_role", "enum|PipelineStageRowRole, checked against the column and its CHECK");
        out.put("pipeline_stage_run.queue_state", "bound|16 characters, WAITING/ADMITTED/EXPIRED/CANCELLED or null");
        out.put(
                "pipeline_stage_run.instance_key",
                "bound|128 characters, the stable matrix or repeat instance identity");
        out.put("pipeline_stage_run.concurrency_key", "bound|128 characters, the resolved stage admission key");
        out.put("pipeline_stage_run.condition_result", "bound|16 characters, the recorded condition verdict");
        out.put("pipeline_stage_run.join_result", "bound|16 characters, the recorded join verdict");
        out.put("pipeline_stage_run.last_failure_code", "bound|64 characters, the most recent failed attempt code");
        out.put("pipeline_stage_run.claim_token", "bound|64 characters, the queue claim owner token");
        out.put("pipeline_stage_run.aggregate_stage_run_id", "uuid|the aggregate row that owns this attempt");
        out.put("pipeline_stage_run.parent_stage_run_id", "uuid|the parent instance stage, when applicable");
        out.put("pipeline_stage_run.sub_run_id", "uuid|the invoked child run, when applicable");
        out.put(
                "pipeline_stage_run.matrix_values_json",
                "text|frozen matrix axis values, bounded by the instance limit");
        out.put("pipeline_stage_run.outputs_json", "text|stage outputs, capped at 1 MiB per run and 64 KiB per output");
        out.put(
                "pipeline_stage_run.stage_key",
                "bound|64 characters, the stage key the definition carried when the stage run was created");
        out.put(
                "pipeline_stage_run.target_key",
                "bound|128 characters, the sub-stage key a fan-out target would carry; empty in phase one");
        out.put("pipeline_stage_run.target_kind", "enum|PipelineTargetKind, the kind of thing the target names");
        out.put(
                "pipeline_stage_run.cancel_ack_result",
                "enum|PipelineCancelResult, the runner's answer to the cancel frame");
        out.put(
                "pipeline_stage_run.cancel_ack_token",
                "bound|64 characters, the token the runner's acknowledgement has to answer");
        out.put(
                "pipeline_stage_run.config_json",
                "text|the stage configuration as it was when the stage run was created");
        out.put(
                "pipeline_stage_run.resolved_config_json",
                "text|the resolved, non-sensitive execution parameters, frozen when the stage run was created");
        out.put(
                "pipeline_stage_run.reason",
                "bound|64 characters, the reason code a skipped, cancelled or failed stage carries");
        out.put("pipeline_stage_run.error_code", "bound|64 characters, the platform's own reason code");
        out.put("pipeline_stage_run.error_message", "bound|512 characters, the readable half of the reason");
        out.put(
                "pipeline_stage_retry_request.instance_key",
                "bound|128 characters, the selected matrix or repeat instance; empty for a whole stage");
        out.put(
                "pipeline_stage_retry_request.target_key",
                "bound|128 characters, the selected fan-out target; empty when not target-specific");
        out.put("pipeline_stage_retry_request.idempotency_key", "bound|128 characters, the caller's retry replay key");
        out.put(
                "pipeline_stage_retry_request.request_sha256",
                "bound|64 characters, the canonical stage/instance/target request digest");
        out.put(
                "pipeline_artifact_index.artifact_root",
                "bound|512 characters, the artifacts/<configId>/<buildNo> root the runner wrote");
        out.put("pipeline_artifact_index.manifest_path", "bound|512 characters, the manifest.txt inside that root");
        out.put(
                "pipeline_artifact_index.manifest_sha256",
                "bound|64 characters, the sha-256 of the manifest file rendered as hex");
        out.put(
                "pipeline_notification_delivery.status",
                "enum|PipelineNotificationStatus, checked against the column and its CHECK");
        out.put(
                "pipeline_notification_delivery.last_error",
                "bound|400 characters, the sender's own detail of a delivery that did not arrive");
        out.put(
                "pipeline_stage_log_chunk.content",
                "text|the chunk's own bytes; a chunk is capped at 256 KiB before it is written");
        out.put(
                "pipeline_stage_log_chunk.encoding",
                "enum|PipelineLogEncoding, checked against the column and its CHECK");
        out.put(
                "pipeline_stage_run.release_batch_ids_json",
                "text|the ordered list of at most four release batch ids, written once for RELEASE v2");
        out.put(
                "pipeline_trigger.cron_expression",
                "bound|128 characters, the five-field CronSchedule expression accepted by the trigger use case");
        out.put("pipeline_trigger.timezone", "bound|64 characters, the IANA ZoneId accepted by the trigger use case");
        out.put(
                "pipeline_trigger.secret_ciphertext",
                "text|the AES-GCM envelope for a webhook secret; plaintext is never stored");
        out.put(
                "pipeline_trigger.secret_key_version",
                "bound|64 characters, the keyring version that sealed the webhook secret");
        out.put(
                "pipeline_trigger.claim_token",
                "bound|64 characters, the random owner token used to advance a claimed cron trigger");
        out.put("pipeline_trigger.kind", "enum|PipelineTriggerKind, checked against the column and its CHECK");
        out.put(
                "pipeline_trigger_request.idempotency_key",
                "bound|128 characters, the stable webhook event key used for replay and idempotency");
        out.put("pipeline_approval.approver_ids_json", "text|the immutable list of at most twenty approver user ids");
        out.put("pipeline_approval.status", "enum|PipelineApprovalStatus, checked against the column and its CHECK");
        out.put(
                "pipeline_approval.decided_by",
                "bound|64 characters, the deciding user id or the system approval actor");
        out.put("pipeline_approval.comment", "bound|512 characters, the optional human decision comment");
        out.put(
                "pipeline_template.name",
                "bound|64 characters, the tenant-local template name accepted by the use case");
        out.put(
                "pipeline_template.description",
                "bound|512 characters, the tenant-local template description accepted by the use case");
        out.put(
                "pipeline_template.stages_json",
                "text|the template's immutable stage snapshots, capped at 1 MiB for v1 and 4 MiB for v2");
        out.put(
                "pipeline_template.default_failure_policy",
                "bound|16 characters, the widest v2 failure-policy enum name");
        out.put(
                "pipeline_template.parameters_json",
                "text|typed parameter declarations, bounded by the 4 MiB definition snapshot limit");
        out.put(
                "pipeline_template.concurrency_json",
                "text|one bounded concurrency policy with a 128-character interpolated key");
        out.put("pipeline_template.created_by", "bound|64 characters, the operator who created the template");
        out.put("pipeline_template.updated_by", "bound|64 characters, the operator who last edited the template");
        // The cancellation correlation columns (V117): the token a runner's acknowledgement has to answer, and
        // the ids the cancel frame carries so one answer can close both a build and its stage.
        out.put(
                "build_run.cancel_ack_token",
                "bound|64 characters, the token the runner's acknowledgement has to answer");
        out.put("build_run.cancel_ack_result", "bound|32 characters, the runner's answer to the cancel frame");
        out.put("command_abort.ack_token", "bound|64 characters, the token the runner's acknowledgement has to answer");
        out.put("command_abort.run_id", "uuid|the build run this abort belongs to");
        out.put("command_abort.stage_run_id", "uuid|the pipeline stage run this abort belongs to");
        compositionColumns(out);
        // V154: the AI catalog's JSON columns. Three of them are written from fixed empty maps/lists by
        // AiController and AiCatalogService, so the TEXT declarations carry no caller-controlled payload; the
        // credential envelope is sealed only after the api key is bounded to 2048 characters.
        out.put(
                "ai_provider.capabilities",
                "bound|the non-empty unique subset of CHAT/EMBEDDING validated by AiCatalogService, never free text");
        out.put(
                "ai_model.default_params",
                "text|AiController.model writes the fixed empty map; request params are deliberately ignored in P0");
        out.put("ai_model.ext_data", "text|AiController.model writes the fixed empty map; no request reaches it");
        out.put(
                "ai_provider_credential.sealed_value",
                "bound|AES-GCM envelope sealed only after AiCatalogService refuses api keys longer than 2048 chars");
        out.put(
                "ai_tenant_model.params_override",
                "text|AiCatalogService refuses non-empty overrides in P0 and writes the fixed empty map");
        out.put(
                "audit_outbox.service",
                "composition|the deployment name copied from audit_event.service into the outbox and read model by the relay; the same configured name");
        out.put("audit_outbox.tenant_id", "uuid|TenantId value copied from audit_event.tenant_id, the same UUID text");
        out.put("audit_outbox.event_id", "uuid|AuditEvent.id copied verbatim from the chain row, a java.util.UUID");
        out.put(
                "audit_outbox.actor",
                "composition|the caller id copied from audit_event.actor, the same UUID or system marker");
        out.put(
                "audit_outbox.action",
                "verb|the audit verb copied from audit_event.action, already a member of the V43 vocabulary");
        out.put(
                "audit_outbox.target",
                "composition|the audit target copied from audit_event.target, the same AuditTargets prefix plus id");
        out.put(
                "audit_outbox.detail",
                "bound|AuditEvent.MAX_DETAIL_CHARS, clipped in the record before the writer copies the row");
        out.put(
                "audit_outbox.prev_hash",
                "digest|AuditChain.hashOf output copied from the chain row, fixed 64 hex characters");
        out.put(
                "audit_outbox.hash",
                "digest|AuditChain.hashOf output copied from the chain row, fixed 64 hex characters");
        out.put(
                "audit_read_event.service",
                "composition|the deployment name copied from audit_event.service into the outbox and read model by the relay; the same configured name");
        out.put(
                "audit_read_event.tenant_id",
                "uuid|TenantId value copied from audit_event.tenant_id, the same UUID text");
        out.put("audit_read_event.event_id", "uuid|AuditEvent.id copied verbatim from the chain row, a java.util.UUID");
        out.put(
                "audit_read_event.actor",
                "composition|the caller id copied from audit_event.actor, the same UUID or system marker");
        out.put(
                "audit_read_event.action",
                "verb|the audit verb copied from audit_event.action, already a member of the V43 vocabulary");
        out.put(
                "audit_read_event.target",
                "composition|the audit target copied from audit_event.target, the same AuditTargets prefix plus id");
        out.put(
                "audit_read_event.detail",
                "bound|AuditEvent.MAX_DETAIL_CHARS, clipped in the record before the writer copies the row");
        out.put(
                "audit_read_event.prev_hash",
                "digest|AuditChain.hashOf output copied from the chain row, fixed 64 hex characters");
        out.put(
                "audit_read_event.hash",
                "digest|AuditChain.hashOf output copied from the chain row, fixed 64 hex characters");
        out.put("saga_step.saga_id", "uuid|the saga id minted by the caller, the same UUID text");
        out.put("saga_step.operation", "bound|step names are code constants in the saga definition, never user text");
        out.put("saga_step.state", "verb|the fixed saga states DONE, COMPENSATED and COMPENSATION_FAILED");
        return out;
    }

    private static void compositionColumns(Map<String, String> out) {
        Map<String, List<String>> uuids = new LinkedHashMap<>();
        uuids.put(
                "pipeline_chain_trigger",
                List.of("tenant_id", "id", "upstream_definition_id", "downstream_definition_id", "grant_id"));
        uuids.put(
                "pipeline_chain_event",
                List.of(
                        "tenant_id",
                        "id",
                        "chain_trigger_id",
                        "upstream_definition_id",
                        "downstream_definition_id",
                        "upstream_run_id",
                        "downstream_run_id"));
        uuids.put(
                "pipeline_grant",
                List.of(
                        "tenant_id",
                        "id",
                        "counterparty_tenant_id",
                        "upstream_definition_id",
                        "downstream_definition_id"));
        uuids.put("pipeline_template_share", List.of("tenant_id", "id", "template_id", "grantee_tenant_id"));
        uuids.put("pipeline_queue_item", List.of("tenant_id", "id", "subject_id", "run_id", "stage_run_id"));
        uuids.put("pipeline_resource_lock", List.of("tenant_id", "holder_id"));
        uuids.put("pipeline_concurrency_policy", List.of("tenant_id"));
        uuids.put(
                "pipeline_subrun_event",
                List.of("tenant_id", "id", "parent_run_id", "parent_stage_run_id", "sub_run_id"));
        uuids.put(
                "pipeline_cross_tenant_run_link",
                List.of(
                        "id",
                        "parent_tenant_id",
                        "parent_run_id",
                        "parent_stage_run_id",
                        "parent_definition_id",
                        "child_tenant_id",
                        "child_run_id",
                        "child_definition_id",
                        "grant_id"));
        uuids.put(
                "pipeline_cross_tenant_artifact_link",
                List.of(
                        "id",
                        "run_link_id",
                        "parent_tenant_id",
                        "parent_run_id",
                        "parent_stage_run_id",
                        "child_tenant_id",
                        "child_run_id",
                        "child_stage_run_id",
                        "artifact_index_id"));
        uuids.put("pipeline_approval_vote", List.of("tenant_id", "approval_id"));
        uuids.put("pipeline_stage_retry_request", List.of("tenant_id", "id", "run_id", "stage_run_id"));
        uuids.put("pipeline_definition_revision", List.of("tenant_id", "definition_id"));
        uuids.put("pipeline_simulation", List.of("tenant_id", "id", "definition_id"));
        uuids.put("monitor_item", List.of("tenant_id", "id"));
        uuids.put("monitor_item_channel", List.of("tenant_id", "item_id", "channel_id"));
        uuids.put("monitor_check", List.of("tenant_id", "id", "item_id"));
        uuids.put("monitor_notification", List.of("tenant_id", "id", "item_id", "channel_id"));
        uuids.forEach((table, columns) -> columns.forEach(column ->
                out.put(table + "." + column, "uuid|the tenant-scoped identity or reference carried by " + table)));

        Map<String, List<String>> texts = new LinkedHashMap<>();
        texts.put("pipeline_chain_trigger", List.of("parameter_mapping_json", "when_expression"));
        texts.put("pipeline_grant", List.of("scopes_json"));
        texts.put("pipeline_template_share", List.of("scopes_json"));
        texts.put("pipeline_subrun_event", List.of("payload_json"));
        texts.put("pipeline_definition_revision", List.of("definition_json"));
        texts.put("pipeline_simulation", List.of("request_json", "result_json"));
        texts.put("ip_geo_dataset", List.of("content"));
        texts.forEach((table, columns) -> columns.forEach(column ->
                out.put(table + "." + column, "text|the bounded JSON or expression document stored by " + table)));

        Map<String, List<String>> bounded = new LinkedHashMap<>();
        bounded.put("pipeline_chain_trigger", List.of("created_by", "updated_by", "on_status", "on_busy"));
        bounded.put("pipeline_chain_event", List.of("claim_token", "on_status", "reason", "state", "upstream_status"));
        bounded.put("pipeline_grant", List.of("approved_by", "created_by", "direction"));
        bounded.put("pipeline_template_share", List.of("approved_by", "created_by"));
        bounded.put("pipeline_queue_item", List.of("claim_token", "concurrency_key", "state", "subject_type"));
        bounded.put("pipeline_resource_lock", List.of("lock_key", "holder_type"));
        bounded.put("pipeline_concurrency_policy", List.of("scope", "scope_key", "updated_by"));
        bounded.put("pipeline_subrun_event", List.of("claim_token", "state"));
        bounded.put(
                "pipeline_cross_tenant_run_link",
                List.of("instance_key", "mode", "state", "claim_token", "last_error"));
        bounded.put("pipeline_approval_vote", List.of("approver_id", "comment", "decision"));
        bounded.put(
                "pipeline_stage_retry_request",
                List.of("instance_key", "target_key", "idempotency_key", "request_sha256"));
        bounded.put("pipeline_definition_revision", List.of("change_summary", "created_by"));
        bounded.put("ip_geo_dataset", List.of("id", "file_name", "updated_by"));
        bounded.put("monitor_item", List.of("name", "target", "metric", "last_detail", "created_by", "updated_by"));
        bounded.put("monitor_check", List.of("message"));
        bounded.put("monitor_notification", List.of("last_error"));
        bounded.forEach((table, columns) -> columns.forEach(column ->
                out.put(table + "." + column, "bound|the platform-owned bounded vocabulary, token or operator text")));

        out.put("pipeline_approval_vote.decision", "enum|APPROVE/REJECT, checked against the column and its CHECK");
        out.put("pipeline_chain_trigger.on_status", "enum|terminal run status or ANY, checked against the CHECK");
        out.put("pipeline_chain_trigger.on_busy", "enum|SKIP/QUEUE, checked against the column and its CHECK");
        out.put(
                "pipeline_chain_event.state",
                "enum|PENDING/CLAIMED/STARTED/SKIPPED/FAILED/EXPIRED, checked against the CHECK");
        out.put("pipeline_chain_event.on_status", "enum|terminal run status or ANY, checked against the CHECK");
        out.put("pipeline_chain_event.upstream_status", "enum|PipelineRunStatus names, checked against the CHECK");
        out.put(
                "pipeline_concurrency_policy.scope",
                "enum|TENANT/DEFINITION/GLOBAL, checked against the column and its CHECK");
        out.put("pipeline_grant.direction", "enum|INBOUND/OUTBOUND, checked against the column and its CHECK");
        out.put(
                "cross_tenant_invite.id",
                "uuid|primary key, and every uuid column is capped at its canonical 36 characters");
        out.put(
                "cross_tenant_invite.invite_type",
                "enum|GRANT/TEMPLATE_SHARE, checked against the column and its CHECK");
        out.put("cross_tenant_invite.issuer_tenant_id", "uuid|the issuing tenant, again a canonical 36-character key");
        out.put("cross_tenant_invite.issuer_user_id", "length|an app_user id, which is itself a uuid rendered as text");
        out.put(
                "cross_tenant_invite.offered_side",
                "enum|UPSTREAM or DOWNSTREAM, the two sides a grant can be offered from; null for a template "
                        + "share, and the CHECK is what refuses a third value");
        out.put(
                "cross_tenant_invite.resource_id",
                "uuid|a definition or template key the code carries, canonical 36 characters");
        out.put("cross_tenant_invite.token_hash", "length|sha256 hex, fixed at 64 characters and never longer");
        out.put(
                "ip_geo_dataset.id",
                "bound|the single fixed dataset row id 'default'; one row per platform by construction");
        out.put(
                "ip_geo_dataset.revision",
                "digest|sha-256 hex of the dataset text through Digests.sha256Hex, 64 characters");
        out.put(
                "ip_geo_dataset.source",
                "enum|MANUAL or REMOTE, checked against the column and its CHECK: who replaced the dataset");
        out.put(
                "monitor_item.kind",
                "enum|MonitorKind names checked against the column and its CHECK: the five probe kinds");
        out.put(
                "monitor_item.status",
                "enum|MonitorStatus names checked against the column and its CHECK: the last judged state");
        out.put("monitor_item.metric", "bound|CPU/MEMORY/DISK normalised by MonitorTargets before the row is written");
        out.put(
                "monitor_check.status",
                "enum|UP or DOWN, checked against the column and its CHECK: the reading was healthy or not");
        out.put("monitor_notification.kind", "enum|DOWN or RECOVERY, checked against the column and its CHECK");
        out.put(
                "monitor_notification.status",
                "enum|PENDING/SENT/DEAD, checked against the column and its CHECK: the delivery outcome");
        out.put(
                "alert_channel.provider",
                "enum|GENERIC/DINGTALK/WECOM/FEISHU, checked against the column and its CHECK");
        out.put(
                "mcp_confirmation.jti",
                "uuid|the confirmation token's own random id from UUID.randomUUID().toString(), the primary key"
                        + " whose single-use delete makes a replay fail; canonical 36 characters");

        out.put(
                "pipeline_queue_item.state",
                "enum|WAITING/CLAIMED/ADMITTED/EXPIRED/CANCELLED, checked against the CHECK");
        out.put("pipeline_queue_item.subject_type", "enum|RUN/STAGE, checked against the column and its CHECK");
        out.put("pipeline_resource_lock.holder_type", "enum|RUN/STAGE, checked against the column and its CHECK");
        out.put(
                "pipeline_subrun_event.state",
                "enum|PENDING/CLAIMED/APPLIED/FAILED, checked against the column and its CHECK");
        out.put("pipeline_cross_tenant_run_link.mode", "enum|SYNC/ASYNC, checked against the column and its CHECK");
        out.put(
                "pipeline_cross_tenant_run_link.state",
                "enum|PENDING/CLAIMED/APPLIED/FAILED, checked against the column and its CHECK");
    }

    @Test
    void everyBoundedColumnInTheSchemaIsAccountedForAndEveryReasonStillNamesAColumn() throws IOException {
        Map<String, String> scanned = scan();
        List<String> unregistered = new ArrayList<>();
        for (String column : scanned.keySet()) {
            if (!REASONS.containsKey(column)) {
                unregistered.add(column + "=" + scanned.get(column));
            }
        }
        assertTrue(
                unregistered.isEmpty(),
                "these columns declare a width that nothing in the tree accounts for:" + " " + unregistered
                        + " - either bound them, or register why they cannot be exceeded");

        List<String> stale = new ArrayList<>();
        for (String registered : REASONS.keySet()) {
            if (!scanned.containsKey(registered)) {
                stale.add(registered);
            }
        }
        assertTrue(
                stale.isEmpty(),
                "these reasons name columns the migrations no longer declare, so the"
                        + " account is being kept against a column that is gone: " + stale);
    }

    /**
     * The hand survey said "one divergence between the dialects" in prose. Here it is as a claim: the two
     * engines declare the same columns, and exactly one of them disagrees about a width - which is also why the
     * clipping has to happen in code rather than being left to whichever engine happens to be underneath.
     */
    @Test
    void theDialectsDeclareTheSameColumnsAndDisagreeAboutExactlyOneWidth() throws IOException {
        Map<String, String> mysql = scanFor("mysql");
        Map<String, String> sqlite = scanFor("sqlite");

        assertEquals(mysql.keySet(), sqlite.keySet(), "one dialect declares a column the other does not");

        List<String> diverging = new ArrayList<>();
        for (String column : mysql.keySet()) {
            if (!mysql.get(column).equals(sqlite.get(column))) {
                diverging.add(column + "{mysql=" + mysql.get(column) + ", sqlite=" + sqlite.get(column) + "}");
            }
        }
        System.out.println("[parity] mysql=" + mysql.size() + " sqlite=" + sqlite.size() + " diverging=" + diverging);
        assertEquals(
                1,
                diverging.size(),
                "the handoff records exactly one dialect divergence in declared"
                        + " widths; a second one means an engine now answers the same write two ways: " + diverging);
        assertEquals(
                REGISTERED_WIDTH_DIVERGENCE + "{mysql=512, sqlite=TEXT}",
                diverging.getFirst(),
                "the registered divergence is SQLite leaving the cancel column widthless - if this moved, the"
                        + " reason registered for " + REGISTERED_WIDTH_DIVERGENCE + " moved with it");
    }

    /**
     * The families that can be produced here are produced here, so the reasons above are measurements and not
     * prose: the id columns are compared against what a {@code UUID} actually renders as, the digest columns
     * against what the digest helpers actually return, the enum columns against the enums themselves, and the
     * login-name bound against the column it is meant to protect.
     */
    @Test
    void theFamiliesRegisteredAsMeasuredProduceWhatTheyClaim() throws IOException {
        Map<String, String> scanned = scan();

        int uuidChars = UUID.randomUUID().toString().length();
        assertEquals(
                36,
                uuidChars,
                "a UUID renders as 36 characters - if it does not, the id columns are not"
                        + " the family this class registers them as");
        assertEquals(36, new TenantId(UUID.randomUUID()).toString().length(), "the tenant id is the same string");
        assertEquals(36, TenantId.STANDALONE.toString().length(), "including the fixed standalone tenant");
        assertEquals(36, AgentId.random().toString().length(), "and the machine id");
        for (Map.Entry<String, String> reason : REASONS.entrySet()) {
            if (reason.getValue().startsWith("uuid|")) {
                int declared = widthOf(scanned, reason.getKey());
                assertTrue(
                        uuidChars <= declared,
                        reason.getKey() + " holds a UUID string of " + uuidChars
                                + " characters but the column is declared as " + reason.getValue() + " wide");
            }
        }

        TenantId tenant = new TenantId(UUID.randomUUID());
        Set<Integer> digestLengths = new LinkedHashSet<>();
        digestLengths.add(LoginThrottle.keyFor("fe80::1%eth0".repeat(4), "n".repeat(64), tenant)
                .length());
        digestLengths.add(EnrollmentCode.digestOf("c".repeat(512)).length());
        digestLengths.add(TransferLedger.pathDigest("apps", "a/b/c".repeat(200)).length());
        digestLengths.add(FileChunk.digestOf(new byte[4_096]).toHex().length());
        digestLengths.add(SessionTokens.digestOf("a-session-token").length());
        assertEquals(
                Set.of(64),
                digestLengths,
                "these are the five digest producers in the tree and each is"
                        + " registered as filling a 64-character column; they render as " + digestLengths);
        for (Map.Entry<String, String> reason : REASONS.entrySet()) {
            if (reason.getValue().startsWith("digest|")) {
                int declared = widthOf(scanned, reason.getKey());
                assertTrue(64 <= declared, reason.getKey() + " holds a sha-256 hex of 64 but declares " + declared);
            }
        }

        Map<String, Set<String>> enums = new LinkedHashMap<>();
        enums.put("agent.kind", names(SubjectKind.values()));
        enums.put("agent.active_session_state", names(AgentSessionRegistry.SessionState.values()));
        enums.put("agent_session_task.task_type", names(AgentSessionTaskStore.Type.values()));
        enums.put("agent_session_task.state", names(AgentSessionTaskStore.State.values()));
        enums.put("app_user.identity_source", names(UserAccount.Origin.values()));
        enums.put("app_user.status", names(UserAccount.Status.values()));
        enums.put("app_membership.role", names(Role.values()));
        enums.put("mcp_client.role", names(Role.values()));
        enums.put("mcp_server.transport", Set.of("STREAMABLE"));
        enums.put(
                "agent_session_task.failure_kind",
                Set.of(
                        "AGENT_UNREACHABLE",
                        "COMMAND_TIMED_OUT",
                        "RESULT_LOST",
                        "ERROR",
                        "REFUSED",
                        "POLICY_UNSUPPORTED"));
        enums.put("alert_channel.provider", Set.of("GENERIC", "DINGTALK", "WECOM", "FEISHU"));
        enums.put("ip_geo_dataset.source", Set.of("MANUAL", "REMOTE"));
        enums.put("monitor_item.kind", Set.of("HTTP", "SSL", "PORT", "NODE_THRESHOLD", "SERVICE_STATUS"));
        enums.put("monitor_item.status", Set.of("UNKNOWN", "UP", "DOWN"));
        enums.put("monitor_check.status", Set.of("UP", "DOWN"));
        enums.put("monitor_notification.kind", Set.of("DOWN", "RECOVERY"));
        enums.put("monitor_notification.status", Set.of("PENDING", "SENT", "DEAD"));
        enums.put("mcp_server_tool.review_status", names(McpServerTool.ReviewStatus.values()));
        enums.put("mcp_server_tool.risk_class", names(McpServerTool.RiskClass.values()));
        enums.put("kb_document.source_type", names(KbSourceType.values()));
        enums.put("ai_model.model_type", Set.of("CHAT", "EMBEDDING"));
        enums.put("file_transfer.direction", names(FileDirection.values()));
        enums.put("file_transfer.state", names(TransferLedger.State.values()));
        enums.put("asset.auth_type", names(AssetAuthType.values()));
        enums.put("command_abort.state", names(CommandAbortStore.InstructionState.values()));
        enums.put("command_run.status", names(CommandRunStatus.values()));
        enums.put("script.kind", names(ScriptKind.values()));
        enums.put("script_run.status", names(ScriptRunStatus.values()));
        enums.put("build_release_step.step", names(BuildReleaseStepKind.values()));
        enums.put("build_release_step.status", names(BuildReleaseStepStatus.values()));
        enums.put("pipeline_stage_definition.kind", names(PipelineStageKind.values()));
        enums.put("pipeline_stage_definition.run_if", names(PipelineRunIf.values()));
        enums.put("pipeline_stage_definition.failure_policy", names(PipelineFailurePolicy.values()));
        enums.put("pipeline_run.status", names(PipelineRunStatus.values()));
        enums.put("pipeline_run.trigger_source", names(PipelineTriggerSource.values()));
        enums.put("pipeline_run.execution_mode", names(PipelineExecutionMode.values()));
        enums.put("pipeline_stage_run.status", names(PipelineStageStatus.values()));
        enums.put("pipeline_stage_run.row_role", names(PipelineStageRowRole.values()));
        enums.put("pipeline_notification_delivery.status", names(PipelineNotificationStatus.values()));
        enums.put("pipeline_stage_log_chunk.encoding", names(PipelineLogEncoding.values()));
        enums.put("pipeline_stage_run.target_kind", names(PipelineTargetKind.values()));
        enums.put("pipeline_stage_run.cancel_ack_result", names(PipelineCancelResult.values()));
        enums.put("pipeline_trigger.kind", names(PipelineTriggerKind.values()));
        enums.put("pipeline_approval.status", names(PipelineApprovalStatus.values()));
        enums.put("pipeline_approval_vote.decision", Set.of("APPROVE", "REJECT"));
        enums.put(
                "pipeline_chain_trigger.on_status",
                Set.of("SUCCEEDED", "FAILED", "PARTIAL", "ABNORMAL", "CANCELLED", "ANY"));
        enums.put("pipeline_chain_trigger.on_busy", Set.of("SKIP", "QUEUE"));
        enums.put(
                "pipeline_chain_event.state", Set.of("PENDING", "CLAIMED", "STARTED", "SKIPPED", "FAILED", "EXPIRED"));
        enums.put(
                "pipeline_chain_event.on_status",
                Set.of("SUCCEEDED", "FAILED", "PARTIAL", "ABNORMAL", "CANCELLED", "ANY"));
        enums.put(
                "pipeline_chain_event.upstream_status",
                Set.of("SUCCEEDED", "FAILED", "PARTIAL", "ABNORMAL", "CANCELLED"));
        enums.put("pipeline_concurrency_policy.scope", Set.of("TENANT", "DEFINITION", "GLOBAL"));
        enums.put("cross_tenant_invite.invite_type", Set.of("GRANT", "TEMPLATE_SHARE"));
        enums.put("pipeline_grant.direction", Set.of("INBOUND", "OUTBOUND"));
        enums.put("pipeline_queue_item.state", Set.of("WAITING", "CLAIMED", "ADMITTED", "EXPIRED", "CANCELLED"));
        enums.put("pipeline_queue_item.subject_type", Set.of("RUN", "STAGE"));
        enums.put("pipeline_resource_lock.holder_type", Set.of("RUN", "STAGE"));
        enums.put("pipeline_subrun_event.state", Set.of("PENDING", "CLAIMED", "APPLIED", "FAILED"));
        enums.put("pipeline_cross_tenant_run_link.mode", Set.of("SYNC", "ASYNC"));
        enums.put("pipeline_cross_tenant_run_link.state", Set.of("PENDING", "CLAIMED", "APPLIED", "FAILED"));
        for (Map.Entry<String, Set<String>> family : enums.entrySet()) {
            int declared = widthOf(scanned, family.getKey());
            int widest =
                    family.getValue().stream().mapToInt(String::length).max().orElseThrow();
            assertTrue(
                    widest <= declared,
                    family.getKey() + " is declared " + declared + " wide while the"
                            + " widest name its enum writes is " + widest + " (" + family.getValue() + ")");
        }

        int loginChars = AccountPolicy.MAX_LOGIN_LENGTH;
        assertTrue(
                loginChars <= widthOf(scanned, "app_user.login_name"),
                "the login-name rule is " + loginChars
                        + " while app_user.login_name is VARCHAR(" + widthOf(scanned, "app_user.login_name")
                        + ") - the two numbers are in different files and nothing else compares them");

        // The hash column is the one width nobody can reach from the Java side: the encoded form is built by
        // the hasher, not by a caller. Producing it twice - once from the shortest password the rules accept
        // and once from a long one - is what makes "255 is room enough" a measurement.
        Argon2PasswordHasher hasher = new Argon2PasswordHasher();
        int shortest = hasher.hash("twelve-char-secret".toCharArray()).length();
        int longest = hasher.hash("p".repeat(4_096).toCharArray()).length();
        assertEquals(
                shortest,
                longest,
                "the encoded form is a fixed salt plus a fixed digest, so a longer"
                        + " password cannot make a longer hash - if this moved, app_user.password_hash has to be"
                        + " re-read with it");
        int hashWidth = widthOf(scanned, "app_user.password_hash");
        assertTrue(
                longest <= hashWidth,
                "the hasher renders " + longest + " characters while"
                        + " app_user.password_hash is declared " + hashWidth + " - on MySQL the row would be refused"
                        + " and nobody could be given an account");

        int actorChars = ("enrollment:" + UUID.randomUUID()).length();
        assertTrue(
                actorChars <= widthOf(scanned, "audit_event.actor"),
                "the longest actor the enrollment path"
                        + " composes is " + actorChars + " characters while audit_event.actor is declared "
                        + widthOf(scanned, "audit_event.actor") + " - the prefix lives in RegisterAgentUseCase:63 and"
                        + " the id it appends is a UUID string");
    }

    /**
     * Every short vocabulary column is constrained by the schema itself, and each constraint is a list of
     * names. That list is a second copy of a Java list: add a new constant to {@code Role} and every Java-side
     * test stays green while both engines refuse the membership row, because SQLite does enforce CHECK even
     * though it ignores widths. This compares the two lists, in both dialects.
     *
     * <p>{@code audit_event.action} left this set in V43: the chain's free vocabulary moved out of a CHECK and
     * into the {@code audit_action} reference table - a foreign key, plus triggers on SQLite - because a new
     * verb used to cost a widened constraint in two dialects and a rebuild of the chain table. Its list is
     * still compared with the Java constants, by {@link AuditActionVocabularyInventoryTest}, against the
     * table's seed rows; it is just no longer a CHECK this class can read.
     */
    @Test
    void theCheckConstrainedVocabulariesAreExactlyTheNamesJavaWrites() throws IOException {
        Map<String, Set<String>> checked = null;
        for (String dialect : DIALECTS) {
            Map<String, Set<String>> declared = checksOf(dialect);
            if (checked == null) {
                checked = declared;
            } else {
                assertEquals(
                        checked,
                        declared,
                        dialect + " constrains a different set of columns, or names a"
                                + " different set of values inside the same constraint - the two engines then accept"
                                + " different rows for one Java value");
            }
        }
        System.out.println("[checks] constrained=" + checked.keySet());

        Map<String, Set<String>> expected = new TreeMap<>();
        expected.put("agent.kind", names(SubjectKind.values()));
        expected.put("mcp_client.role", names(Role.values()));
        expected.put("mcp_server.transport", Set.of("STREAMABLE"));
        expected.put(
                "agent_session_task.failure_kind",
                Set.of(
                        "AGENT_UNREACHABLE",
                        "COMMAND_TIMED_OUT",
                        "RESULT_LOST",
                        "ERROR",
                        "REFUSED",
                        "POLICY_UNSUPPORTED"));
        expected.put("alert_channel.provider", Set.of("GENERIC", "DINGTALK", "WECOM", "FEISHU"));
        expected.put("ip_geo_dataset.source", Set.of("MANUAL", "REMOTE"));
        expected.put("monitor_item.kind", Set.of("HTTP", "SSL", "PORT", "NODE_THRESHOLD", "SERVICE_STATUS"));
        expected.put("monitor_item.status", Set.of("UNKNOWN", "UP", "DOWN"));
        expected.put("monitor_check.status", Set.of("UP", "DOWN"));
        expected.put("monitor_notification.kind", Set.of("DOWN", "RECOVERY"));
        expected.put("monitor_notification.status", Set.of("PENDING", "SENT", "DEAD"));
        expected.put("mcp_server_tool.review_status", names(McpServerTool.ReviewStatus.values()));
        expected.put("mcp_server_tool.risk_class", names(McpServerTool.RiskClass.values()));
        expected.put("kb_document.source_type", names(KbSourceType.values()));
        expected.put("kb_dataset.status", Set.of("ACTIVE", "ARCHIVED"));
        expected.put("ai_model.model_type", Set.of("CHAT", "EMBEDDING"));
        expected.put("agent.active_session_state", names(AgentSessionRegistry.SessionState.values()));
        expected.put("agent_session_task.task_type", names(AgentSessionTaskStore.Type.values()));
        expected.put("agent_session_task.state", names(AgentSessionTaskStore.State.values()));
        expected.put("git_repository.kind", names(RepositoryKind.values()));
        expected.put("git_repository.svn_depth", Set.of("empty", "files", "immediates", "infinity"));
        expected.put("service_definition.run_mode", names(ServiceRunMode.values()));
        expected.put("service_definition.restart_policy", names(ServiceRestartPolicy.values()));
        expected.put("service_runtime.desired_state", names(ServiceDesiredState.values()));
        expected.put("service_runtime.actual_state", names(ServiceActualState.values()));
        expected.put("service_definition.probe_kind", names(ServiceProbeKind.values()));
        expected.put("service_runtime.health", names(ServiceHealth.values()));
        expected.put("alert_channel.kind", names(AlertChannelKind.values()));
        expected.put("alert_rule.rule_type", names(AlertRuleType.values()));
        expected.put("alert_rule.severity", names(AlertSeverity.values()));
        expected.put("alert_state.state", names(AlertStateValue.values()));
        expected.put("alert_event.state", names(AlertEventState.values()));
        expected.put("alert_delivery.kind", names(AlertDeliveryKind.values()));
        expected.put("alert_delivery.status", names(AlertDeliveryStatus.values()));
        expected.put("system_backup.status", names(Status.values()));
        expected.put("app_user.identity_source", names(UserAccount.Origin.values()));
        expected.put("app_user.status", names(UserAccount.Status.values()));
        expected.put("app_membership.role", names(Role.values()));
        expected.put("file_transfer.state", names(TransferLedger.State.values()));
        expected.put("file_transfer.direction", names(FileDirection.values()));
        expected.put("asset.auth_type", names(AssetAuthType.values()));
        expected.put("command_abort.state", names(CommandAbortStore.InstructionState.values()));
        expected.put("command_run.status", names(CommandRunStatus.values()));
        expected.put("script.kind", names(ScriptKind.values()));
        expected.put("script_run.status", names(ScriptRunStatus.values()));
        expected.put("build_run.status", names(BuildRunStatus.values()));
        expected.put("build_release.status", names(BuildReleaseStatus.values()));
        expected.put("build_release_batch.status", names(BuildReleaseBatchStatus.values()));
        expected.put("build_config.build_type", names(BuildType.values()));
        expected.put("menu_item.kind", Set.of("PAGE", "BUTTON"));
        expected.put("tenant_role_scope.kind", Set.of("TENANT", "SELF", "CUSTOM"));
        expected.put("tenant_status.status", names(TenantStatus.values()));
        expected.put("tenant.visibility", names(TenantVisibility.values()));
        expected.put("agent_metric_rollup.metric", names(AgentMetricKind.values()));
        expected.put("agent_upgrade.status", names(AgentUpgradeStatus.values()));
        expected.put("upgrade_job.stage", names(UpgradeStage.values()));
        expected.put("upgrade_job.target", names(UpgradeTarget.values()));
        expected.put("build_release_file.file_action", names(BuildReleaseFileAction.values()));
        expected.put("build_release_file.rollback_state", names(BuildReleaseFileRollbackState.values()));
        expected.put("build_release_rollback.status", names(BuildReleaseRollbackStatus.values()));
        expected.put("build_release_step.step", names(BuildReleaseStepKind.values()));
        expected.put("build_release_step.status", names(BuildReleaseStepStatus.values()));
        expected.put("pipeline_stage_definition.kind", names(PipelineStageKind.values()));
        expected.put("pipeline_stage_definition.run_if", names(PipelineRunIf.values()));
        expected.put("pipeline_stage_definition.failure_policy", names(PipelineFailurePolicy.values()));
        expected.put("pipeline_run.status", names(PipelineRunStatus.values()));
        expected.put("pipeline_run.trigger_source", names(PipelineTriggerSource.values()));
        expected.put("pipeline_run.execution_mode", names(PipelineExecutionMode.values()));
        expected.put("pipeline_stage_run.status", names(PipelineStageStatus.values()));
        expected.put("pipeline_stage_run.row_role", names(PipelineStageRowRole.values()));
        expected.put("pipeline_notification_delivery.status", names(PipelineNotificationStatus.values()));
        expected.put("pipeline_stage_log_chunk.encoding", names(PipelineLogEncoding.values()));
        expected.put("pipeline_stage_run.target_kind", names(PipelineTargetKind.values()));
        expected.put("pipeline_stage_run.cancel_ack_result", names(PipelineCancelResult.values()));
        expected.put("pipeline_trigger.kind", names(PipelineTriggerKind.values()));
        expected.put("pipeline_approval.status", names(PipelineApprovalStatus.values()));
        expected.put("pipeline_approval_vote.decision", Set.of("APPROVE", "REJECT"));
        expected.put(
                "pipeline_chain_trigger.on_status",
                Set.of("SUCCEEDED", "FAILED", "PARTIAL", "ABNORMAL", "CANCELLED", "ANY"));
        expected.put("pipeline_chain_trigger.on_busy", Set.of("SKIP", "QUEUE"));
        expected.put(
                "pipeline_chain_event.state", Set.of("PENDING", "CLAIMED", "STARTED", "SKIPPED", "FAILED", "EXPIRED"));
        expected.put(
                "pipeline_chain_event.on_status",
                Set.of("SUCCEEDED", "FAILED", "PARTIAL", "ABNORMAL", "CANCELLED", "ANY"));
        expected.put(
                "pipeline_chain_event.upstream_status",
                Set.of("SUCCEEDED", "FAILED", "PARTIAL", "ABNORMAL", "CANCELLED"));
        expected.put("pipeline_concurrency_policy.scope", Set.of("TENANT", "DEFINITION", "GLOBAL"));
        expected.put("cross_tenant_invite.invite_type", Set.of("GRANT", "TEMPLATE_SHARE"));
        expected.put("cross_tenant_invite.offered_side", Set.of("UPSTREAM", "DOWNSTREAM"));
        expected.put("pipeline_grant.direction", Set.of("INBOUND", "OUTBOUND"));
        expected.put("pipeline_queue_item.state", Set.of("WAITING", "CLAIMED", "ADMITTED", "EXPIRED", "CANCELLED"));
        expected.put("pipeline_queue_item.subject_type", Set.of("RUN", "STAGE"));
        expected.put("pipeline_resource_lock.holder_type", Set.of("RUN", "STAGE"));
        expected.put("pipeline_subrun_event.state", Set.of("PENDING", "CLAIMED", "APPLIED", "FAILED"));
        expected.put("pipeline_cross_tenant_run_link.mode", Set.of("SYNC", "ASYNC"));
        expected.put("pipeline_cross_tenant_run_link.state", Set.of("PENDING", "CLAIMED", "APPLIED", "FAILED"));
        for (Map.Entry<String, Set<String>> entry : expected.entrySet()) {
            Set<String> declared = checked.get(entry.getKey());
            assertNotNull(
                    declared,
                    entry.getKey() + " used to be constrained by a CHECK naming the enum;"
                            + " without it a value outside the enum is only caught when something reads it back");
            Set<String> projection = REGISTERED_ENUM_PROJECTIONS.get(entry.getKey());
            if (projection != null) {
                assertEquals(
                        projection,
                        declared,
                        entry.getKey() + " no longer matches its registered compatibility projection");
                assertTrue(
                        entry.getValue().containsAll(projection),
                        entry.getKey() + " lost a value its compatibility projection still writes");
                continue;
            }
            assertEquals(
                    entry.getValue(),
                    declared,
                    entry.getKey() + ": the schema names " + declared
                            + " while the Java enum writes " + entry.getValue() + " - whichever side moved, the other"
                            + " one now refuses rows\nIf this is an enum RENAME, the recipe is three versions, not one"
                            + " (HANDOFF §6, decided 2026-11-07): (1) add the new constant in Java AND widen the CHECK"
                            + " list in both dialects, (2) rewrite the rows still holding the old name, (3) narrow the"
                            + " list and delete the old constant. Each of those three trees keeps this equality true,"
                            + " which is why a list that merely temporarily names a constant Java no longer declares"
                            + " reddens here instead of being waved through - a widened list that is never narrowed"
                            + " back is how a dropped value stops being anybody's finding");
        }
        assertEquals(
                expected.keySet(),
                checked.keySet(),
                "the set of CHECK-constrained columns moved."
                        + " Since V43 the audit vocabulary is no longer one of them - it lives in audit_action and is"
                        + " held there by a foreign key instead - and since that dialect convergence the two ledger columns belong to the"
                        + " engine, so the width rule's story about a row that can only be read back by throwing stays closed;"
                        + " if one of these stops being constrained, that story comes back and has to be re-told"
                        + " rather than assumed. This class is the only thing comparing the two dialects' lists: "
                        + checked.keySet());
    }

    /**
     * The audit's answer, kept as a claim rather than a sentence. Every string column whose registered reason
     * names a Java enum has to be refused by the engine, in both dialects - because that is exactly how the two
     * ledger columns slipped through: their reasons said {@code enum|...}, and nothing asked the schema to agree.
     * A new enum-backed column that forgets its constraint is therefore loud at the moment it is added, which is
     * the only difference between a rule and a habit.
     */
    @Test
    void everyColumnWhoseReasonCallsItselfAnEnumIsConstrainedByTheEngine() throws IOException {
        for (String dialect : DIALECTS) {
            Map<String, Set<String>> checked = checksOf(dialect);
            List<String> unguarded = new ArrayList<>();
            int tagged = 0;
            for (Map.Entry<String, String> entry : REASONS.entrySet()) {
                if (!entry.getValue().startsWith("enum|")) {
                    continue;
                }
                tagged++;
                if (!checked.containsKey(entry.getKey())) {
                    unguarded.add(entry.getKey() + " (" + entry.getValue() + ")");
                }
            }
            System.out.println("[enums] dialect=" + dialect + " enumTagged=" + tagged + " constrained=" + checked.size()
                    + " unguarded=" + unguarded);
            assertTrue(
                    unguarded.isEmpty(),
                    "these columns are described in this very file as holding a Java enum,"
                            + " and neither engine refuses a value outside it: " + unguarded
                            + "\nthat is the shape that dialect convergence closed for file_transfer.state and file_transfer.direction - the"
                            + " reason text said enum, the schema did not, and the only thing that met an"
                            + " out-of-domain row was the reader throwing");
        }
    }

    /**
     * The other direction: a constraint nobody explained as an enum is either a domain this file lost track of
     * or a CHECK over something free-form. Both are worth a red, because the first means the account stopped
     * being complete and the second means the engine now refuses rows the code does not know it refuses.
     *
     * <p>There is no second family allowed any more. An earlier decision accepted the audit vocabulary as a
     * {@code verb|}-tagged exception; V43 moved that list into the {@code audit_action} reference table, so
     * every CHECK-constrained column left in the schema is a Java enum and nothing is excused here. A new
     * {@code verb|} row would therefore be a CHECK over free-form text, which is the decision this test asks
     * somebody to make rather than inherit.
     */
    @Test
    void everyEngineConstrainedColumnIsExplainedAsAnEnum() throws IOException {
        for (String dialect : DIALECTS) {
            List<String> unexplained = new ArrayList<>();
            for (String column : checksOf(dialect).keySet()) {
                String reason = REASONS.get(column);
                if (reason == null || !reason.startsWith("enum|")) {
                    unexplained.add(column + " (" + reason + ")");
                }
            }
            assertTrue(
                    unexplained.isEmpty(),
                    "these CHECK-constrained columns are not in this file's account as"
                            + " enum domains: " + unexplained
                            + " - either the account lost one (then the claim above is being met by luck) or someone"
                            + " constrained free-form text, which is a different decision and wants its own row");
        }
    }

    @Test
    void theScanSeesBothDialectsAndTheWholeColumnSet() throws IOException {
        Map<String, String> scanned = scan();
        List<String> families = new ArrayList<>();
        REASONS.values().forEach(reason -> families.add(reason.substring(0, reason.indexOf('|'))));
        System.out.println("[columns] columns=" + scanned.size() + " reasons=" + REASONS.size() + " families="
                + new LinkedHashSet<>(families));

        assertTrue(
                scanned.size() >= BOUNDED_COLUMNS_FLOOR,
                "the scan found " + scanned.size()
                        + " bounded columns, below the floor of " + BOUNDED_COLUMNS_FLOOR + " the account was written"
                        + " against - the instrument is not seeing the migrations, which is not the same finding as an"
                        + " unaccounted column");
        for (String dialect : DIALECTS) {
            assertTrue(
                    scanFor(dialect).size() >= BOUNDED_COLUMNS_FLOOR - 1,
                    "the " + dialect + " side alone"
                            + " yielded " + scanFor(dialect).size() + " columns: the dialect directory is not being"
                            + " read");
        }
        assertEquals(
                REASONS.size(),
                scanned.size(),
                "the account has " + REASONS.size() + " entries while the"
                        + " schema declares " + scanned.size() + " columns; both directions are checked separately, so"
                        + " this can only mean the two lists stopped being the same size");
        assertEquals(
                families.size(),
                REASONS.size(),
                "a reason without its family separator would silently"
                        + " drop a column out of the family-driven checks");
    }

    /** {@code table.column} -> the declared width, or the literal {@code TEXT} when the dialect gave none. */
    private static Map<String, String> scan() throws IOException {
        Map<String, String> out = new TreeMap<>();
        for (String dialect : DIALECTS) {
            out.putAll(scanFor(dialect));
        }
        return out;
    }

    private static Map<String, String> scanFor(String dialect) throws IOException {
        Map<String, String> out = new TreeMap<>();
        for (String migration : migrations(dialect)) {
            String sql = read(dialect, migration);
            // Statement order: a rebuild renames the old table away, creates the new body, copies, drops the
            // old name and renames back. Reading every CREATE first would leave the temporary name in the
            // account and make the schema look larger than it is.
            for (String statement : sql.split(";")) {
                Matcher blocks = CREATE_BLOCK.matcher(statement);
                if (blocks.find()) {
                    String table = blocks.group(1);
                    String body = blocks.group(2);
                    Matcher varchar = COLUMN_VARCHAR.matcher(body);
                    while (varchar.find()) {
                        out.put(table + "." + varchar.group(1), varchar.group(2));
                    }
                    Matcher text = COLUMN_TEXT.matcher(body);
                    while (text.find()) {
                        out.put(table + "." + text.group(1), "TEXT");
                    }
                    continue;
                }
                Matcher dropped =
                        Pattern.compile("DROP TABLE (?:IF EXISTS )?(\\w+)").matcher(statement);
                if (dropped.find()) {
                    String prefix = dropped.group(1) + ".";
                    out.keySet().removeIf(column -> column.startsWith(prefix));
                    continue;
                }
                Matcher renamed =
                        Pattern.compile("ALTER TABLE (\\w+) RENAME TO (\\w+)").matcher(statement);
                if (renamed.find()) {
                    String from = renamed.group(1) + ".";
                    String to = renamed.group(2) + ".";
                    Map<String, String> moved = new TreeMap<>();
                    out.forEach((column, width) -> {
                        if (column.startsWith(from)) {
                            moved.put(to + column.substring(from.length()), width);
                        }
                    });
                    out.keySet().removeIf(column -> column.startsWith(from));
                    out.putAll(moved);
                    continue;
                }
                Matcher altered = ALTER_ADD.matcher(statement);
                if (altered.find()) {
                    String table = altered.group(1);
                    Matcher added = ADDED_VARCHAR.matcher(statement);
                    while (added.find()) {
                        out.put(table + "." + added.group(1), added.group(2));
                    }
                    Matcher addedText = ADDED_TEXT.matcher(statement);
                    while (addedText.find()) {
                        out.put(table + "." + addedText.group(1), "TEXT");
                    }
                    continue;
                }
                Matcher widened = MODIFIED_VARCHAR.matcher(statement);
                if (widened.find()) {
                    out.put(widened.group(1) + "." + widened.group(2), widened.group(3));
                }
            }
        }
        if ("mysql".equals(dialect)) {
            // V114's generated active-key columns are derived from public_key/name, not independent inputs.
            out.remove("agent.active_public_key");
            out.remove("agent.active_name");
        }
        return out;
    }

    /**
     * {@code table.column} -> the names its CHECK constraint allows, sorted, as the table ends up with it. The
     * owner is whichever table the file is talking about: a CREATE TABLE for the dialect that re-declares the
     * table, an ALTER TABLE for the one that can state the constraint in place. Reading only CREATE would file
     * the second engine's constraint under no table at all, which is how a per-dialect difference would have
     * been reported as a difference between the engines rather than between two shapes of the same migration.
     *
     * <p>Two statements take a constraint away again and both matter here: {@code DROP CHECK}/{@code DROP
     * CONSTRAINT} is how MySQL removes the audit vocabulary's CHECK in V43, and a re-declared table is how
     * SQLite rebuilds one - the rebuild replaces the old table and every constraint on it, so the previous
     * copy's entries are dropped before the new body is read. Without either reading the final schema would
     * still be seen carrying constraints V43 removed, which is the one thing this account must not do.
     */
    private static Map<String, Set<String>> checksOf(String dialect) throws IOException {
        Map<String, Set<String>> out = new TreeMap<>();
        Map<String, String> named = new TreeMap<>();
        for (String migration : migrations(dialect)) {
            String table = null;
            List<String> lines = List.of(read(dialect, migration).split("\n"));
            for (int index = 0; index < lines.size(); index++) {
                String line = lines.get(index);
                Matcher renamed =
                        Pattern.compile("ALTER TABLE (\\w+) RENAME TO (\\w+)").matcher(line);
                if (renamed.find()) {
                    String from = renamed.group(1) + ".";
                    String to = renamed.group(2) + ".";
                    Map<String, Set<String>> moved = new TreeMap<>();
                    out.forEach((column, names) -> {
                        if (column.startsWith(from)) {
                            moved.put(to + column.substring(from.length()), names);
                        }
                    });
                    out.keySet().removeIf(column -> column.startsWith(from));
                    out.putAll(moved);
                    named.replaceAll((constraint, column) ->
                            column.startsWith(from) ? to + column.substring(from.length()) : column);
                    table = renamed.group(2);
                    continue;
                }
                Matcher droppedTable =
                        Pattern.compile("DROP TABLE (?:IF EXISTS )?(\\w+)").matcher(line);
                if (droppedTable.find()) {
                    String prefix = droppedTable.group(1) + ".";
                    out.keySet().removeIf(column -> column.startsWith(prefix));
                    continue;
                }
                Matcher created = Pattern.compile("CREATE TABLE (\\w+)|ALTER TABLE (\\w+)")
                        .matcher(line);
                if (created.find()) {
                    table = created.group(1) != null ? created.group(1) : created.group(2);
                    if (created.group(1) != null) {
                        String restated = table;
                        out.keySet().removeIf(column -> column.startsWith(restated + "."));
                    }
                }
                Matcher dropped =
                        Pattern.compile("DROP (?:CHECK|CONSTRAINT) (\\w+)").matcher(line);
                while (dropped.find()) {
                    String column = named.remove(dropped.group(1));
                    if (column != null) {
                        out.remove(column);
                    }
                }
                String statement = statement(lines, index);
                Matcher check = CHECK_LIST.matcher(statement);
                while (check.find()) {
                    List<String> names = new ArrayList<>();
                    for (String quoted : check.group(2).split(",")) {
                        names.add(quoted.trim().replace("'", ""));
                    }
                    String column = table + "." + check.group(1);
                    out.put(column, new LinkedHashSet<>(names));
                    Matcher constraint =
                            Pattern.compile("CONSTRAINT (\\w+) CHECK").matcher(statement);
                    if (constraint.find()) {
                        named.put(constraint.group(1), column);
                    } else if (index > 0) {
                        // The constraint's name can sit on the line above its CHECK.
                        Matcher onItsOwnLine =
                                Pattern.compile("CONSTRAINT (\\w+)\\s*$").matcher(lines.get(index - 1));
                        if (onItsOwnLine.find()) {
                            named.put(onItsOwnLine.group(1), column);
                        }
                    }
                }
            }
        }
        return out;
    }

    /**
     * The text of the statement a line opens: the line itself plus the lines its parentheses keep open.
     *
     * <p>A CHECK constraint that wraps over several lines is still one statement, and the instrument that
     * reads the final schema has to read it whole. A half-read constraint is invisible to the scan, and the
     * two engines then look like they disagree about a column they constrain identically - which is how the
     * V158 rebuild of {@code agent_session_task} made SQLite's {@code failure_kind} disappear from the
     * account while MySQL's stayed.
     */
    private static String statement(List<String> lines, int index) {
        String line = lines.get(index);
        if (!line.contains("CHECK (")) {
            return line;
        }
        StringBuilder text = new StringBuilder(line);
        int depth = depth(text.toString());
        for (int next = index + 1; depth > 0 && next < lines.size(); next++) {
            text.append('\n').append(lines.get(next));
            depth = depth(text.toString());
        }
        return text.toString();
    }

    /** How many parentheses are still open in a piece of SQL. */
    private static int depth(String text) {
        int depth = 0;
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            if (character == '(') {
                depth++;
            } else if (character == ')') {
                depth--;
            }
        }
        return depth;
    }

    private static int widthOf(Map<String, String> scanned, String column) {
        String declared = scanned.get(column);
        assertNotNull(declared, column + " is registered here but the scan did not find it");
        try {
            return Integer.parseInt(declared);
        } catch (NumberFormatException _) {
            throw new AssertionError(column + " declares no width (" + declared + ") but a family check"
                    + " assumed one - register it as the divergence it is instead");
        }
    }

    private static Set<String> names(Enum<?>[] values) {
        Set<String> out = new LinkedHashSet<>();
        for (Enum<?> value : values) {
            out.add(value.name());
        }
        return out;
    }

    /**
     * The .sql files of one dialect, in version order.
     *
     * <p>The names come from the built resources directory on disk, not from listing the classpath: by the
     * time the two full gates reach this module, {@code next-infra-jdbc} has been packaged, and a jar entry is
     * not a filesystem path. Measured 2026-11-05 — the classpath listing that {@code SchemaParityTest} uses
     * works under {@code -pl :next-archtests -am test}, where siblings are still {@code target/classes}, and
     * throws {@code FileSystemNotFoundException} inside {@code clean verify}. The text of every file is still
     * read through the classloader, so what gets asserted is what Flyway will load.
     */
    private static List<String> migrations(String dialect) {
        Path dir = null;
        Path here = Path.of(System.getProperty("user.dir"));
        List<Path> roots = new ArrayList<>();
        roots.add(here);
        if (here.getParent() != null) {
            roots.add(here.getParent());
        }
        for (Path root : roots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (var modules = Files.list(root)) {
                dir = modules.map(module -> module.resolve("target")
                                .resolve("classes")
                                .resolve("db")
                                .resolve("migration")
                                .resolve(dialect))
                        .filter(Files::isDirectory)
                        .findFirst()
                        .orElse(null);
            } catch (IOException unreadable) {
                throw new UncheckedIOException("cannot walk " + root, unreadable);
            }
            if (dir != null) {
                break;
            }
        }
        assertNotNull(
                dir,
                "no */target/classes/db/migration/" + dialect + " on disk - the module whose"
                        + " migrations this class reads was not built here, so the scan would be comparing nothing");
        try (var files = Files.list(dir)) {
            return files.map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(".sql"))
                    .sorted(Comparator.comparingInt(BoundedColumnInventoryTest::versionOf))
                    .toList();
        } catch (IOException unreadable) {
            throw new UncheckedIOException("cannot list " + dir, unreadable);
        }
    }

    private static int versionOf(String name) {
        return Integer.parseInt(name.substring(1, name.indexOf("__")));
    }

    private static String read(String dialect, String migration) throws IOException {
        try (InputStream in = BoundedColumnInventoryTest.class
                .getClassLoader()
                .getResourceAsStream("db/migration/" + dialect + "/" + migration)) {
            assertTrue(in != null, "cannot read " + dialect + "/" + migration + " from the classpath");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .replace("${quote}", "")
                    .replaceAll("(?m)^\\s*--.*$", "");
        }
    }
}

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
package com.lightningpom.pipeline.infra.jdbc.pipeline;

import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.pipeline.RunIdentity;
import com.lightningpom.core.pipeline.RunLease;
import com.lightningpom.core.pipeline.RunState;
import com.lightningpom.core.pipeline.RunTiming;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelResult;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineExecutionMode;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationDelivery;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineStageExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageLogChunk;
import com.lightningpom.pipeline.core.pipeline.PipelineStageOrchestration;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineTargetKind;
import com.lightningpom.pipeline.core.pipeline.StageConfigSnapshot;
import com.lightningpom.pipeline.core.pipeline.StageIdentity;
import com.lightningpom.pipeline.core.pipeline.StageOutcome;
import com.lightningpom.pipeline.core.pipeline.StageTarget;
import com.lightningpom.pipeline.core.pipeline.StageTiming;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Row mapping for the pipeline aggregate, kept separate from its SQL mutations. */
final class JdbcPipelineRows {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private JdbcPipelineRows() {}

    static PipelineDefinition mapDefinition(ResultSet row, int index) throws SQLException {
        return new PipelineDefinition(
                UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("tenant_id")),
                row.getString("name"),
                row.getString("description"),
                row.getBoolean("enabled"),
                row.getInt("definition_version"),
                row.getLong("next_run_no"),
                row.getString("created_by"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                row.getString("updated_by"),
                Instant.ofEpochMilli(row.getLong("updated_at_epoch_millis")),
                instant(row, "deleted_at_epoch_millis"),
                List.of(),
                options(row));
    }

    static PipelineStageDefinition mapStageDefinition(ResultSet row, int index) throws SQLException {
        String json = row.getString("config_json");
        PipelineStageConfig config;
        try {
            config = MAPPER.readValue(json, PipelineStageConfig.class);
        } catch (JacksonException | IllegalArgumentException e) {
            throw new IllegalStateException("stored pipeline stage config is invalid", e);
        }
        PipelineDependency[] dependencies =
                MAPPER.readValue(row.getString("depends_on_json"), PipelineDependency[].class);
        PipelineStageOrchestration orchestration =
                MAPPER.readValue(row.getString("orchestration_json"), PipelineStageOrchestration.class);
        return new PipelineStageDefinition(
                UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("tenant_id")),
                UUID.fromString(row.getString("definition_id")),
                row.getString("stage_key"),
                enumValue(row, "kind", PipelineStageKind.class),
                row.getInt("position_index"),
                row.getInt("config_version"),
                config,
                json,
                orchestration.failurePolicy() == null
                        ? enumValue(row, "failure_policy", PipelineFailurePolicy.class)
                        : orchestration.failurePolicy(),
                enumValue(row, "run_if", PipelineRunIf.class),
                row.getInt("timeout_seconds"),
                row.getBoolean("enabled"),
                row.getString("parallel_group"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                Instant.ofEpochMilli(row.getLong("updated_at_epoch_millis")),
                List.of(dependencies),
                orchestration);
    }

    static PipelineRun mapRun(ResultSet row, int index) throws SQLException {
        PipelineRunExecution execution = new PipelineRunExecution(
                uuid(row, "parent_run_id"),
                uuid(row, "root_run_id"),
                uuid(row, "parent_stage_run_id"),
                row.getInt("call_depth"),
                row.getInt("chain_depth"),
                uuid(row, "chain_trigger_id"),
                row.getString("parameters_json"),
                row.getString("outputs_json"),
                row.getString("concurrency_key"),
                queueState(row, "queue_state"),
                row.getInt("priority"),
                instant(row, "queued_at_epoch_millis"),
                instant(row, "queue_expires_at_epoch_millis"),
                instant(row, "chain_enqueued_at_epoch_millis"),
                integer(row, "definition_revision"),
                row.getInt("definition_format_version"),
                enumValue(row, "execution_mode", PipelineExecutionMode.class));
        return new PipelineRun(
                new RunIdentity(
                        UUID.fromString(row.getString("id")),
                        UUID.fromString(row.getString("tenant_id")),
                        UUID.fromString(row.getString("definition_id")),
                        row.getInt("definition_version"),
                        row.getString("definition_snapshot_json"),
                        row.getLong("run_no"),
                        enumValue(row, "trigger_source", PipelineTriggerSource.class),
                        row.getString("triggered_by"),
                        row.getString("idempotency_key"),
                        uuid(row, "rerun_of")),
                new RunState(
                        enumValue(row, "status", PipelineRunStatus.class),
                        instant(row, "cancel_requested_at_epoch_millis"),
                        instant(row, "cancel_deadline_at_epoch_millis"),
                        instant(row, "started_at_epoch_millis"),
                        instant(row, "ended_at_epoch_millis"),
                        row.getString("error_code"),
                        row.getString("error_message")),
                new RunLease(
                        row.getString("lease_owner_instance_id"),
                        instant(row, "lease_expires_at_epoch_millis"),
                        instant(row, "heartbeat_at_epoch_millis"),
                        row.getLong("fencing_token")),
                new RunTiming(
                        Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                        Instant.ofEpochMilli(row.getLong("updated_at_epoch_millis"))),
                execution);
    }

    static PipelineStageRun mapStageRun(ResultSet row, int index) throws SQLException {
        PipelineStageExecution execution = new PipelineStageExecution(
                row.getString("instance_key"),
                row.getInt("instance_index"),
                row.getString("matrix_values_json"),
                row.getInt("max_attempts"),
                row.getInt("current_attempt"),
                instant(row, "next_retry_at_epoch_millis"),
                row.getString("last_failure_code"),
                enumValue(row, "row_role", PipelineStageRowRole.class),
                uuid(row, "aggregate_stage_run_id"),
                uuid(row, "parent_stage_run_id"),
                uuid(row, "sub_run_id"),
                row.getString("condition_result"),
                row.getString("join_result"),
                row.getString("outputs_json"),
                row.getString("concurrency_key"),
                queueState(row, "queue_state"),
                row.getInt("priority"),
                instant(row, "queued_at_epoch_millis"),
                instant(row, "queue_expires_at_epoch_millis"),
                row.getString("claim_token"),
                instant(row, "claim_expires_at_epoch_millis"));
        return new PipelineStageRun(
                new StageIdentity(
                        UUID.fromString(row.getString("id")),
                        UUID.fromString(row.getString("tenant_id")),
                        UUID.fromString(row.getString("run_id")),
                        uuid(row, "stage_definition_id"),
                        row.getString("stage_key"),
                        row.getInt("attempt"),
                        row.getString("target_key")),
                new StageTarget(
                        nullableEnumValue(row, "target_kind", PipelineTargetKind.class),
                        uuid(row, "target_id"),
                        uuid(row, "upstream_stage_run_id"),
                        uuid(row, "build_run_id"),
                        uuid(row, "release_batch_id"),
                        uuid(row, "script_run_id"),
                        uuid(row, "command_run_id"),
                        uuid(row, "notification_delivery_id"),
                        uuid(row, "runner_id")),
                new StageConfigSnapshot(
                        row.getInt("config_version"),
                        row.getString("config_json"),
                        row.getString("resolved_config_json")),
                new StageOutcome(
                        enumValue(row, "status", PipelineStageStatus.class),
                        row.getLong("log_cursor"),
                        row.getLong("log_bytes"),
                        row.getLong("build_log_cursor"),
                        row.getBoolean("log_truncated"),
                        row.getInt("artifact_count"),
                        row.getString("error_code"),
                        row.getString("error_message"),
                        row.getString("reason")),
                new StageTiming(
                        instant(row, "timeout_deadline_at_epoch_millis"),
                        instant(row, "cancel_requested_at_epoch_millis"),
                        row.getString("cancel_ack_token"),
                        instant(row, "cancel_ack_at_epoch_millis"),
                        nullableEnumValue(row, "cancel_ack_result", PipelineCancelResult.class),
                        instant(row, "started_at_epoch_millis"),
                        instant(row, "ended_at_epoch_millis"),
                        Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                        Instant.ofEpochMilli(row.getLong("updated_at_epoch_millis"))),
                execution);
    }

    static PipelineStageLogChunk mapChunk(ResultSet row, int index) throws SQLException {
        return new PipelineStageLogChunk(
                UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("tenant_id")),
                UUID.fromString(row.getString("run_id")),
                UUID.fromString(row.getString("stage_run_id")),
                row.getLong("seq_start"),
                row.getLong("seq_end"),
                row.getString("encoding"),
                row.getString("content"),
                row.getLong("bytes"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                row.getInt("attempt"));
    }

    static PipelineArtifactIndex mapArtifact(ResultSet row, int index) throws SQLException {
        return new PipelineArtifactIndex(
                UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("tenant_id")),
                UUID.fromString(row.getString("run_id")),
                UUID.fromString(row.getString("stage_run_id")),
                UUID.fromString(row.getString("build_run_id")),
                UUID.fromString(row.getString("config_id")),
                row.getLong("build_no"),
                UUID.fromString(row.getString("runner_id")),
                row.getString("artifact_root"),
                row.getString("manifest_path"),
                row.getString("manifest_sha256"),
                row.getInt("file_count"),
                row.getLong("total_bytes"),
                instant(row, "expires_at_epoch_millis"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                row.getInt("attempt"));
    }

    static PipelineNotificationDelivery mapNotification(ResultSet row, int index) throws SQLException {
        return new PipelineNotificationDelivery(
                UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("tenant_id")),
                UUID.fromString(row.getString("stage_run_id")),
                UUID.fromString(row.getString("channel_id")),
                instant(row, "send_started_at_epoch_millis"),
                enumValue(row, "status", PipelineNotificationStatus.class),
                row.getInt("attempts"),
                instant(row, "next_attempt_at_epoch_millis"),
                instant(row, "last_attempt_at_epoch_millis"),
                row.getString("last_error"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                Instant.ofEpochMilli(row.getLong("updated_at_epoch_millis")));
    }

    private static PipelineDefinitionOptions options(ResultSet row) throws SQLException {
        try {
            List<PipelineParameter> parameters = JdbcPipelineJson.parameters(MAPPER, row.getString("parameters_json"));
            PipelineConcurrency concurrency = JdbcPipelineJson.concurrency(MAPPER, row.getString("concurrency_json"));
            return new PipelineDefinitionOptions(
                    row.getInt("definition_format_version"),
                    row.getInt("max_parallel_stages"),
                    row.getInt("max_parallel_instances"),
                    enumValue(row, "default_failure_policy", PipelineFailurePolicy.class),
                    row.getInt("run_timeout_seconds"),
                    parameters,
                    concurrency);
        } catch (JacksonException | IllegalArgumentException invalid) {
            throw new IllegalStateException("stored pipeline definition options are invalid", invalid);
        }
    }

    private static PipelineQueueState queueState(ResultSet row, String column) throws SQLException {
        return nullableEnumValue(row, column, PipelineQueueState.class);
    }

    /**
     * One stored enum value, with the table's own vocabulary named when this build has no branch for it.
     *
     * <p>{@code valueOf} on its own answers {@code "No enum constant ..."} with no column name, which a rolling
     * deployment reads as a mystery 500. The wrapper keeps the same refusal - a value this build does not know
     * is never guessed at or nulled into a consumer - but makes the row and column part of the message.
     */
    static <E extends Enum<E>> E enumValue(ResultSet row, String column, Class<E> type) throws SQLException {
        String value = row.getString(column);
        if (value == null) {
            throw new IllegalStateException("stored " + type.getSimpleName() + " value in column '" + column
                    + "' is null, and this column is not nullable");
        }
        return parse(value, column, type);
    }

    static <E extends Enum<E>> E nullableEnumValue(ResultSet row, String column, Class<E> type) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : parse(value, column, type);
    }

    private static <E extends Enum<E>> E parse(String value, String column, Class<E> type) {
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException unknown) {
            throw new IllegalStateException(
                    "stored " + type.getSimpleName() + " value '" + value + "' in column '" + column
                            + "' is not known to this build",
                    unknown);
        }
    }

    private static Integer integer(ResultSet row, String column) throws SQLException {
        int value = row.getInt(column);
        return row.wasNull() ? null : value;
    }

    private static UUID uuid(ResultSet row, String column) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : UUID.fromString(value);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : Instant.ofEpochMilli(value);
    }

    static final String RUN_COLUMNS =
            "tenant_id, id, definition_id, definition_version, definition_snapshot_json, run_no, status,"
                    + " trigger_source, triggered_by, idempotency_key, rerun_of, cancel_requested_at_epoch_millis,"
                    + " cancel_deadline_at_epoch_millis, started_at_epoch_millis, ended_at_epoch_millis, error_code,"
                    + " error_message, lease_owner_instance_id, lease_expires_at_epoch_millis, heartbeat_at_epoch_millis,"
                    + " fencing_token, created_at_epoch_millis, updated_at_epoch_millis, parent_run_id, root_run_id,"
                    + " parent_stage_run_id, call_depth, chain_depth, chain_trigger_id, parameters_json, outputs_json,"
                    + " concurrency_key, queue_state, priority, queued_at_epoch_millis, queue_expires_at_epoch_millis,"
                    + " chain_enqueued_at_epoch_millis, definition_revision, definition_format_version, execution_mode";
}

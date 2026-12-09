package com.lightningpom.infra.jdbc.pipeline;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.core.pipeline.PipelineCancelResult;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineDefinition;
import com.lightningpom.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.core.pipeline.PipelineDisabledException;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineJson;
import com.lightningpom.core.pipeline.PipelineLogEncoding;
import com.lightningpom.core.pipeline.PipelineNameTakenException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineNotificationDelivery;
import com.lightningpom.core.pipeline.PipelineQueueState;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineRunCreation;
import com.lightningpom.core.pipeline.PipelineRunPage;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageDefinition;
import com.lightningpom.core.pipeline.PipelineStageLogChunk;
import com.lightningpom.core.pipeline.PipelineStageRetryRequest;
import com.lightningpom.core.pipeline.PipelineStageRowRole;
import com.lightningpom.core.pipeline.PipelineStageRun;
import com.lightningpom.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.core.pipeline.PipelineStageStatus;
import com.lightningpom.core.pipeline.PipelineStageUpstreamArtifact;
import com.lightningpom.core.pipeline.PipelineState;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.infra.jdbc.ConstraintViolations;
import com.lightningpom.infra.jdbc.DatabaseVendor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** JDBC persistence for the pipeline aggregate. All multi-row mutations run inside the caller's unit of work. */
public class JdbcPipelineStore implements PipelineStore {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String DEFINITION_COLUMNS =
            "tenant_id, id, name, description, enabled, definition_version, next_run_no, created_by,"
                    + " created_at_epoch_millis, updated_by, updated_at_epoch_millis, deleted_at_epoch_millis,"
                    + " definition_format_version, max_parallel_stages, max_parallel_instances, default_failure_policy,"
                    + " run_timeout_seconds, parameters_json, concurrency_json";
    private static final String STAGE_DEFINITION_COLUMNS =
            "tenant_id, id, definition_id, stage_key, kind, position_index, config_version, config_json,"
                    + " failure_policy, run_if, timeout_seconds, enabled, parallel_group, created_at_epoch_millis,"
                    + " updated_at_epoch_millis, depends_on_json, orchestration_json";
    static final String RUN_COLUMNS =
            "tenant_id, id, definition_id, definition_version, definition_snapshot_json, run_no, status,"
                    + " trigger_source, triggered_by, idempotency_key, rerun_of, cancel_requested_at_epoch_millis,"
                    + " cancel_deadline_at_epoch_millis, started_at_epoch_millis, ended_at_epoch_millis, error_code,"
                    + " error_message, lease_owner_instance_id, lease_expires_at_epoch_millis, heartbeat_at_epoch_millis,"
                    + " fencing_token, created_at_epoch_millis, updated_at_epoch_millis, parent_run_id, root_run_id,"
                    + " parent_stage_run_id, call_depth, chain_depth, chain_trigger_id, parameters_json, outputs_json,"
                    + " concurrency_key, queue_state, priority, queued_at_epoch_millis, queue_expires_at_epoch_millis,"
                    + " chain_enqueued_at_epoch_millis, definition_revision, definition_format_version, execution_mode";
    private static final String STAGE_RUN_COLUMNS =
            "tenant_id, id, run_id, stage_definition_id, stage_key, attempt, target_key, target_kind, target_id,"
                    + " status, config_version, config_json, resolved_config_json, upstream_stage_run_id, build_run_id,"
                    + " release_batch_id, script_run_id, command_run_id, notification_delivery_id, runner_id, log_cursor,"
                    + " log_bytes, build_log_cursor, log_truncated, artifact_count, error_code, error_message, reason,"
                    + " timeout_deadline_at_epoch_millis, cancel_requested_at_epoch_millis, cancel_ack_token,"
                    + " cancel_ack_at_epoch_millis, cancel_ack_result, started_at_epoch_millis, ended_at_epoch_millis,"
                    + " created_at_epoch_millis, updated_at_epoch_millis, release_batch_ids_json, instance_key,"
                    + " instance_index, matrix_values_json, max_attempts, current_attempt, next_retry_at_epoch_millis,"
                    + " last_failure_code, row_role, aggregate_stage_run_id, parent_stage_run_id, sub_run_id,"
                    + " condition_result, join_result, outputs_json, concurrency_key, queue_state, priority,"
                    + " queued_at_epoch_millis, queue_expires_at_epoch_millis, claim_token, claim_expires_at_epoch_millis";
    /** The same list for a query that joins another table and therefore cannot leave the columns unqualified. */
    private static final String STAGE_RUN_COLUMNS_QUALIFIED = "s." + STAGE_RUN_COLUMNS.replace(", ", ", s.");

    private static final String ARTIFACT_COLUMNS =
            "tenant_id, id, run_id, stage_run_id, build_run_id, config_id, build_no, runner_id, artifact_root,"
                    + " manifest_path, manifest_sha256, file_count, total_bytes, expires_at_epoch_millis,"
                    + " created_at_epoch_millis, attempt";
    private static final String INSERT_ARTIFACT =
            "INSERT INTO pipeline_artifact_index (" + ARTIFACT_COLUMNS + ") SELECT "
                    + placeholders(ARTIFACT_COLUMNS.split(",").length)
                    + " FROM pipeline_run r WHERE r.tenant_id = ? AND r.id = ? AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED')";
    private static final String SELECT_ARTIFACT =
            "SELECT " + ARTIFACT_COLUMNS + " FROM pipeline_artifact_index WHERE tenant_id = ? AND id = ?";
    private static final String UPDATE_STAGE_ARTIFACT_COUNT =
            "UPDATE pipeline_stage_run SET artifact_count = (SELECT COUNT(*) FROM pipeline_artifact_index a"
                    + " WHERE a.tenant_id = pipeline_stage_run.tenant_id AND a.stage_run_id = pipeline_stage_run.id),"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?";
    private static final String NOTIFICATION_COLUMNS =
            "tenant_id, id, stage_run_id, channel_id, send_started_at_epoch_millis, status, attempts,"
                    + " next_attempt_at_epoch_millis, last_attempt_at_epoch_millis, last_error,"
                    + " created_at_epoch_millis, updated_at_epoch_millis";
    private static final String INSERT_NOTIFICATION =
            "INSERT INTO pipeline_notification_delivery (" + NOTIFICATION_COLUMNS + ") SELECT "
                    + placeholders(NOTIFICATION_COLUMNS.split(",").length)
                    + " FROM pipeline_run r JOIN pipeline_stage_run s"
                    + " ON s.tenant_id = r.tenant_id AND s.run_id = r.id"
                    + " WHERE r.tenant_id = ? AND s.id = ? AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED')";

    private static final String UPDATE_DEFINITION =
            "UPDATE pipeline_definition SET name = ?, description = ?, enabled = ?, definition_version = ?,"
                    + " updated_by = ?, updated_at_epoch_millis = ?, definition_format_version = ?,"
                    + " max_parallel_stages = ?, max_parallel_instances = ?, default_failure_policy = ?,"
                    + " run_timeout_seconds = ?, parameters_json = ?, concurrency_json = ?"
                    + " WHERE tenant_id = ? AND id = ? AND deleted_at_epoch_millis IS NULL";
    private static final String DELETE_STAGE_DEFINITIONS =
            "DELETE FROM pipeline_stage_definition WHERE tenant_id = ? AND definition_id = ?";
    private static final String UPDATE_DEFINITION_ENABLED =
            "UPDATE pipeline_definition SET enabled = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND deleted_at_epoch_millis IS NULL";
    private static final String SOFT_DELETE_DEFINITION =
            "UPDATE pipeline_definition SET deleted_at_epoch_millis = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND deleted_at_epoch_millis IS NULL"
                    + " AND NOT EXISTS (SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_definition.tenant_id"
                    + " AND r.definition_id = pipeline_definition.id AND r.status IN ('QUEUED','RUNNING','PAUSED','CANCELLING'))";
    private static final String START_RUN = "UPDATE pipeline_run SET status = 'RUNNING', started_at_epoch_millis = ?,"
            + " active_slot = ?,"
            + " queue_state = CASE WHEN definition_format_version = 2 THEN 'ADMITTED' ELSE queue_state END,"
            + " lease_owner_instance_id = ?, lease_expires_at_epoch_millis = ?, heartbeat_at_epoch_millis = ?,"
            + " fencing_token = fencing_token + 1, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND status = 'QUEUED' AND fencing_token = ?"
            + " AND (definition_format_version = 1 OR queue_state IN ('WAITING','ADMITTED'))";
    private static final String SELECT_RUN_SLOT_INPUT =
            "SELECT definition_format_version, concurrency_key FROM pipeline_run WHERE tenant_id = ? AND id = ?";
    /** The same 1..100 range the definition validator accepts for maxActiveRuns. */
    private static final int MAX_ACTIVE_SLOTS = 100;

    private static final String RESUME_RUN = "UPDATE pipeline_run SET status = 'RUNNING',"
            + " lease_expires_at_epoch_millis = ?, heartbeat_at_epoch_millis = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND status = 'PAUSED' AND fencing_token = ?";
    private static final String PAUSE_RUN_FOR_APPROVAL =
            "UPDATE pipeline_run SET status = 'PAUSED', lease_expires_at_epoch_millis = ?,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND status = 'RUNNING'"
                    + " AND fencing_token = ?";
    private static final String WAIT_STAGE_APPROVAL_PIPELINE =
            "UPDATE pipeline_stage_run SET status = 'WAITING_APPROVAL',"
                    + " timeout_deadline_at_epoch_millis = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND run_id = ? AND id = ? AND status = 'RUNNING'"
                    + " AND EXISTS (SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.status = 'RUNNING' AND r.fencing_token = ?)";
    private static final String RENEW_RUN_LEASE =
            "UPDATE pipeline_run SET lease_expires_at_epoch_millis = ?, heartbeat_at_epoch_millis = ?,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
                    + " AND status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING') AND fencing_token = ?"
                    + " AND lease_owner_instance_id = ?";
    private static final String TAKE_OVER_RUN_LEASE =
            "UPDATE pipeline_run SET lease_owner_instance_id = ?, lease_expires_at_epoch_millis = ?,"
                    + " heartbeat_at_epoch_millis = ?, fencing_token = fencing_token + 1,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
                    + " AND status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING') AND fencing_token = ?";
    private static final String REOPEN_RUN_FOR_STAGE_RETRY = "UPDATE pipeline_run SET status = 'QUEUED',"
            + " active_slot = NULL, queue_state = 'WAITING', queued_at_epoch_millis = ?, queue_expires_at_epoch_millis = NULL,"
            + " outputs_json = '{}', ended_at_epoch_millis = NULL, error_code = NULL, error_message = NULL,"
            + " cancel_requested_at_epoch_millis = NULL, cancel_deadline_at_epoch_millis = NULL,"
            + " lease_owner_instance_id = NULL, lease_expires_at_epoch_millis = NULL, heartbeat_at_epoch_millis = NULL,"
            + " fencing_token = fencing_token + 1, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND status = ? AND ended_at_epoch_millis IS NOT NULL";
    private static final String SELECT_STAGE_RETRY_REQUEST =
            "SELECT tenant_id, id, run_id, stage_run_id, instance_key, target_key, idempotency_key,"
                    + " request_sha256, result_attempt, created_at_epoch_millis"
                    + " FROM pipeline_stage_retry_request WHERE tenant_id = ? AND run_id = ? AND idempotency_key = ?";
    private static final String INSERT_STAGE_RETRY_REQUEST = "INSERT INTO pipeline_stage_retry_request"
            + " (tenant_id, id, run_id, stage_run_id, instance_key, target_key, idempotency_key, request_sha256,"
            + " result_attempt, created_at_epoch_millis) SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?"
            + " WHERE NOT EXISTS (SELECT 1 FROM pipeline_stage_retry_request"
            + " WHERE tenant_id = ? AND run_id = ? AND idempotency_key = ?)";
    private static final RowMapper<PipelineStageRetryRequest> STAGE_RETRY_REQUEST_MAPPER =
            (row, index) -> new PipelineStageRetryRequest(
                    UUID.fromString(row.getString("id")),
                    UUID.fromString(row.getString("tenant_id")),
                    UUID.fromString(row.getString("run_id")),
                    UUID.fromString(row.getString("stage_run_id")),
                    row.getString("instance_key"),
                    row.getString("target_key"),
                    row.getString("idempotency_key"),
                    row.getString("request_sha256"),
                    row.getObject("result_attempt", Integer.class),
                    Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")));
    private static final String FINISH_RUN =
            "UPDATE pipeline_run SET status = ?, error_code = ?, error_message = ?, ended_at_epoch_millis = ?,"
                    + " active_slot = NULL, lease_owner_instance_id = NULL, lease_expires_at_epoch_millis = NULL,"
                    + " heartbeat_at_epoch_millis = NULL, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status IN (%s)"
                    + " AND fencing_token = ?";
    private static final String REQUEST_RUN_CANCEL =
            "UPDATE pipeline_run SET cancel_requested_at_epoch_millis = ?, cancel_deadline_at_epoch_millis = ?,"
                    + " status = CASE WHEN definition_format_version = 2 THEN 'CANCELLING' ELSE status END,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
                    + " AND status IN ('QUEUED', 'RUNNING', 'PAUSED') AND cancel_requested_at_epoch_millis IS NULL";
    private static final String START_STAGE =
            "UPDATE pipeline_stage_run SET status = 'RUNNING', started_at_epoch_millis = ?,"
                    + " queue_state = 'ADMITTED', claim_token = NULL, claim_expires_at_epoch_millis = NULL,"
                    + " timeout_deadline_at_epoch_millis = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status = 'QUEUED' AND EXISTS ("
                    + " SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED'))";
    private static final String FINISH_STAGE =
            "UPDATE pipeline_stage_run SET status = ?, error_code = ?, error_message = ?, reason = ?,"
                    + " ended_at_epoch_millis = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND run_id = ? AND id = ?"
                    + " AND status IN (%s) AND EXISTS ("
                    + " SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING'))";
    private static final String LINK_STAGE_TARGETS =
            "UPDATE pipeline_stage_run SET build_run_id = COALESCE(build_run_id, ?),"
                    + " release_batch_id = COALESCE(release_batch_id, ?),"
                    + " script_run_id = COALESCE(script_run_id, ?), command_run_id = COALESCE(command_run_id, ?),"
                    + " notification_delivery_id = COALESCE(notification_delivery_id, ?),"
                    + " runner_id = COALESCE(runner_id, ?), upstream_stage_run_id = COALESCE(upstream_stage_run_id, ?),"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND EXISTS ("
                    + " SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED'))";
    private static final String LINK_STAGE_SUBRUN =
            "UPDATE pipeline_stage_run SET sub_run_id = COALESCE(sub_run_id, ?), updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND EXISTS ("
                    + " SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED'))";
    private static final String INSERT_UPSTREAM_ARTIFACT =
            "INSERT INTO pipeline_stage_upstream_artifact (tenant_id, id, run_id, stage_run_id,"
                    + " upstream_stage_run_id, artifact_index_id, created_at_epoch_millis)"
                    + " SELECT ?, ?, ?, ?, ?, ?, ? FROM pipeline_run r WHERE r.tenant_id = ?"
                    + " AND r.id = ? AND r.fencing_token = ? AND r.status IN ('QUEUED','RUNNING','PAUSED')"
                    + " AND EXISTS (SELECT 1 FROM pipeline_stage_run s WHERE s.tenant_id = r.tenant_id"
                    + " AND s.id = ? AND s.run_id = r.id)";
    private static final String SET_RELEASE_BATCH_IDS =
            "UPDATE pipeline_stage_run SET release_batch_ids_json = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND release_batch_ids_json IS NULL"
                    + " AND EXISTS (SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED','RUNNING','PAUSED'))";
    private static final String SELECT_RELEASE_BATCH_IDS =
            "SELECT release_batch_ids_json FROM pipeline_stage_run WHERE tenant_id = ? AND id = ?";
    private static final String REQUEST_STAGE_CANCEL =
            "UPDATE pipeline_stage_run SET cancel_requested_at_epoch_millis = ?, cancel_ack_token = ?,"
                    + " cancel_ack_result = 'PENDING', updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status = 'RUNNING'"
                    + " AND cancel_requested_at_epoch_millis IS NULL";
    // The late acknowledgement: the run is already terminal, so no status changes - only the machine's answer
    // is attached to the stage row and the token has to match the one a stop frame actually carried.
    private static final String RECORD_LATE_CANCEL_ACK =
            "UPDATE pipeline_stage_run SET cancel_ack_at_epoch_millis = ?, cancel_ack_result = ?,"
                    + " cancel_ack_token = COALESCE(cancel_ack_token, ?), updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND run_id = ? AND id = ? AND attempt = ?"
                    + " AND cancel_ack_at_epoch_millis IS NULL"
                    + " AND (cancel_ack_token IS NULL OR cancel_ack_token = ?)"
                    + " AND (status IN ('SUCCEEDED','FAILED','SKIPPED','CANCELLED','PARTIAL','ABNORMAL')"
                    + " OR EXISTS (SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.status NOT IN ('QUEUED', 'RUNNING', 'PAUSED')))";
    private static final String ACKNOWLEDGE_STAGE_CANCEL = "UPDATE pipeline_stage_run SET status = CASE"
            + " WHEN ? AND ? THEN 'PARTIAL'"
            + " WHEN ? AND error_code = 'TIMEOUT' THEN 'FAILED'"
            + " WHEN ? THEN 'CANCELLED' ELSE 'ABNORMAL' END,"
            + " cancel_ack_at_epoch_millis = ?, cancel_ack_result = ?,"
            + " error_code = CASE WHEN ? AND (error_code IS NULL OR error_code <> 'TIMEOUT')"
            + " THEN NULL ELSE ? END,"
            + " ended_at_epoch_millis = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND run_id = ? AND id = ? AND attempt = ? AND cancel_ack_token = ?"
            + " AND status = 'RUNNING' AND cancel_ack_at_epoch_millis IS NULL";
    private static final String INSERT_LOG_CHUNK =
            "INSERT INTO pipeline_stage_log_chunk (tenant_id, id, run_id, stage_run_id, seq_start, seq_end,"
                    + " encoding, content, bytes, created_at_epoch_millis, attempt)"
                    + " SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,"
                    + " (SELECT attempt FROM pipeline_stage_run s WHERE s.tenant_id = ? AND s.id = ?)"
                    + " FROM pipeline_run r WHERE r.tenant_id = ? AND r.id = ? AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING')";
    private static final String ADVANCE_LOG_CURSOR =
            "UPDATE pipeline_stage_run SET log_cursor = ?, log_bytes = log_bytes + ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND EXISTS (SELECT 1 FROM pipeline_run r"
                    + " WHERE r.tenant_id = pipeline_stage_run.tenant_id AND r.id = pipeline_stage_run.run_id"
                    + " AND r.fencing_token = ? AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING'))";
    private static final String ADVANCE_BUILD_LOG_CURSOR =
            "UPDATE pipeline_stage_run SET build_log_cursor = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND EXISTS (SELECT 1 FROM pipeline_run r"
                    + " WHERE r.tenant_id = pipeline_stage_run.tenant_id AND r.id = pipeline_stage_run.run_id"
                    + " AND r.fencing_token = ? AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING'))";
    private static final String MARK_LOG_TRUNCATED =
            "UPDATE pipeline_stage_run SET log_truncated = TRUE, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND EXISTS (SELECT 1 FROM pipeline_run r"
                    + " WHERE r.tenant_id = pipeline_stage_run.tenant_id AND r.id = pipeline_stage_run.run_id"
                    + " AND r.fencing_token = ? AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING'))";
    private static final String SELECT_LOG_CHUNKS =
            "SELECT tenant_id, id, run_id, stage_run_id, seq_start, seq_end, encoding, content, bytes,"
                    + " created_at_epoch_millis, attempt FROM pipeline_stage_log_chunk WHERE tenant_id = ?"
                    + " AND stage_run_id = ?";
    private static final String DELETE_EXPIRED_LOG_CHUNKS =
            "DELETE FROM pipeline_stage_log_chunk WHERE created_at_epoch_millis < ?";
    private static final String UPDATE_DELIVERY = "UPDATE pipeline_notification_delivery SET status = ?, attempts = ?,"
            + " send_started_at_epoch_millis = ?, next_attempt_at_epoch_millis = ?, last_attempt_at_epoch_millis = ?, last_error = ?,"
            + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND EXISTS ("
            + " SELECT 1 FROM pipeline_stage_run s JOIN pipeline_run r"
            + " ON r.tenant_id = s.tenant_id AND r.id = s.run_id"
            + " WHERE s.tenant_id = pipeline_notification_delivery.tenant_id"
            + " AND s.id = pipeline_notification_delivery.stage_run_id AND r.fencing_token = ?"
            + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED'))";

    private static final String UPDATE_CLAIMED_DELIVERY = UPDATE_DELIVERY
            + " AND pipeline_notification_delivery.status = 'PENDING'"
            + " AND pipeline_notification_delivery.next_attempt_at_epoch_millis = ?"
            + " AND pipeline_notification_delivery.attempts = ?";
    private static final String UPDATE_CLAIMED_DELIVERY_AFTER_CANCEL =
            "UPDATE pipeline_notification_delivery SET status = ?, attempts = ?,"
                    + " send_started_at_epoch_millis = ?, next_attempt_at_epoch_millis = ?,"
                    + " last_attempt_at_epoch_millis = ?, last_error = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND EXISTS ("
                    + " SELECT 1 FROM pipeline_stage_run s JOIN pipeline_run r"
                    + " ON r.tenant_id = s.tenant_id AND r.id = s.run_id"
                    + " WHERE s.tenant_id = pipeline_notification_delivery.tenant_id"
                    + " AND s.id = pipeline_notification_delivery.stage_run_id AND r.fencing_token = ?"
                    + " AND (r.status IN ('QUEUED', 'RUNNING', 'PAUSED')"
                    + " OR (r.status = 'CANCELLED' AND s.cancel_requested_at_epoch_millis IS NOT NULL)))"
                    + " AND pipeline_notification_delivery.status = 'PENDING'"
                    + " AND pipeline_notification_delivery.send_started_at_epoch_millis IS NOT NULL"
                    + " AND pipeline_notification_delivery.next_attempt_at_epoch_millis = ?"
                    + " AND pipeline_notification_delivery.attempts = ?";
    private static final String MARK_NOTIFICATION_SEND_STARTED =
            "UPDATE pipeline_notification_delivery SET send_started_at_epoch_millis = ?,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
                    + " AND status = 'PENDING' AND send_started_at_epoch_millis IS NULL"
                    + " AND next_attempt_at_epoch_millis = ? AND attempts = ?"
                    + " AND EXISTS (SELECT 1 FROM pipeline_stage_run s JOIN pipeline_run r"
                    + " ON r.tenant_id = s.tenant_id AND r.id = s.run_id"
                    + " WHERE s.tenant_id = pipeline_notification_delivery.tenant_id"
                    + " AND s.id = pipeline_notification_delivery.stage_run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED'))";
    private static final String CLAIM_PIPELINE_NOTIFICATION =
            "UPDATE pipeline_notification_delivery SET next_attempt_at_epoch_millis = ?,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
                    + " AND status = 'PENDING' AND send_started_at_epoch_millis IS NULL"
                    + " AND next_attempt_at_epoch_millis = ?"
                    + " AND EXISTS (SELECT 1 FROM pipeline_stage_run s JOIN pipeline_run r"
                    + " ON r.tenant_id = s.tenant_id AND r.id = s.run_id"
                    + " WHERE s.tenant_id = pipeline_notification_delivery.tenant_id"
                    + " AND s.id = pipeline_notification_delivery.stage_run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED'))";
    private static final String INSERT_DEFINITION = "INSERT INTO pipeline_definition (" + DEFINITION_COLUMNS + ")"
            + " VALUES (" + placeholders(DEFINITION_COLUMNS.split(",").length) + ")";
    private static final String SELECT_ACTIVE_RUNS =
            "SELECT " + RUN_COLUMNS + " FROM pipeline_run WHERE status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING')"
                    + " AND (created_at_epoch_millis > ? OR (created_at_epoch_millis = ? AND id > ?))"
                    + " ORDER BY created_at_epoch_millis, id LIMIT ?";
    private static final String COUNT_ACTIVE_RUNS_TENANT = "SELECT COUNT(*) FROM pipeline_run WHERE tenant_id = ?"
            + " AND status IN ('RUNNING','PAUSED','CANCELLING')";
    private static final String COUNT_ACTIVE_RUNS_BY_KEY =
            "SELECT COUNT(*) FROM pipeline_run WHERE tenant_id = ? AND concurrency_key = ?"
                    + " AND status IN ('RUNNING','PAUSED','CANCELLING')";
    private static final String COUNT_ACTIVE_RUNS_BY_DEFINITION =
            "SELECT COUNT(*) FROM pipeline_run WHERE tenant_id = ? AND definition_id = ?"
                    + " AND status IN ('RUNNING','PAUSED','CANCELLING')";
    private static final String COUNT_ACTIVE_RUNS_ALL =
            "SELECT COUNT(*) FROM pipeline_run WHERE status IN ('RUNNING','PAUSED','CANCELLING')";
    private static final String COUNT_ACTIVE_STAGES_TENANT =
            "SELECT COUNT(*) FROM pipeline_stage_run WHERE tenant_id = ? AND status = 'RUNNING'";
    private static final String COUNT_ACTIVE_STAGES_BY_DEFINITION =
            "SELECT COUNT(*) FROM pipeline_stage_run s JOIN pipeline_run r"
                    + " ON r.tenant_id = s.tenant_id AND r.id = s.run_id"
                    + " WHERE s.tenant_id = ? AND r.definition_id = ? AND s.status = 'RUNNING'";
    private static final String COUNT_ACTIVE_STAGES_ALL =
            "SELECT COUNT(*) FROM pipeline_stage_run WHERE status = 'RUNNING'";
    private static final String SELECT_RUN_GLOBAL = "SELECT " + RUN_COLUMNS + " FROM pipeline_run WHERE id = ?";
    private static final String SELECT_QUEUED_RUNS =
            "SELECT " + RUN_COLUMNS + " FROM pipeline_run WHERE definition_format_version = 2"
                    + " AND status = 'QUEUED' AND queue_state IN ('WAITING','ADMITTED','EXPIRED')"
                    + " ORDER BY priority, queued_at_epoch_millis, created_at_epoch_millis, id LIMIT ?";
    private static final String SELECT_STAGE_RUNS = "SELECT " + STAGE_RUN_COLUMNS
            + " FROM pipeline_stage_run WHERE tenant_id = ? AND run_id = ?" + " ORDER BY created_at_epoch_millis, id";
    private static final String SELECT_DUE_STAGES =
            "SELECT " + STAGE_RUN_COLUMNS + " FROM pipeline_stage_run WHERE status = 'RUNNING'"
                    + " AND row_role = 'ATTEMPT'"
                    + " AND timeout_deadline_at_epoch_millis <= ? ORDER BY timeout_deadline_at_epoch_millis LIMIT 200";
    private static final String SELECT_ARTIFACTS =
            "SELECT " + ARTIFACT_COLUMNS + " FROM pipeline_artifact_index WHERE tenant_id = ? AND run_id = ?"
                    + " ORDER BY created_at_epoch_millis, id";
    private static final String SELECT_DUE_NOTIFICATIONS =
            "SELECT " + NOTIFICATION_COLUMNS + " FROM pipeline_notification_delivery WHERE status = 'PENDING'"
                    + " AND send_started_at_epoch_millis IS NULL AND next_attempt_at_epoch_millis <= ?"
                    + " ORDER BY next_attempt_at_epoch_millis LIMIT ?";
    private static final String SELECT_RUNS_WITH_STAGES =
            "SELECT " + RUN_COLUMNS + " FROM pipeline_run r WHERE EXISTS ("
                    + " SELECT 1 FROM pipeline_stage_run s WHERE s.tenant_id = r.tenant_id AND s.run_id = r.id"
                    + " AND s.status IN ('RUNNING', 'ABNORMAL', 'FAILED') AND s.cancel_requested_at_epoch_millis IS NOT NULL"
                    + " AND (s.status != 'FAILED' OR s.error_code = 'TIMEOUT')"
                    + " AND s.cancel_ack_at_epoch_millis IS NULL)";
    private static final String SELECT_RUN_BY_ID_WITH_STAGES =
            "SELECT " + RUN_COLUMNS + " FROM pipeline_run r WHERE r.tenant_id = ? AND EXISTS ("
                    + " SELECT 1 FROM pipeline_stage_run s WHERE s.tenant_id = r.tenant_id AND s.run_id = r.id"
                    + " AND s.status IN ('RUNNING', 'ABNORMAL', 'FAILED') AND s.cancel_requested_at_epoch_millis IS NOT NULL"
                    + " AND (s.status != 'FAILED' OR s.error_code = 'TIMEOUT')"
                    + " AND s.cancel_ack_at_epoch_millis IS NULL"
                    + " AND (s.runner_id = ? OR s.target_id = ?))";
    private static final String SELECT_STAGE_DEFINITIONS = "SELECT " + STAGE_DEFINITION_COLUMNS
            + " FROM pipeline_stage_definition" + " WHERE tenant_id = ? AND definition_id = ? ORDER BY position_index";
    private static final String INSERT_STAGE_DEFINITION = "INSERT INTO pipeline_stage_definition ("
            + STAGE_DEFINITION_COLUMNS + ")" + " VALUES ("
            + placeholders(STAGE_DEFINITION_COLUMNS.split(",").length) + ")";
    private static final String INSERT_RUN = "INSERT INTO pipeline_run (" + RUN_COLUMNS + ")" + " VALUES ("
            + placeholders(RUN_COLUMNS.split(",").length) + ")";
    private static final String INSERT_STAGE = "INSERT INTO pipeline_stage_run (" + STAGE_RUN_COLUMNS + ") SELECT "
            + placeholders(STAGE_RUN_COLUMNS.split(",").length)
            + " FROM pipeline_run r WHERE r.tenant_id = ? AND r.id = ? AND r.fencing_token = ?"
            + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING')";
    private static final String SELECT_STAGE_BY_ID =
            "SELECT " + STAGE_RUN_COLUMNS + " FROM pipeline_stage_run WHERE tenant_id = ? AND id = ?";
    private static final String SELECT_STAGE_BY_BUILD_RUN = "SELECT " + STAGE_RUN_COLUMNS + " FROM pipeline_stage_run"
            + " WHERE tenant_id = ? AND build_run_id = ? ORDER BY created_at_epoch_millis DESC LIMIT 1";
    private static final String PAUSE_RUN =
            "UPDATE pipeline_run SET status = 'PAUSED', lease_expires_at_epoch_millis = NULL,"
                    + " heartbeat_at_epoch_millis = NULL, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status = 'RUNNING' AND fencing_token = ?";
    private static final String REQUEST_RUN_TIMEOUT =
            "UPDATE pipeline_run SET cancel_requested_at_epoch_millis = ?, cancel_deadline_at_epoch_millis = ?,"
                    + " status = 'CANCELLING', error_code = 'RUN_TIMEOUT',"
                    + " error_message = 'pipeline run deadline elapsed', updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND definition_format_version = 2"
                    + " AND status IN ('QUEUED','RUNNING','PAUSED') AND cancel_requested_at_epoch_millis IS NULL";
    private static final String QUEUE_STAGE =
            "UPDATE pipeline_stage_run SET queue_state = ?, queued_at_epoch_millis = ?,"
                    + " queue_expires_at_epoch_millis = ?, claim_token = ?, claim_expires_at_epoch_millis = ?,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND status = 'QUEUED'";
    private static final String WAIT_STAGE_APPROVAL = "UPDATE pipeline_stage_run SET status = 'WAITING_APPROVAL',"
            + " timeout_deadline_at_epoch_millis = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND run_id = ? AND id = ? AND status = 'RUNNING'"
            + " AND EXISTS (SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
            + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
            + " AND r.status IN ('RUNNING','PAUSED'))";
    private static final String REQUEST_STAGE_TIMEOUT =
            "UPDATE pipeline_stage_run SET cancel_requested_at_epoch_millis = ?, cancel_ack_token = ?,"
                    + " cancel_ack_result = 'PENDING', error_code = 'TIMEOUT', updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status = 'RUNNING'"
                    + " AND cancel_requested_at_epoch_millis IS NULL";
    private static final String UPDATE_STAGE_AGGREGATE =
            "UPDATE pipeline_stage_run SET status = ?, error_code = ?, error_message = ?, reason = ?,"
                    + " current_attempt = ?, next_retry_at_epoch_millis = ?, last_failure_code = ?,"
                    + " outputs_json = ?, ended_at_epoch_millis = ?, queue_state = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND row_role = 'AGGREGATE'";
    private static final String RESET_STAGE_FOR_RETRY =
            "UPDATE pipeline_stage_run SET status = ?, error_code = NULL, error_message = NULL, reason = NULL,"
                    + " next_retry_at_epoch_millis = ?, outputs_json = ?, ended_at_epoch_millis = NULL,"
                    + " queue_state = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND run_id = ? AND id = ? AND row_role = 'AGGREGATE'"
                    + " AND status IN ('SUCCEEDED','FAILED','SKIPPED','CANCELLED','PARTIAL','ABNORMAL')"
                    + " AND EXISTS (SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED','RUNNING','PAUSED'))";
    private static final String SET_STAGE_INSTANCE_PLAN =
            "UPDATE pipeline_stage_run SET matrix_values_json = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND row_role = 'AGGREGATE'";
    private static final String SET_STAGE_GRAPH_STATE =
            "UPDATE pipeline_stage_run SET condition_result = ?, join_result = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ?";
    private static final String SET_STAGE_OUTPUTS =
            "UPDATE pipeline_stage_run SET outputs_json = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ?";
    private static final String SET_STAGE_OUTPUTS_IF_ACTIVE =
            "UPDATE pipeline_stage_run SET outputs_json = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND run_id = ? AND id = ? AND status IN ('QUEUED','RUNNING')"
                    + " AND EXISTS (SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED','RUNNING','PAUSED','CANCELLING'))";
    private static final String SELECT_STAGE_SNAPSHOT =
            "SELECT definition_snapshot_json FROM pipeline_run WHERE tenant_id = ? AND id = ?";
    /**
     * A mapped artifact is written from the child run's completion, but it names the parent run and the
     * parent stage the outputs map onto. A row that names a run or a stage from another tenant (or one that
     * does not exist) must not be inserted even if a caller hands the coordinator a crafted event: the
     * join below is the same database-side ownership assertion {@link #INSERT_UPSTREAM_ARTIFACT} makes,
     * minus the fencing token - this write has no token parameter, so liveness stays the coordinator's job.
     * The values project from {@code pipeline_run} so a row is produced only when the run itself is real.
     */
    private static final String INSERT_MAPPED_ARTIFACT =
            "INSERT INTO pipeline_stage_upstream_artifact (tenant_id, id, run_id, stage_run_id,"
                    + " upstream_stage_run_id, artifact_index_id, created_at_epoch_millis)"
                    + " SELECT ?, ?, ?, ?, ?, ?, ? FROM pipeline_run r WHERE r.tenant_id = ? AND r.id = ?"
                    + " AND EXISTS (SELECT 1 FROM pipeline_stage_run s WHERE s.tenant_id = r.tenant_id"
                    + " AND s.id = ?)"
                    + " AND EXISTS (SELECT 1 FROM pipeline_stage_run u WHERE u.tenant_id = r.tenant_id"
                    + " AND u.id = ?)"
                    + " AND EXISTS (SELECT 1 FROM pipeline_artifact_index a WHERE a.tenant_id = r.tenant_id"
                    + " AND a.id = ?)";

    private static final String SET_RUN_OUTPUTS =
            "UPDATE pipeline_run SET outputs_json = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status IN ('QUEUED','RUNNING','PAUSED','CANCELLING')";
    private static final String INCREMENT_RUN_NO =
            "UPDATE pipeline_definition SET next_run_no = ? WHERE tenant_id = ? AND id = ?"
                    + " AND deleted_at_epoch_millis IS NULL AND enabled = ?";
    private static final String INCREMENT_RERUN_RUN_NO =
            "UPDATE pipeline_definition SET next_run_no = ? WHERE tenant_id = ? AND id = ? AND enabled = ?";

    private final JdbcTemplate jdbc;
    private final DatabaseVendor vendor;

    public JdbcPipelineStore(JdbcTemplate jdbc, DatabaseVendor vendor, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.vendor = vendor;
    }

    @Override
    public Optional<PipelineDefinition> findDefinition(UUID tenantId, UUID definitionId) {
        return findDefinition(tenantId, definitionId, true);
    }

    @Override
    public Optional<PipelineDefinition> findDefinitionIncludingDeleted(UUID tenantId, UUID definitionId) {
        return findDefinition(tenantId, definitionId, false);
    }

    private Optional<PipelineDefinition> findDefinition(UUID tenantId, UUID definitionId, boolean excludeDeleted) {
        String predicate =
                " WHERE tenant_id = ? AND id = ?" + (excludeDeleted ? " AND deleted_at_epoch_millis IS NULL" : "");
        return jdbc
                .query(
                        "SELECT " + DEFINITION_COLUMNS + " FROM pipeline_definition" + predicate,
                        DEFINITION_MAPPER,
                        tenantId.toString(),
                        definitionId.toString())
                .stream()
                .findFirst()
                .map(row -> withStages(row));
    }

    @Override
    public Optional<PipelineDefinition> findDefinitionByName(UUID tenantId, String name) {
        return jdbc
                .query(
                        "SELECT " + DEFINITION_COLUMNS + " FROM pipeline_definition WHERE tenant_id = ? AND name = ?",
                        DEFINITION_MAPPER,
                        tenantId.toString(),
                        name)
                .stream()
                .findFirst()
                .map(row -> withStages(row));
    }

    @Override
    public List<PipelineDefinition> definitions(
            UUID tenantId, String name, Boolean enabled, Integer formatVersion, int limit, long offset) {
        DefinitionPredicate filter = definitionPredicate(tenantId, name, enabled, formatVersion);
        filter.args().add(limit);
        filter.args().add(offset);
        String sql = "SELECT " + DEFINITION_COLUMNS + filter.sql()
                + " ORDER BY updated_at_epoch_millis DESC, id LIMIT ? OFFSET ?";
        return jdbc.query(sql, DEFINITION_MAPPER, filter.args().toArray()).stream()
                .map(this::withStages)
                .toList();
    }

    @Override
    public int countDefinitions(UUID tenantId, String name, Boolean enabled, Integer formatVersion) {
        DefinitionPredicate filter = definitionPredicate(tenantId, name, enabled, formatVersion);
        String sql = "SELECT COUNT(*)" + filter.sql();
        Integer count = jdbc.queryForObject(sql, Integer.class, filter.args().toArray());
        return count == null ? 0 : count;
    }

    private DefinitionPredicate definitionPredicate(
            UUID tenantId, String name, Boolean enabled, Integer formatVersion) {
        StringBuilder predicate =
                new StringBuilder(" FROM pipeline_definition WHERE tenant_id = ? AND deleted_at_epoch_millis IS NULL");
        List<Object> args = new ArrayList<>();
        args.add(tenantId.toString());
        if (name != null && !name.isBlank()) {
            predicate.append(" AND name LIKE ?");
            args.add("%" + name.trim() + "%");
        }
        if (enabled != null) {
            predicate.append(" AND enabled = ?");
            args.add(enabled);
        }
        if (formatVersion != null) {
            predicate.append(" AND definition_format_version = ?");
            args.add(formatVersion);
        }
        return new DefinitionPredicate(predicate.toString(), args);
    }

    @Override
    public void createDefinition(PipelineDefinition definition) {
        try {
            jdbc.update(
                    INSERT_DEFINITION,
                    definition.tenantId().toString(),
                    definition.id().toString(),
                    definition.name(),
                    definition.description(),
                    definition.enabled(),
                    definition.definitionVersion(),
                    definition.nextRunNo(),
                    definition.createdBy(),
                    definition.createdAt().toEpochMilli(),
                    definition.updatedBy(),
                    definition.updatedAt().toEpochMilli(),
                    instant(definition.deletedAt()),
                    definition.options().formatVersion(),
                    definition.options().maxParallelStages(),
                    definition.options().maxParallelInstances(),
                    definition.options().defaultFailurePolicy().name(),
                    definition.options().runTimeoutSeconds(),
                    PipelineJson.writeParameters(definition.options().parameters()),
                    definition.options().concurrency() == null
                            ? "{}"
                            : PipelineJson.writeConcurrency(definition.options().concurrency()));
        } catch (DataAccessException duplicate) {
            if (ConstraintViolations.isUniqueViolation(duplicate)) {
                throw new PipelineNameTakenException("pipeline name is already used");
            }
            throw duplicate;
        }
        for (PipelineStageDefinition stage : definition.stages()) {
            insertStageDefinition(stage);
        }
    }

    @Override
    public boolean updateDefinition(PipelineDefinition definition) {
        int changed = jdbc.update(
                UPDATE_DEFINITION,
                definition.name(),
                definition.description(),
                definition.enabled(),
                definition.definitionVersion(),
                definition.updatedBy(),
                definition.updatedAt().toEpochMilli(),
                definition.options().formatVersion(),
                definition.options().maxParallelStages(),
                definition.options().maxParallelInstances(),
                definition.options().defaultFailurePolicy().name(),
                definition.options().runTimeoutSeconds(),
                PipelineJson.writeParameters(definition.options().parameters()),
                definition.options().concurrency() == null
                        ? "{}"
                        : PipelineJson.writeConcurrency(definition.options().concurrency()),
                definition.tenantId().toString(),
                definition.id().toString());
        if (changed != 1) {
            return false;
        }
        jdbc.update(
                DELETE_STAGE_DEFINITIONS,
                definition.tenantId().toString(),
                definition.id().toString());
        for (PipelineStageDefinition stage : definition.stages()) {
            insertStageDefinition(stage);
        }
        return true;
    }

    @Override
    public boolean setDefinitionEnabled(UUID tenantId, UUID definitionId, boolean enabled, Instant at) {
        return jdbc.update(
                        UPDATE_DEFINITION_ENABLED,
                        enabled,
                        at.toEpochMilli(),
                        tenantId.toString(),
                        definitionId.toString())
                == 1;
    }

    @Override
    public boolean softDeleteDefinition(UUID tenantId, UUID definitionId, Instant at) {
        return jdbc.update(
                        SOFT_DELETE_DEFINITION,
                        at.toEpochMilli(),
                        at.toEpochMilli(),
                        tenantId.toString(),
                        definitionId.toString())
                == 1;
    }

    @Override
    public Optional<PipelineRun> findRun(UUID tenantId, UUID runId) {
        return jdbc
                .query(
                        "SELECT " + RUN_COLUMNS + " FROM pipeline_run WHERE tenant_id = ? AND id = ?",
                        RUN_MAPPER,
                        tenantId.toString(),
                        runId.toString())
                .stream()
                .findFirst();
    }

    @Override
    public Optional<PipelineRun> findRunByIdempotency(UUID tenantId, UUID definitionId, String idempotencyKey) {
        return jdbc
                .query(
                        "SELECT " + RUN_COLUMNS + " FROM pipeline_run WHERE tenant_id = ? AND definition_id = ?"
                                + " AND idempotency_key = ?",
                        RUN_MAPPER,
                        tenantId.toString(),
                        definitionId.toString(),
                        idempotencyKey)
                .stream()
                .findFirst();
    }

    @Override
    public Optional<PipelineRun> activeRun(UUID tenantId, UUID definitionId) {
        return jdbc
                .query(
                        "SELECT " + RUN_COLUMNS + " FROM pipeline_run WHERE tenant_id = ? AND definition_id = ?"
                                + " AND status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING') ORDER BY created_at_epoch_millis LIMIT 1",
                        RUN_MAPPER,
                        tenantId.toString(),
                        definitionId.toString())
                .stream()
                .findFirst();
    }

    @Override
    public PipelineRunCreation createRun(PipelineDefinition definition, PipelineRun requested) {
        String lock = "SELECT next_run_no, enabled, deleted_at_epoch_millis FROM pipeline_definition"
                + " WHERE tenant_id = ? AND id = ?" + (vendor == DatabaseVendor.SQLITE ? "" : " FOR UPDATE");
        List<Map<String, Object>> rows = jdbc.queryForList(
                lock, definition.tenantId().toString(), definition.id().toString());
        if (rows.isEmpty()) {
            throw new PipelineNotFoundException("pipeline definition not found");
        }
        Map<String, Object> row = rows.getFirst();
        if (row.get("deleted_at_epoch_millis") != null && requested.triggerSource() != PipelineTriggerSource.RERUN) {
            throw new PipelineNotFoundException("pipeline definition not found");
        }
        Object enabled = row.get("enabled");
        boolean isEnabled =
                enabled instanceof Boolean value ? value : enabled instanceof Number number && number.intValue() != 0;
        if (!isEnabled) {
            throw new PipelineDisabledException("pipeline is disabled");
        }
        if (requested.idempotencyKey() != null) {
            PipelineRun existing = findRunByIdempotency(
                            definition.tenantId(), definition.id(), requested.idempotencyKey())
                    .orElse(null);
            if (existing != null) {
                return new PipelineRunCreation(existing, true);
            }
        }
        long runNo = ((Number) row.get("next_run_no")).longValue();
        boolean rerunDeleted = requested.triggerSource() == PipelineTriggerSource.RERUN;
        int changed = jdbc.update(
                rerunDeleted ? INCREMENT_RERUN_RUN_NO : INCREMENT_RUN_NO,
                runNo + 1,
                definition.tenantId().toString(),
                definition.id().toString(),
                // SQLite has no BOOLEAN type and stores 0/1; MySQL and PostgreSQL both take a real boolean.
                vendor == DatabaseVendor.SQLITE ? 1 : true);
        if (changed != 1) {
            throw new PipelineConflictException("pipeline definition changed while creating the run", null);
        }
        PipelineRun allocated = requested.withRunNo(runNo);
        try {
            insertRun(allocated);
        } catch (DataAccessException conflict) {
            if (ConstraintViolations.isUniqueViolation(conflict)) {
                if (requested.idempotencyKey() != null) {
                    PipelineRun existing = findRunByIdempotency(
                                    definition.tenantId(), definition.id(), requested.idempotencyKey())
                            .orElse(null);
                    if (existing != null) {
                        return new PipelineRunCreation(existing, true);
                    }
                }
                PipelineRun active =
                        activeRun(definition.tenantId(), definition.id()).orElse(null);
                throw new PipelineConflictException(
                        "another pipeline run is already active", active == null ? null : active.id());
            }
            throw conflict;
        }
        return new PipelineRunCreation(allocated, false);
    }

    @Override
    public PipelineRunPage runHistory(UUID tenantId, UUID definitionId, Long beforeRunNo, int limit) {
        List<Object> args = new ArrayList<>();
        args.add(tenantId.toString());
        args.add(definitionId.toString());
        String predicate = " FROM pipeline_run WHERE tenant_id = ? AND definition_id = ?";
        if (beforeRunNo != null) {
            predicate += " AND run_no < ?";
            args.add(beforeRunNo);
        }
        predicate += " ORDER BY run_no DESC LIMIT ?";
        args.add(limit);
        String sql = "SELECT " + RUN_COLUMNS + predicate;
        List<PipelineRun> rows = jdbc.query(sql, RUN_MAPPER, args.toArray());
        long next = rows.isEmpty()
                ? (beforeRunNo == null ? 0 : beforeRunNo)
                : rows.getLast().runNo();
        return new PipelineRunPage(rows, next);
    }

    @Override
    public PageResult<PipelineRun> runPage(
            UUID tenantId, UUID definitionId, PipelineRunStatus status, Instant from, Instant to, PageRequest page) {
        List<Object> args = new ArrayList<>();
        StringBuilder predicate = new StringBuilder(" FROM pipeline_run WHERE tenant_id = ?");
        args.add(tenantId.toString());
        if (definitionId != null) {
            predicate.append(" AND definition_id = ?");
            args.add(definitionId.toString());
        }
        if (status != null) {
            predicate.append(" AND status = ?");
            args.add(status.name());
        }
        if (from != null) {
            predicate.append(" AND created_at_epoch_millis >= ?");
            args.add(from.toEpochMilli());
        }
        if (to != null) {
            predicate.append(" AND created_at_epoch_millis <= ?");
            args.add(to.toEpochMilli());
        }
        String countSql = "SELECT COUNT(*)" + predicate;
        Integer total = jdbc.queryForObject(countSql, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(page.size());
        pageArgs.add(page.offset());
        String pageSql = "SELECT " + RUN_COLUMNS + predicate
                + " ORDER BY created_at_epoch_millis DESC, id DESC LIMIT ? OFFSET ?";
        List<PipelineRun> rows = jdbc.query(pageSql, RUN_MAPPER, pageArgs.toArray());
        int count = total == null ? 0 : total;
        return new PageResult<>(rows, count, page.size(), page.current(), page.pages(count));
    }

    @Override
    public Optional<PipelineRun> findRunGlobally(UUID runId) {
        return jdbc.query(SELECT_RUN_GLOBAL, RUN_MAPPER, runId.toString()).stream()
                .findFirst();
    }

    @Override
    public List<PipelineRun> queuedRuns(Instant now, int limit) {
        return jdbc.query(SELECT_QUEUED_RUNS, RUN_MAPPER, limit);
    }

    @Override
    public List<PipelineRun> activeRuns(long afterCreatedAtEpochMillis, UUID afterId, int limit) {
        return jdbc.query(
                SELECT_ACTIVE_RUNS,
                RUN_MAPPER,
                afterCreatedAtEpochMillis,
                afterCreatedAtEpochMillis,
                afterId == null ? "" : afterId.toString(),
                limit);
    }

    @Override
    public int countActiveRuns(UUID tenantId) {
        Integer count = jdbc.queryForObject(currentRead(COUNT_ACTIVE_RUNS_TENANT), Integer.class, tenantId.toString());
        return count == null ? 0 : count;
    }

    @Override
    public int countActiveRunsByKey(UUID tenantId, String concurrencyKey) {
        Integer count = jdbc.queryForObject(
                currentRead(COUNT_ACTIVE_RUNS_BY_KEY), Integer.class, tenantId.toString(), concurrencyKey);
        return count == null ? 0 : count;
    }

    @Override
    public int countActiveRunsByDefinition(UUID tenantId, UUID definitionId) {
        Integer count = jdbc.queryForObject(
                currentRead(COUNT_ACTIVE_RUNS_BY_DEFINITION),
                Integer.class,
                tenantId.toString(),
                definitionId.toString());
        return count == null ? 0 : count;
    }

    @Override
    public int countAllActiveRuns() {
        Integer count = jdbc.queryForObject(currentRead(COUNT_ACTIVE_RUNS_ALL), Integer.class);
        return count == null ? 0 : count;
    }

    @Override
    public int countActiveStages(UUID tenantId) {
        Integer count =
                jdbc.queryForObject(currentRead(COUNT_ACTIVE_STAGES_TENANT), Integer.class, tenantId.toString());
        return count == null ? 0 : count;
    }

    @Override
    public int countActiveStagesByDefinition(UUID tenantId, UUID definitionId) {
        Integer count = jdbc.queryForObject(
                currentRead(COUNT_ACTIVE_STAGES_BY_DEFINITION),
                Integer.class,
                tenantId.toString(),
                definitionId.toString());
        return count == null ? 0 : count;
    }

    @Override
    public int countAllActiveStages() {
        Integer count = jdbc.queryForObject(currentRead(COUNT_ACTIVE_STAGES_ALL), Integer.class);
        return count == null ? 0 : count;
    }

    @Override
    public boolean claimRun(
            UUID tenantId, UUID runId, long expectedToken, String owner, Instant leaseExpiresAt, Instant now) {
        List<RunSlotInput> inputs = jdbc.query(
                SELECT_RUN_SLOT_INPUT,
                (row, _) -> new RunSlotInput(row.getInt("definition_format_version"), row.getString("concurrency_key")),
                tenantId.toString(),
                runId.toString());
        if (inputs.isEmpty()) {
            return false;
        }
        RunSlotInput input = inputs.getFirst();
        Integer slot = input.formatVersion() == 2 ? nextActiveSlot(tenantId, input.concurrencyKey()) : null;
        int attempts = input.formatVersion() == 2 ? MAX_ACTIVE_SLOTS : 1;
        // A busy key with every slot taken is a queue decision, not a claim: the caller keeps the run QUEUED.
        for (int attempt = 0; attempt < attempts; attempt++) {
            if (input.formatVersion() == 2 && slot == null) {
                return false;
            }
            try {
                return jdbc.update(
                                START_RUN,
                                now.toEpochMilli(),
                                slot,
                                owner,
                                leaseExpiresAt.toEpochMilli(),
                                now.toEpochMilli(),
                                now.toEpochMilli(),
                                tenantId.toString(),
                                runId.toString(),
                                expectedToken)
                        == 1;
            } catch (DataAccessException conflict) {
                if (!ConstraintViolations.isUniqueViolation(conflict)) {
                    throw conflict;
                }
                // Another instance took the slot between our read and this update; pick the next free one.
                slot = nextActiveSlot(tenantId, input.concurrencyKey());
            }
        }
        return false;
    }

    private Integer nextActiveSlot(UUID tenantId, String concurrencyKey) {
        if (concurrencyKey == null) {
            return 1;
        }
        List<Integer> occupied = jdbc.queryForList(
                "SELECT active_slot FROM pipeline_run WHERE tenant_id = ? AND concurrency_key = ?"
                        + " AND active_slot IS NOT NULL",
                Integer.class,
                tenantId.toString(),
                concurrencyKey);
        Set<Integer> taken = Set.copyOf(occupied);
        return IntStream.rangeClosed(1, MAX_ACTIVE_SLOTS)
                .filter(slot -> !taken.contains(slot))
                .boxed()
                .findFirst()
                .orElse(null);
    }

    private record RunSlotInput(int formatVersion, String concurrencyKey) {}

    @Override
    public boolean pauseRun(UUID tenantId, UUID runId, long token, Instant now) {
        return jdbc.update(PAUSE_RUN, now.toEpochMilli(), tenantId.toString(), runId.toString(), token) == 1;
    }

    @Override
    public boolean resumeRun(UUID tenantId, UUID runId, long token, Instant leaseExpiresAt, Instant now) {
        return jdbc.update(
                        RESUME_RUN,
                        leaseExpiresAt.toEpochMilli(),
                        now.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        token)
                == 1;
    }

    @Override
    public boolean pauseForApproval(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long token,
            Instant approvalDeadline,
            Instant leaseExpiresAt,
            Instant now) {
        int stage = jdbc.update(
                WAIT_STAGE_APPROVAL_PIPELINE,
                approvalDeadline.toEpochMilli(),
                now.toEpochMilli(),
                tenantId.toString(),
                runId.toString(),
                stageRunId.toString(),
                token);
        if (stage != 1) {
            return false;
        }
        mirrorAttemptToAggregate(tenantId, stageRunId, now);
        return jdbc.update(
                        PAUSE_RUN_FOR_APPROVAL,
                        leaseExpiresAt.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        token)
                == 1;
    }

    @Override
    public boolean heartbeatRun(
            UUID tenantId, UUID runId, long token, String owner, Instant leaseExpiresAt, Instant now) {
        return jdbc.update(
                        RENEW_RUN_LEASE,
                        leaseExpiresAt.toEpochMilli(),
                        now.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        token,
                        owner)
                == 1;
    }

    @Override
    public boolean reopenRunForStageRetry(
            UUID tenantId,
            UUID runId,
            PipelineRunStatus expectedStatus,
            String owner,
            Instant leaseExpiresAt,
            Instant now) {
        return jdbc.update(
                        REOPEN_RUN_FOR_STAGE_RETRY,
                        now.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        expectedStatus.name())
                == 1;
    }

    @Override
    public Optional<PipelineStageRetryRequest> findStageRetryRequest(UUID tenantId, UUID runId, String idempotencyKey) {
        return jdbc
                .query(
                        SELECT_STAGE_RETRY_REQUEST,
                        STAGE_RETRY_REQUEST_MAPPER,
                        tenantId.toString(),
                        runId.toString(),
                        idempotencyKey)
                .stream()
                .findFirst();
    }

    @Override
    public boolean createStageRetryRequest(PipelineStageRetryRequest request) {
        try {
            return jdbc.update(
                            INSERT_STAGE_RETRY_REQUEST,
                            request.tenantId().toString(),
                            request.id().toString(),
                            request.runId().toString(),
                            request.stageRunId().toString(),
                            request.instanceKey(),
                            request.targetKey(),
                            request.idempotencyKey(),
                            request.requestSha256(),
                            request.resultAttempt(),
                            request.createdAt().toEpochMilli(),
                            request.tenantId().toString(),
                            request.runId().toString(),
                            request.idempotencyKey())
                    == 1;
        } catch (DataAccessException conflict) {
            if (ConstraintViolations.isUniqueViolation(conflict)) {
                return false;
            }
            throw conflict;
        }
    }

    @Override
    public boolean recoverRun(
            UUID tenantId, UUID runId, long expectedToken, String owner, Instant leaseExpiresAt, Instant now) {
        return jdbc.update(
                        TAKE_OVER_RUN_LEASE,
                        owner,
                        leaseExpiresAt.toEpochMilli(),
                        now.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        expectedToken)
                == 1;
    }

    @Override
    public boolean finishRun(
            UUID tenantId,
            UUID runId,
            long token,
            PipelineRunStatus status,
            String errorCode,
            String errorMessage,
            Instant endedAt) {
        List<String> sources = PipelineState.runSourcesFor(status).stream()
                .map(Enum::name)
                .sorted()
                .toList();
        if (sources.isEmpty()) {
            return false;
        }
        List<Object> args = new ArrayList<>();
        args.add(status.name());
        args.add(errorCode);
        args.add(errorMessage);
        args.add(endedAt.toEpochMilli());
        args.add(endedAt.toEpochMilli());
        args.add(tenantId.toString());
        args.add(runId.toString());
        args.addAll(sources);
        args.add(token);
        return jdbc.update(String.format(FINISH_RUN, placeholders(sources.size())), args.toArray()) == 1;
    }

    @Override
    public boolean requestRunCancel(UUID tenantId, UUID runId, Instant deadline, Instant requestedAt) {
        return jdbc.update(
                        REQUEST_RUN_CANCEL,
                        requestedAt.toEpochMilli(),
                        deadline.toEpochMilli(),
                        requestedAt.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString())
                == 1;
    }

    @Override
    public boolean requestRunTimeout(UUID tenantId, UUID runId, Instant deadline, Instant requestedAt) {
        return jdbc.update(
                        REQUEST_RUN_TIMEOUT,
                        requestedAt.toEpochMilli(),
                        deadline.toEpochMilli(),
                        requestedAt.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString())
                == 1;
    }

    @Override
    public List<PipelineStageRun> stages(UUID tenantId, UUID runId) {
        return jdbc.query(SELECT_STAGE_RUNS, STAGE_RUN_MAPPER, tenantId.toString(), runId.toString());
    }

    @Override
    public List<PipelineStageSnapshot> runStageSnapshots(UUID tenantId, UUID runId) {
        List<String> snapshots =
                jdbc.queryForList(SELECT_STAGE_SNAPSHOT, String.class, tenantId.toString(), runId.toString());
        if (snapshots.isEmpty()) {
            return List.of();
        }
        try {
            PipelineDefinitionSnapshot snapshot =
                    MAPPER.readValue(snapshots.getFirst(), PipelineDefinitionSnapshot.class);
            return snapshot.stages();
        } catch (JacksonException invalid) {
            throw new IllegalStateException("pipeline definition snapshot is invalid", invalid);
        }
    }

    @Override
    public PipelineStageSnapshot stageSnapshot(UUID tenantId, UUID runId, String stageKey) {
        return runStageSnapshots(tenantId, runId).stream()
                .filter(stage -> stage.stageKey().equals(stageKey))
                .findFirst()
                .orElse(null);
    }

    @Override
    public Optional<PipelineStageRun> findStage(UUID tenantId, UUID stageRunId) {
        return jdbc.query(SELECT_STAGE_BY_ID, STAGE_RUN_MAPPER, tenantId.toString(), stageRunId.toString()).stream()
                .findFirst();
    }

    @Override
    public Optional<PipelineStageRun> findStageByBuildRun(UUID tenantId, UUID buildRunId) {
        return jdbc
                .query(SELECT_STAGE_BY_BUILD_RUN, STAGE_RUN_MAPPER, tenantId.toString(), buildRunId.toString())
                .stream()
                .findFirst();
    }

    @Override
    public Optional<PipelineStageRun> findStageByCommandId(UUID tenantId, String commandId) {
        return jdbc
                .query(
                        "SELECT " + STAGE_RUN_COLUMNS_QUALIFIED + " FROM pipeline_stage_run s"
                                + " JOIN command_run c ON c.tenant_id = s.tenant_id AND c.id = s.command_run_id"
                                + " WHERE s.tenant_id = ? AND c.command_id = ?"
                                + " ORDER BY s.created_at_epoch_millis DESC LIMIT 1",
                        STAGE_RUN_MAPPER,
                        tenantId.toString(),
                        commandId)
                .stream()
                .findFirst();
    }

    @Override
    public void createStage(PipelineStageRun stage, long runToken) {
        int inserted = jdbc.update(
                INSERT_STAGE,
                stage.tenantId().toString(),
                stage.id().toString(),
                stage.runId().toString(),
                uuid(stage.stageDefinitionId()),
                stage.stageKey(),
                stage.attempt(),
                stage.targetKey(),
                stage.targetKind() == null ? null : stage.targetKind().name(),
                uuid(stage.targetId()),
                stage.status().name(),
                stage.configVersion(),
                stage.configJson(),
                stage.resolvedConfigJson(),
                uuid(stage.upstreamStageRunId()),
                uuid(stage.buildRunId()),
                uuid(stage.releaseBatchId()),
                uuid(stage.scriptRunId()),
                uuid(stage.commandRunId()),
                uuid(stage.notificationDeliveryId()),
                uuid(stage.runnerId()),
                stage.logCursor(),
                stage.logBytes(),
                stage.buildLogCursor(),
                stage.logTruncated(),
                stage.artifactCount(),
                stage.errorCode(),
                stage.errorMessage(),
                stage.reason(),
                instant(stage.timeoutDeadlineAt()),
                instant(stage.cancelRequestedAt()),
                stage.cancelAckToken(),
                instant(stage.cancelAckAt()),
                stage.cancelAckResult() == null ? null : stage.cancelAckResult().name(),
                instant(stage.startedAt()),
                instant(stage.endedAt()),
                stage.createdAt().toEpochMilli(),
                stage.updatedAt().toEpochMilli(),
                null,
                stage.execution().instanceKey(),
                stage.execution().instanceIndex(),
                stage.execution().matrixValuesJson(),
                stage.execution().maxAttempts(),
                stage.execution().currentAttempt(),
                instant(stage.execution().nextRetryAt()),
                stage.execution().lastFailureCode(),
                stage.execution().rowRole().name(),
                uuid(stage.execution().aggregateStageRunId()),
                uuid(stage.execution().parentStageRunId()),
                uuid(stage.execution().subRunId()),
                stage.execution().conditionResult(),
                stage.execution().joinResult(),
                stage.execution().outputsJson(),
                stage.execution().concurrencyKey(),
                stage.execution().queueState().name(),
                stage.execution().priority(),
                instant(stage.execution().queuedAt()),
                instant(stage.execution().queueExpiresAt()),
                stage.execution().claimToken(),
                instant(stage.execution().claimExpiresAt()),
                stage.tenantId().toString(),
                stage.runId().toString(),
                runToken);
        if (inserted != 1) {
            throw new PipelineConflictException("stale pipeline lease cannot create a stage", null);
        }
    }

    @Override
    public boolean startStage(UUID tenantId, UUID stageRunId, long runToken, Instant startedAt, Instant deadline) {
        return jdbc.update(
                        START_STAGE,
                        startedAt.toEpochMilli(),
                        deadline.toEpochMilli(),
                        startedAt.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

    @Override
    public boolean queueStage(
            UUID tenantId,
            UUID stageRunId,
            PipelineQueueState state,
            Instant queuedAt,
            Instant expiresAt,
            String claimToken,
            Instant claimExpiresAt,
            Instant now) {
        return jdbc.update(
                        QUEUE_STAGE,
                        state.name(),
                        instant(queuedAt),
                        instant(expiresAt),
                        claimToken,
                        instant(claimExpiresAt),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString())
                == 1;
    }

    @Override
    public boolean waitStageApproval(
            UUID tenantId, UUID runId, UUID stageRunId, long token, Instant approvalDeadline, Instant now) {
        boolean waiting = jdbc.update(
                        WAIT_STAGE_APPROVAL,
                        approvalDeadline.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        stageRunId.toString(),
                        token)
                == 1;
        if (waiting) {
            mirrorAttemptToAggregate(tenantId, stageRunId, now);
        }
        return waiting;
    }

    @Override
    public boolean requestStageTimeout(UUID tenantId, UUID stageRunId, String ackToken, Instant now) {
        return jdbc.update(
                        REQUEST_STAGE_TIMEOUT,
                        now.toEpochMilli(),
                        ackToken,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString())
                == 1;
    }

    @Override
    public boolean updateStageAggregate(
            UUID tenantId,
            UUID aggregateStageRunId,
            PipelineStageStatus status,
            String errorCode,
            String errorMessage,
            String reason,
            int currentAttempt,
            Instant nextRetryAt,
            String lastFailureCode,
            String outputsJson,
            Instant endedAt,
            Instant now) {
        return jdbc.update(
                        UPDATE_STAGE_AGGREGATE,
                        status.name(),
                        errorCode,
                        errorMessage,
                        reason,
                        currentAttempt,
                        instant(nextRetryAt),
                        lastFailureCode,
                        outputsJson,
                        instant(endedAt),
                        status == PipelineStageStatus.QUEUED
                                ? PipelineQueueState.WAITING.name()
                                : status == PipelineStageStatus.RUNNING ? PipelineQueueState.ADMITTED.name() : null,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        aggregateStageRunId.toString())
                == 1;
    }

    @Override
    public boolean setStageGraphState(
            UUID tenantId, UUID stageRunId, String conditionResult, String joinResult, Instant now) {
        return jdbc.update(
                        SET_STAGE_GRAPH_STATE,
                        conditionResult,
                        joinResult,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString())
                == 1;
    }

    @Override
    public boolean resetStageForRetry(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long runToken,
            PipelineStageStatus status,
            Instant nextRetryAt,
            String outputsJson,
            Instant now) {
        return jdbc.update(
                        RESET_STAGE_FOR_RETRY,
                        status.name(),
                        instant(nextRetryAt),
                        outputsJson,
                        status == PipelineStageStatus.QUEUED ? PipelineQueueState.WAITING.name() : null,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

    @Override
    public boolean setStageInstancePlan(UUID tenantId, UUID stageRunId, String instancePlanJson, Instant now) {
        return jdbc.update(
                        SET_STAGE_INSTANCE_PLAN,
                        instancePlanJson,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString())
                == 1;
    }

    @Override
    public boolean setStageOutputs(UUID tenantId, UUID stageRunId, String outputsJson, Instant now) {
        return jdbc.update(
                        SET_STAGE_OUTPUTS, outputsJson, now.toEpochMilli(), tenantId.toString(), stageRunId.toString())
                == 1;
    }

    @Override
    public boolean setStageOutputsIfActive(
            UUID tenantId, UUID runId, UUID stageRunId, long runToken, String outputsJson, Instant now) {
        return jdbc.update(
                        SET_STAGE_OUTPUTS_IF_ACTIVE,
                        outputsJson,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

    @Override
    public boolean setRunOutputs(UUID tenantId, UUID runId, String outputsJson, Instant now) {
        return jdbc.update(SET_RUN_OUTPUTS, outputsJson, now.toEpochMilli(), tenantId.toString(), runId.toString())
                == 1;
    }

    @Override
    public boolean finishStage(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long runToken,
            PipelineStageStatus status,
            String errorCode,
            String errorMessage,
            String reason,
            Instant endedAt) {
        // The allowed table is enforced here, not only in the caller that loaded the row first: a stale
        // executor must not be able to move a terminal stage, or a SKIPPED one, to a status the state machine
        // never allows. An empty source set means the target is not a finish destination at all.
        List<String> sources = PipelineState.stageSourcesFor(status).stream()
                .map(Enum::name)
                .sorted()
                .toList();
        if (sources.isEmpty()) {
            return false;
        }
        List<Object> args = new ArrayList<>();
        args.add(status.name());
        args.add(errorCode);
        args.add(errorMessage);
        args.add(reason);
        args.add(endedAt.toEpochMilli());
        args.add(endedAt.toEpochMilli());
        args.add(tenantId.toString());
        args.add(runId.toString());
        args.add(stageRunId.toString());
        args.addAll(sources);
        args.add(runToken);
        boolean written = jdbc.update(String.format(FINISH_STAGE, placeholders(sources.size())), args.toArray()) == 1;
        if (written) {
            mirrorAttemptToAggregate(tenantId, stageRunId, endedAt);
        }
        return written;
    }

    private void mirrorAttemptToAggregate(UUID tenantId, UUID stageRunId, Instant at) {
        PipelineStageRun attempt = findStage(tenantId, stageRunId).orElseThrow();
        if (attempt.rowRole() != PipelineStageRowRole.ATTEMPT || attempt.aggregateStageRunId() == null) {
            return;
        }
        updateStageAggregate(
                tenantId,
                attempt.aggregateStageRunId(),
                attempt.status(),
                attempt.errorCode(),
                attempt.errorMessage(),
                attempt.reason(),
                attempt.currentAttempt(),
                null,
                attempt.errorCode(),
                attempt.execution().outputsJson(),
                attempt.endedAt(),
                at);
    }

    @Override
    public boolean linkStage(
            UUID tenantId,
            UUID stageRunId,
            long runToken,
            UUID buildRunId,
            UUID releaseBatchId,
            UUID scriptRunId,
            UUID commandRunId,
            UUID notificationDeliveryId,
            UUID runnerId,
            UUID upstreamStageRunId,
            Instant at) {
        return jdbc.update(
                        LINK_STAGE_TARGETS,
                        uuid(buildRunId),
                        uuid(releaseBatchId),
                        uuid(scriptRunId),
                        uuid(commandRunId),
                        uuid(notificationDeliveryId),
                        uuid(runnerId),
                        uuid(upstreamStageRunId),
                        at.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

    @Override
    public boolean linkStageSubRun(UUID tenantId, UUID stageRunId, long runToken, UUID subRunId, Instant at) {
        return jdbc.update(
                        LINK_STAGE_SUBRUN,
                        uuid(subRunId),
                        at.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

    @Override
    public void createUpstreamArtifact(PipelineStageUpstreamArtifact link, long runToken) {
        jdbc.update(
                INSERT_UPSTREAM_ARTIFACT,
                link.tenantId().toString(),
                link.id().toString(),
                link.runId().toString(),
                link.stageRunId().toString(),
                link.upstreamStageRunId().toString(),
                link.artifactIndexId().toString(),
                link.createdAt().toEpochMilli(),
                link.tenantId().toString(),
                link.runId().toString(),
                runToken,
                link.stageRunId().toString());
    }

    @Override
    public void createMappedArtifact(
            UUID tenantId, UUID runId, UUID stageRunId, UUID upstreamStageRunId, UUID artifactIndexId, Instant at) {
        try {
            jdbc.update(
                    INSERT_MAPPED_ARTIFACT,
                    tenantId.toString(),
                    UUID.randomUUID().toString(),
                    runId.toString(),
                    stageRunId.toString(),
                    upstreamStageRunId.toString(),
                    artifactIndexId.toString(),
                    at.toEpochMilli(),
                    tenantId.toString(),
                    runId.toString(),
                    stageRunId.toString(),
                    upstreamStageRunId.toString(),
                    artifactIndexId.toString());
        } catch (DataAccessException conflict) {
            if (!ConstraintViolations.isUniqueViolation(conflict)) {
                throw conflict;
            }
        }
    }

    @Override
    public boolean setReleaseBatchIds(UUID tenantId, UUID stageRunId, long runToken, List<UUID> batchIds, Instant at) {
        String json;
        try {
            json = MAPPER.writeValueAsString(batchIds);
        } catch (JacksonException invalid) {
            throw new IllegalStateException("release batch ids cannot be serialized", invalid);
        }
        return jdbc.update(
                        SET_RELEASE_BATCH_IDS,
                        json,
                        at.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

    @Override
    public List<UUID> releaseBatchIds(UUID tenantId, UUID stageRunId) {
        List<String> rows =
                jdbc.queryForList(SELECT_RELEASE_BATCH_IDS, String.class, tenantId.toString(), stageRunId.toString());
        if (rows.isEmpty() || rows.getFirst() == null) {
            return List.of();
        }
        try {
            return List.of(MAPPER.readValue(rows.getFirst(), UUID[].class));
        } catch (JacksonException invalid) {
            throw new IllegalStateException("stored release batch ids are invalid", invalid);
        }
    }

    @Override
    public boolean requestStageCancel(UUID tenantId, UUID stageRunId, String ackToken, Instant requestedAt) {
        return jdbc.update(
                        REQUEST_STAGE_CANCEL,
                        requestedAt.toEpochMilli(),
                        ackToken,
                        requestedAt.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString())
                == 1;
    }

    @Override
    public boolean recordLateCancelAck(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            int attempt,
            String ackToken,
            PipelineCancelResult result,
            Instant at) {
        return jdbc.update(
                        RECORD_LATE_CANCEL_ACK,
                        at.toEpochMilli(),
                        result.name(),
                        ackToken,
                        at.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        stageRunId.toString(),
                        attempt,
                        ackToken)
                == 1;
    }

    @Override
    public boolean acknowledgeStageCancel(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            int attempt,
            String ackToken,
            PipelineCancelResult result,
            boolean descendantsExited,
            boolean releasePartial,
            Instant at) {
        boolean clean = descendantsExited
                && (result == PipelineCancelResult.EXITED || result == PipelineCancelResult.ALREADY_EXITED);
        String errorCode = clean
                ? null
                : !descendantsExited || result == PipelineCancelResult.TIMEOUT
                        ? "CANCEL_TIMEOUT"
                        : "CANCEL_" + result.name();
        boolean written = jdbc.update(
                        ACKNOWLEDGE_STAGE_CANCEL,
                        clean,
                        releasePartial,
                        clean,
                        clean,
                        at.toEpochMilli(),
                        result.name(),
                        clean,
                        clean ? "TIMEOUT" : errorCode,
                        at.toEpochMilli(),
                        at.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        stageRunId.toString(),
                        attempt,
                        ackToken)
                == 1;
        if (written) {
            mirrorAttemptToAggregate(tenantId, stageRunId, at);
        }
        return written;
    }

    @Override
    public List<PipelineStageRun> dueStages(Instant now) {
        return jdbc.query(SELECT_DUE_STAGES, STAGE_RUN_MAPPER, now.toEpochMilli());
    }

    @Override
    public void appendLog(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long runToken,
            long seqStart,
            long seqEnd,
            String content,
            long bytes,
            Instant at) {
        int inserted = jdbc.update(
                INSERT_LOG_CHUNK,
                tenantId.toString(),
                UUID.randomUUID().toString(),
                runId.toString(),
                stageRunId.toString(),
                seqStart,
                seqEnd,
                PipelineLogEncoding.IDENTITY.name(),
                content,
                bytes,
                at.toEpochMilli(),
                tenantId.toString(),
                stageRunId.toString(),
                tenantId.toString(),
                runId.toString(),
                runToken);
        if (inserted != 1) {
            throw new PipelineConflictException("stale pipeline lease cannot append a log", null);
        }
        int updated = jdbc.update(
                ADVANCE_LOG_CURSOR,
                seqEnd + 1,
                bytes,
                at.toEpochMilli(),
                tenantId.toString(),
                stageRunId.toString(),
                runToken);
        if (updated != 1) {
            throw new PipelineConflictException("stale pipeline lease cannot advance a log cursor", null);
        }
    }

    @Override
    public boolean updateBuildLogCursor(UUID tenantId, UUID stageRunId, long runToken, long cursor, Instant at) {
        return jdbc.update(
                        ADVANCE_BUILD_LOG_CURSOR,
                        cursor,
                        at.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

    @Override
    public boolean markLogTruncated(UUID tenantId, UUID stageRunId, long runToken, Instant at) {
        return jdbc.update(MARK_LOG_TRUNCATED, at.toEpochMilli(), tenantId.toString(), stageRunId.toString(), runToken)
                == 1;
    }

    @Override
    public List<PipelineStageLogChunk> logs(UUID tenantId, UUID stageRunId, Integer attempt, long afterSeq, int limit) {
        String sql = SELECT_LOG_CHUNKS;
        List<Object> args = new ArrayList<>();
        args.add(tenantId.toString());
        args.add(stageRunId.toString());
        if (attempt != null) {
            sql += " AND attempt = ?";
            args.add(attempt);
        }
        sql += " AND seq_end >= ? ORDER BY seq_start LIMIT ?";
        args.add(afterSeq);
        args.add(limit);
        return jdbc.query(sql, CHUNK_MAPPER, args.toArray());
    }

    @Override
    public int collectLogs(Instant before) {
        return jdbc.update(DELETE_EXPIRED_LOG_CHUNKS, before.toEpochMilli());
    }

    @Override
    public void createArtifact(PipelineArtifactIndex artifact, long runToken) {
        int inserted = jdbc.update(
                INSERT_ARTIFACT,
                artifact.tenantId().toString(),
                artifact.id().toString(),
                artifact.runId().toString(),
                artifact.stageRunId().toString(),
                artifact.buildRunId().toString(),
                artifact.configId().toString(),
                artifact.buildNo(),
                artifact.runnerId().toString(),
                artifact.artifactRoot(),
                artifact.manifestPath(),
                artifact.manifestSha256(),
                artifact.fileCount(),
                artifact.totalBytes(),
                instant(artifact.expiresAt()),
                artifact.createdAt().toEpochMilli(),
                artifact.attempt(),
                artifact.tenantId().toString(),
                artifact.runId().toString(),
                runToken);
        if (inserted != 1) {
            throw new PipelineConflictException("stale pipeline lease cannot index an artifact", null);
        }
        jdbc.update(
                UPDATE_STAGE_ARTIFACT_COUNT,
                artifact.createdAt().toEpochMilli(),
                artifact.tenantId().toString(),
                artifact.stageRunId().toString());
    }

    @Override
    public List<PipelineArtifactIndex> artifacts(UUID tenantId, UUID runId) {
        return jdbc.query(SELECT_ARTIFACTS, ARTIFACT_MAPPER, tenantId.toString(), runId.toString());
    }

    @Override
    public List<PipelineArtifactIndex> artifactsForStage(UUID tenantId, UUID runId, UUID stageRunId, Integer attempt) {
        StringBuilder sql = new StringBuilder("SELECT ")
                .append(ARTIFACT_COLUMNS)
                .append(" FROM pipeline_artifact_index WHERE tenant_id = ? AND run_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenantId.toString());
        args.add(runId.toString());
        if (stageRunId != null) {
            sql.append(" AND stage_run_id = ?");
            args.add(stageRunId.toString());
        }
        if (attempt != null) {
            sql.append(" AND attempt = ?");
            args.add(attempt);
        }
        sql.append(" ORDER BY created_at_epoch_millis, id");
        return jdbc.query(sql.toString(), ARTIFACT_MAPPER, args.toArray());
    }

    @Override
    public Optional<PipelineArtifactIndex> artifact(UUID tenantId, UUID artifactId) {
        return jdbc.query(SELECT_ARTIFACT, ARTIFACT_MAPPER, tenantId.toString(), artifactId.toString()).stream()
                .findFirst();
    }

    @Override
    public void createNotification(PipelineNotificationDelivery delivery, long runToken) {
        // The delivery names a stage run, not a run: the fencing check has to go through the stage to the run
        // that owns it, the same join UPDATE_DELIVERY makes. Comparing the stage id against pipeline_run.id -
        // which this insert did until the first real-engine test - matched one row in no database at all.
        int inserted = jdbc.update(
                INSERT_NOTIFICATION,
                delivery.tenantId().toString(),
                delivery.id().toString(),
                delivery.stageRunId().toString(),
                delivery.channelId().toString(),
                instant(delivery.sendStartedAt()),
                delivery.status().name(),
                delivery.attempts(),
                instant(delivery.nextAttemptAt()),
                instant(delivery.lastAttemptAt()),
                delivery.lastError(),
                delivery.createdAt().toEpochMilli(),
                delivery.updatedAt().toEpochMilli(),
                delivery.tenantId().toString(),
                delivery.stageRunId().toString(),
                runToken);
        if (inserted != 1) {
            throw new PipelineConflictException("stale pipeline lease cannot create a notification", null);
        }
    }

    @Override
    public boolean claimNotification(
            UUID tenantId, UUID deliveryId, Instant seenNextAttemptAt, Instant leaseUntil, long runToken) {
        return jdbc.update(
                        CLAIM_PIPELINE_NOTIFICATION,
                        leaseUntil.toEpochMilli(),
                        leaseUntil.toEpochMilli(),
                        tenantId.toString(),
                        deliveryId.toString(),
                        seenNextAttemptAt.toEpochMilli(),
                        runToken)
                == 1;
    }

    @Override
    public boolean markNotificationSendStarted(
            UUID tenantId,
            UUID deliveryId,
            Instant expectedNextAttemptAt,
            int expectedAttempts,
            Instant startedAt,
            long runToken) {
        return jdbc.update(
                        MARK_NOTIFICATION_SEND_STARTED,
                        startedAt.toEpochMilli(),
                        startedAt.toEpochMilli(),
                        tenantId.toString(),
                        deliveryId.toString(),
                        expectedNextAttemptAt.toEpochMilli(),
                        expectedAttempts,
                        runToken)
                == 1;
    }

    @Override
    public Optional<PipelineNotificationDelivery> notification(UUID tenantId, UUID deliveryId) {
        return jdbc
                .query(
                        "SELECT " + NOTIFICATION_COLUMNS + " FROM pipeline_notification_delivery"
                                + " WHERE tenant_id = ? AND id = ?",
                        NOTIFICATION_MAPPER,
                        tenantId.toString(),
                        deliveryId.toString())
                .stream()
                .findFirst();
    }

    @Override
    public List<PipelineNotificationDelivery> dueNotifications(Instant now, int limit) {
        return jdbc.query(SELECT_DUE_NOTIFICATIONS, NOTIFICATION_MAPPER, now.toEpochMilli(), limit);
    }

    @Override
    public boolean updateNotification(PipelineNotificationDelivery delivery, long runToken) {
        return jdbc.update(
                        UPDATE_DELIVERY,
                        delivery.status().name(),
                        delivery.attempts(),
                        instant(delivery.sendStartedAt()),
                        instant(delivery.nextAttemptAt()),
                        instant(delivery.lastAttemptAt()),
                        delivery.lastError(),
                        delivery.updatedAt().toEpochMilli(),
                        delivery.tenantId().toString(),
                        delivery.id().toString(),
                        runToken)
                == 1;
    }

    @Override
    public boolean updateNotification(
            PipelineNotificationDelivery delivery, long runToken, Instant expectedNextAttemptAt, int expectedAttempts) {
        return jdbc.update(
                        UPDATE_CLAIMED_DELIVERY,
                        delivery.status().name(),
                        delivery.attempts(),
                        instant(delivery.sendStartedAt()),
                        instant(delivery.nextAttemptAt()),
                        instant(delivery.lastAttemptAt()),
                        delivery.lastError(),
                        delivery.updatedAt().toEpochMilli(),
                        delivery.tenantId().toString(),
                        delivery.id().toString(),
                        runToken,
                        expectedNextAttemptAt.toEpochMilli(),
                        expectedAttempts)
                == 1;
    }

    @Override
    public boolean updateNotificationAfterCancel(
            PipelineNotificationDelivery delivery, long runToken, Instant expectedNextAttemptAt, int expectedAttempts) {
        return jdbc.update(
                        UPDATE_CLAIMED_DELIVERY_AFTER_CANCEL,
                        delivery.status().name(),
                        delivery.attempts(),
                        instant(delivery.sendStartedAt()),
                        instant(delivery.nextAttemptAt()),
                        instant(delivery.lastAttemptAt()),
                        delivery.lastError(),
                        delivery.updatedAt().toEpochMilli(),
                        delivery.tenantId().toString(),
                        delivery.id().toString(),
                        runToken,
                        expectedNextAttemptAt.toEpochMilli(),
                        expectedAttempts)
                == 1;
    }

    @Override
    public List<PipelineRun> runsAwaitingCancelAck() {
        return jdbc.query(SELECT_RUNS_WITH_STAGES, RUN_MAPPER);
    }

    @Override
    public List<PipelineRun> runsAwaitingCancelAckForAgent(UUID tenantId, UUID agentId) {
        return jdbc.query(
                SELECT_RUN_BY_ID_WITH_STAGES, RUN_MAPPER, tenantId.toString(), agentId.toString(), agentId.toString());
    }

    private PipelineDefinition withStages(PipelineDefinition definition) {
        List<PipelineStageDefinition> stages = jdbc.query(
                SELECT_STAGE_DEFINITIONS,
                STAGE_DEFINITION_MAPPER,
                definition.tenantId().toString(),
                definition.id().toString());
        return new PipelineDefinition(
                definition.id(),
                definition.tenantId(),
                definition.name(),
                definition.description(),
                definition.enabled(),
                definition.definitionVersion(),
                definition.nextRunNo(),
                definition.createdBy(),
                definition.createdAt(),
                definition.updatedBy(),
                definition.updatedAt(),
                definition.deletedAt(),
                stages,
                definition.options());
    }

    private void insertStageDefinition(PipelineStageDefinition stage) {
        jdbc.update(
                INSERT_STAGE_DEFINITION,
                stage.tenantId().toString(),
                stage.id().toString(),
                stage.definitionId().toString(),
                stage.stageKey(),
                stage.kind().name(),
                stage.positionIndex(),
                stage.configVersion(),
                stage.configJson(),
                stage.failurePolicy() == PipelineFailurePolicy.STOP_PIPELINE
                                || stage.failurePolicy() == PipelineFailurePolicy.STOP_BRANCH
                        ? "STOP"
                        : stage.failurePolicy().name(),
                stage.runIf().name(),
                stage.timeoutSeconds(),
                stage.enabled(),
                stage.parallelGroup(),
                stage.createdAt().toEpochMilli(),
                stage.updatedAt().toEpochMilli(),
                PipelineJson.writeDependencies(stage.dependsOn()),
                PipelineJson.writeStageOrchestration(stage.orchestration(), stage.failurePolicy()));
    }

    private void insertRun(PipelineRun run) {
        jdbc.update(
                INSERT_RUN,
                run.tenantId().toString(),
                run.id().toString(),
                run.definitionId().toString(),
                run.definitionVersion(),
                run.definitionSnapshotJson(),
                run.runNo(),
                run.status().name(),
                run.triggerSource().name(),
                run.triggeredBy(),
                run.idempotencyKey(),
                uuid(run.rerunOf()),
                instant(run.cancelRequestedAt()),
                instant(run.cancelDeadlineAt()),
                instant(run.startedAt()),
                instant(run.endedAt()),
                run.errorCode(),
                run.errorMessage(),
                run.leaseOwnerInstanceId(),
                instant(run.leaseExpiresAt()),
                instant(run.heartbeatAt()),
                run.fencingToken(),
                run.createdAt().toEpochMilli(),
                run.updatedAt().toEpochMilli(),
                uuid(run.execution().parentRunId()),
                uuid(run.execution().rootRunId()),
                uuid(run.execution().parentStageRunId()),
                run.execution().callDepth(),
                run.execution().chainDepth(),
                uuid(run.execution().chainTriggerId()),
                run.execution().parametersJson(),
                run.execution().outputsJson(),
                run.execution().concurrencyKey(),
                run.execution().queueState().name(),
                run.execution().priority(),
                instant(run.execution().queuedAt()),
                instant(run.execution().queueExpiresAt()),
                instant(run.execution().chainEnqueuedAt()),
                run.execution().definitionRevision(),
                run.execution().definitionFormatVersion(),
                run.execution().executionMode().name());
    }

    private record DefinitionPredicate(String sql, List<Object> args) {}

    private static final RowMapper<PipelineDefinition> DEFINITION_MAPPER = JdbcPipelineRows::mapDefinition;
    private static final RowMapper<PipelineStageDefinition> STAGE_DEFINITION_MAPPER =
            JdbcPipelineRows::mapStageDefinition;
    private static final RowMapper<PipelineRun> RUN_MAPPER = JdbcPipelineRows::mapRun;
    private static final RowMapper<PipelineStageRun> STAGE_RUN_MAPPER = JdbcPipelineRows::mapStageRun;
    private static final RowMapper<PipelineStageLogChunk> CHUNK_MAPPER = JdbcPipelineRows::mapChunk;
    private static final RowMapper<PipelineArtifactIndex> ARTIFACT_MAPPER = JdbcPipelineRows::mapArtifact;
    private static final RowMapper<PipelineNotificationDelivery> NOTIFICATION_MAPPER =
            JdbcPipelineRows::mapNotification;

    private String currentRead(String sql) {
        return vendor == DatabaseVendor.SQLITE ? sql : sql + " FOR UPDATE";
    }

    private static String placeholders(int count) {
        return String.join(", ", Collections.nCopies(count, "?"));
    }

    private static Long instant(Instant value) {
        return value == null ? null : value.toEpochMilli();
    }

    private static String uuid(UUID value) {
        return value == null ? null : value.toString();
    }
}

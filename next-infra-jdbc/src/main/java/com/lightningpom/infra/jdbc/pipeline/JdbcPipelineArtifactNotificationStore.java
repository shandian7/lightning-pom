package com.lightningpom.infra.jdbc.pipeline;

import com.lightningpom.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineNotificationDelivery;
import com.lightningpom.core.pipeline.PipelineStageUpstreamArtifact;
import com.lightningpom.infra.jdbc.ConstraintViolations;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * The artifact-index and notification half of the pipeline store: stage upstream links, mapped artifacts,
 * release-batch stamps, artifact rows, and the notification delivery queue.
 *
 * <p>Split out of {@link JdbcPipelineStore}. SQL text and fencing semantics are unchanged; the mapper is passed
 * in because the batch-id JSON round-trips through the same boundary as the rest of the row documents.
 */
final class JdbcPipelineArtifactNotificationStore {

    private static final String ARTIFACT_COLUMNS =
            "tenant_id, id, run_id, stage_run_id, build_run_id, config_id, build_no, runner_id, artifact_root,"
                    + " manifest_path, manifest_sha256, file_count, total_bytes, expires_at_epoch_millis,"
                    + " created_at_epoch_millis, attempt";
    private static final String INSERT_ARTIFACT =
            "INSERT INTO pipeline_artifact_index (" + ARTIFACT_COLUMNS + ") SELECT "
                    + JdbcPipelineSql.placeholders(ARTIFACT_COLUMNS.split(",").length)
                    + " FROM pipeline_run r WHERE r.tenant_id = ? AND r.id = ? AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED')";
    private static final String SELECT_ARTIFACTS =
            "SELECT " + ARTIFACT_COLUMNS + " FROM pipeline_artifact_index WHERE tenant_id = ? AND run_id = ?"
                    + " ORDER BY created_at_epoch_millis, id";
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
                    + JdbcPipelineSql.placeholders(NOTIFICATION_COLUMNS.split(",").length)
                    + " FROM pipeline_run r JOIN pipeline_stage_run s"
                    + " ON s.tenant_id = r.tenant_id AND s.run_id = r.id"
                    + " WHERE r.tenant_id = ? AND s.id = ? AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED')";
    private static final String SELECT_DUE_NOTIFICATIONS =
            "SELECT " + NOTIFICATION_COLUMNS + " FROM pipeline_notification_delivery WHERE status = 'PENDING'"
                    + " AND send_started_at_epoch_millis IS NULL AND next_attempt_at_epoch_millis <= ?"
                    + " ORDER BY next_attempt_at_epoch_millis LIMIT ?";
    private static final String UPDATE_DELIVERY = "UPDATE pipeline_notification_delivery SET status = ?, attempts = ?,"
            + " send_started_at_epoch_millis = ?, next_attempt_at_epoch_millis = ?,"
            + " last_attempt_at_epoch_millis = ?, last_error = ?,"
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

    private static final String INSERT_UPSTREAM_ARTIFACT =
            "INSERT INTO pipeline_stage_upstream_artifact (tenant_id, id, run_id, stage_run_id,"
                    + " upstream_stage_run_id, artifact_index_id, created_at_epoch_millis)"
                    + " SELECT ?, ?, ?, ?, ?, ?, ? FROM pipeline_run r WHERE r.tenant_id = ?"
                    + " AND r.id = ? AND r.fencing_token = ? AND r.status IN ('QUEUED','RUNNING','PAUSED')"
                    + " AND EXISTS (SELECT 1 FROM pipeline_stage_run s WHERE s.tenant_id = r.tenant_id"
                    + " AND s.id = ? AND s.run_id = r.id)";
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

    private static final String SET_RELEASE_BATCH_IDS =
            "UPDATE pipeline_stage_run SET release_batch_ids_json = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND release_batch_ids_json IS NULL"
                    + " AND EXISTS (SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED','RUNNING','PAUSED'))";
    private static final String SELECT_RELEASE_BATCH_IDS =
            "SELECT release_batch_ids_json FROM pipeline_stage_run WHERE tenant_id = ? AND id = ?";

    private static final RowMapper<PipelineArtifactIndex> ARTIFACT_MAPPER = JdbcPipelineRows::mapArtifact;
    private static final RowMapper<PipelineNotificationDelivery> NOTIFICATION_MAPPER =
            JdbcPipelineRows::mapNotification;

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    JdbcPipelineArtifactNotificationStore(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    void createUpstreamArtifact(PipelineStageUpstreamArtifact link, long runToken) {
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

    void createMappedArtifact(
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

    boolean setReleaseBatchIds(UUID tenantId, UUID stageRunId, long runToken, List<UUID> batchIds, Instant at) {
        String json;
        try {
            json = mapper.writeValueAsString(batchIds);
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

    List<UUID> releaseBatchIds(UUID tenantId, UUID stageRunId) {
        List<String> rows =
                jdbc.queryForList(SELECT_RELEASE_BATCH_IDS, String.class, tenantId.toString(), stageRunId.toString());
        if (rows.isEmpty() || rows.getFirst() == null) {
            return List.of();
        }
        try {
            return List.of(mapper.readValue(rows.getFirst(), UUID[].class));
        } catch (JacksonException invalid) {
            throw new IllegalStateException("stored release batch ids are invalid", invalid);
        }
    }

    void createArtifact(PipelineArtifactIndex artifact, long runToken) {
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
                JdbcPipelineSql.instant(artifact.expiresAt()),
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

    List<PipelineArtifactIndex> artifacts(UUID tenantId, UUID runId) {
        return jdbc.query(SELECT_ARTIFACTS, ARTIFACT_MAPPER, tenantId.toString(), runId.toString());
    }

    List<PipelineArtifactIndex> artifactsForStage(UUID tenantId, UUID runId, UUID stageRunId, Integer attempt) {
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

    Optional<PipelineArtifactIndex> artifact(UUID tenantId, UUID artifactId) {
        return jdbc.query(SELECT_ARTIFACT, ARTIFACT_MAPPER, tenantId.toString(), artifactId.toString()).stream()
                .findFirst();
    }

    void createNotification(PipelineNotificationDelivery delivery, long runToken) {
        // The delivery names a stage run, not a run: the fencing check has to go through the stage to the run
        // that owns it, the same join UPDATE_DELIVERY makes. Comparing the stage id against pipeline_run.id -
        // which this insert did until the first real-engine test - matched one row in no database at all.
        int inserted = jdbc.update(
                INSERT_NOTIFICATION,
                delivery.tenantId().toString(),
                delivery.id().toString(),
                delivery.stageRunId().toString(),
                delivery.channelId().toString(),
                JdbcPipelineSql.instant(delivery.sendStartedAt()),
                delivery.status().name(),
                delivery.attempts(),
                JdbcPipelineSql.instant(delivery.nextAttemptAt()),
                JdbcPipelineSql.instant(delivery.lastAttemptAt()),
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

    boolean claimNotification(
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

    boolean markNotificationSendStarted(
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

    Optional<PipelineNotificationDelivery> notification(UUID tenantId, UUID deliveryId) {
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

    List<PipelineNotificationDelivery> dueNotifications(Instant now, int limit) {
        return jdbc.query(SELECT_DUE_NOTIFICATIONS, NOTIFICATION_MAPPER, now.toEpochMilli(), limit);
    }

    boolean updateNotification(PipelineNotificationDelivery delivery, long runToken) {
        return jdbc.update(
                        UPDATE_DELIVERY,
                        delivery.status().name(),
                        delivery.attempts(),
                        JdbcPipelineSql.instant(delivery.sendStartedAt()),
                        JdbcPipelineSql.instant(delivery.nextAttemptAt()),
                        JdbcPipelineSql.instant(delivery.lastAttemptAt()),
                        delivery.lastError(),
                        delivery.updatedAt().toEpochMilli(),
                        delivery.tenantId().toString(),
                        delivery.id().toString(),
                        runToken)
                == 1;
    }

    boolean updateNotification(
            PipelineNotificationDelivery delivery, long runToken, Instant expectedNextAttemptAt, int expectedAttempts) {
        return jdbc.update(
                        UPDATE_CLAIMED_DELIVERY,
                        delivery.status().name(),
                        delivery.attempts(),
                        JdbcPipelineSql.instant(delivery.sendStartedAt()),
                        JdbcPipelineSql.instant(delivery.nextAttemptAt()),
                        JdbcPipelineSql.instant(delivery.lastAttemptAt()),
                        delivery.lastError(),
                        delivery.updatedAt().toEpochMilli(),
                        delivery.tenantId().toString(),
                        delivery.id().toString(),
                        runToken,
                        expectedNextAttemptAt.toEpochMilli(),
                        expectedAttempts)
                == 1;
    }

    boolean updateNotificationAfterCancel(
            PipelineNotificationDelivery delivery, long runToken, Instant expectedNextAttemptAt, int expectedAttempts) {
        return jdbc.update(
                        UPDATE_CLAIMED_DELIVERY_AFTER_CANCEL,
                        delivery.status().name(),
                        delivery.attempts(),
                        JdbcPipelineSql.instant(delivery.sendStartedAt()),
                        JdbcPipelineSql.instant(delivery.nextAttemptAt()),
                        JdbcPipelineSql.instant(delivery.lastAttemptAt()),
                        delivery.lastError(),
                        delivery.updatedAt().toEpochMilli(),
                        delivery.tenantId().toString(),
                        delivery.id().toString(),
                        runToken,
                        expectedNextAttemptAt.toEpochMilli(),
                        expectedAttempts)
                == 1;
    }
}

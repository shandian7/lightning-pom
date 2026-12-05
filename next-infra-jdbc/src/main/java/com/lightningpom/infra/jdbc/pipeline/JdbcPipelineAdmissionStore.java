package com.lightningpom.infra.jdbc.pipeline;

import com.lightningpom.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.core.pipeline.PipelineConcurrencyPolicy;
import com.lightningpom.core.pipeline.PipelineQueueItem;
import com.lightningpom.infra.jdbc.DatabaseVendor;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

public class JdbcPipelineAdmissionStore implements PipelineAdmissionStore {

    private static final String QUEUE_COLUMNS =
            "tenant_id, id, subject_type, subject_id, run_id, stage_run_id, concurrency_key, priority, state,"
                    + " queued_at_epoch_millis, expires_at_epoch_millis, claim_token, claim_expires_at_epoch_millis,"
                    + " created_at_epoch_millis, updated_at_epoch_millis";
    private static final String POLICY_COLUMNS =
            "tenant_id, scope, scope_key, max_active_runs, max_active_stages, weight, version, updated_by,"
                    + " updated_at_epoch_millis";
    private static final String INSERT_QUEUE_ITEM = "INSERT INTO pipeline_queue_item (" + QUEUE_COLUMNS
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    private static final String SELECT_QUEUE_BY_ID =
            "SELECT " + QUEUE_COLUMNS + " FROM pipeline_queue_item WHERE tenant_id = ? AND id = ?";
    private static final String SELECT_QUEUE_GLOBAL =
            "SELECT " + QUEUE_COLUMNS + " FROM pipeline_queue_item WHERE id = ?";
    private static final String SELECT_QUEUE_BY_SUBJECT = "SELECT " + QUEUE_COLUMNS + " FROM pipeline_queue_item"
            + " WHERE tenant_id = ? AND subject_type = ? AND subject_id = ?";
    private static final String SELECT_QUEUE_TENANT = "SELECT " + QUEUE_COLUMNS + " FROM pipeline_queue_item"
            + " WHERE tenant_id = ? AND (? IS NULL OR state = ?)"
            + " ORDER BY priority, queued_at_epoch_millis, id LIMIT ? OFFSET ?";
    private static final String SELECT_QUEUE_ALL = "SELECT " + QUEUE_COLUMNS + " FROM pipeline_queue_item"
            + " WHERE (? IS NULL OR state = ?)"
            + " ORDER BY priority, queued_at_epoch_millis, id LIMIT ? OFFSET ?";
    private static final String COUNT_QUEUE_TENANT =
            "SELECT COUNT(*) FROM pipeline_queue_item WHERE tenant_id = ? AND (? IS NULL OR state = ?)";
    private static final String COUNT_QUEUE_ALL =
            "SELECT COUNT(*) FROM pipeline_queue_item WHERE (? IS NULL OR state = ?)";
    private static final String COUNT_WAITING_QUEUE =
            "SELECT COUNT(*) FROM pipeline_queue_item" + " WHERE tenant_id = ? AND state IN ('WAITING','CLAIMED')";
    private static final String CLAIM_QUEUE_ITEM = "UPDATE pipeline_queue_item SET state = 'CLAIMED', claim_token = ?,"
            + " claim_expires_at_epoch_millis = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND (state = 'WAITING'"
            + " OR (state = 'CLAIMED' AND claim_expires_at_epoch_millis <= ?))";
    private static final String ADMIT_QUEUE_ITEM =
            "UPDATE pipeline_queue_item SET state = 'ADMITTED', claim_token = NULL,"
                    + " claim_expires_at_epoch_millis = NULL, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND state = 'CLAIMED' AND claim_token = ?";
    private static final String EXPIRE_QUEUE_ITEM =
            "UPDATE pipeline_queue_item SET state = 'EXPIRED', claim_token = NULL,"
                    + " claim_expires_at_epoch_millis = NULL, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND state IN ('WAITING','CLAIMED')";
    private static final String CANCEL_QUEUE_ITEM =
            "UPDATE pipeline_queue_item SET state = 'CANCELLED', claim_token = NULL,"
                    + " claim_expires_at_epoch_millis = NULL, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND state IN ('WAITING','CLAIMED','ADMITTED')";
    private static final String ADMIT_RUN_SUBJECT =
            "UPDATE pipeline_run SET queue_state = 'ADMITTED', updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status = 'QUEUED'";
    private static final String ADMIT_STAGE_SUBJECT =
            "UPDATE pipeline_stage_run SET queue_state = 'ADMITTED', updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status = 'QUEUED'";
    private static final String EXPIRE_RUN_SUBJECT =
            "UPDATE pipeline_run SET queue_state = 'EXPIRED', queue_expires_at_epoch_millis = ?,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND status = 'QUEUED'";
    private static final String EXPIRE_STAGE_SUBJECT =
            "UPDATE pipeline_stage_run SET queue_state = 'EXPIRED', queue_expires_at_epoch_millis = ?,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND status = 'QUEUED'";
    private static final String LOCK_TENANT_POLICY_MYSQL = "SELECT version FROM pipeline_concurrency_policy"
            + " WHERE tenant_id = ? AND scope = 'TENANT' AND scope_key = ? FOR UPDATE";
    private static final String LOCK_TENANT_POLICY_SQLITE = "SELECT version FROM pipeline_concurrency_policy"
            + " WHERE tenant_id = ? AND scope = 'TENANT' AND scope_key = ?";
    private static final String LOCK_GLOBAL_POLICY_MYSQL = "SELECT version FROM pipeline_concurrency_policy"
            + " WHERE tenant_id = ? AND scope = 'GLOBAL' AND scope_key = '*' FOR UPDATE";
    private static final String LOCK_GLOBAL_POLICY_SQLITE = "SELECT version FROM pipeline_concurrency_policy"
            + " WHERE tenant_id = ? AND scope = 'GLOBAL' AND scope_key = '*'";
    private static final String COUNT_ACTIVE_LOCKS = "SELECT COUNT(*) FROM pipeline_resource_lock"
            + " WHERE tenant_id = ? AND lock_key = ? AND released_at_epoch_millis IS NULL";
    private static final String INSERT_RESOURCE_LOCK = "INSERT INTO pipeline_resource_lock"
            + " (tenant_id, lock_key, holder_type, holder_id, acquired_at_epoch_millis,"
            + " released_at_epoch_millis) VALUES (?, ?, ?, ?, ?, NULL)";
    private static final String RELEASE_RESOURCE_LOCK = "UPDATE pipeline_resource_lock SET released_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND lock_key = ? AND holder_id = ?"
            + " AND released_at_epoch_millis IS NULL";
    private static final String RELEASE_RUN_LOCKS = "UPDATE pipeline_resource_lock SET released_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND released_at_epoch_millis IS NULL AND holder_id IN"
            + " (SELECT id FROM pipeline_stage_run WHERE tenant_id = ? AND run_id = ?)";
    private static final String SELECT_POLICY = "SELECT " + POLICY_COLUMNS + " FROM pipeline_concurrency_policy"
            + " WHERE tenant_id = ? AND scope = ? AND scope_key = ?";
    private static final String SELECT_POLICIES = "SELECT " + POLICY_COLUMNS + " FROM pipeline_concurrency_policy"
            + " ORDER BY scope, scope_key, tenant_id LIMIT ? OFFSET ?";
    private static final String COUNT_POLICIES = "SELECT COUNT(*) FROM pipeline_concurrency_policy";
    private static final String UPSERT_POLICY_MYSQL =
            "INSERT INTO pipeline_concurrency_policy (" + POLICY_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"
                    + " ON DUPLICATE KEY UPDATE max_active_runs = VALUES(max_active_runs),"
                    + " max_active_stages = VALUES(max_active_stages), weight = VALUES(weight),"
                    + " version = version + 1, updated_by = VALUES(updated_by),"
                    + " updated_at_epoch_millis = VALUES(updated_at_epoch_millis)";
    private static final String UPSERT_POLICY_SQLITE =
            "INSERT INTO pipeline_concurrency_policy (" + POLICY_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"
                    + " ON CONFLICT(tenant_id, scope, scope_key) DO UPDATE SET"
                    + " max_active_runs = excluded.max_active_runs,"
                    + " max_active_stages = excluded.max_active_stages, weight = excluded.weight,"
                    + " version = version + 1, updated_by = excluded.updated_by,"
                    + " updated_at_epoch_millis = excluded.updated_at_epoch_millis";
    private static final String UPDATE_POLICY =
            "UPDATE pipeline_concurrency_policy SET max_active_runs = ?, max_active_stages = ?,"
                    + " weight = ?, version = version + 1, updated_by = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND scope = ? AND scope_key = ? AND version = ?";
    private static final RowMapper<PipelineQueueItem> QUEUE_ROW = (row, index) -> queue(row);
    private static final RowMapper<PipelineConcurrencyPolicy> POLICY_ROW = (row, index) -> policy(row);

    private final JdbcTemplate jdbc;
    private final DatabaseVendor vendor;

    public JdbcPipelineAdmissionStore(JdbcTemplate jdbc, DatabaseVendor vendor) {
        this.jdbc = jdbc;
        this.vendor = vendor;
    }

    @Override
    public void createQueueItem(PipelineQueueItem item) {
        jdbc.update(
                INSERT_QUEUE_ITEM,
                item.tenantId().toString(),
                item.id().toString(),
                item.subjectType().name(),
                item.subjectId().toString(),
                item.runId().toString(),
                item.stageRunId() == null ? null : item.stageRunId().toString(),
                item.concurrencyKey(),
                item.priority(),
                item.state().name(),
                item.queuedAt().toEpochMilli(),
                item.expiresAt().toEpochMilli(),
                item.claimToken(),
                item.claimExpiresAt() == null ? null : item.claimExpiresAt().toEpochMilli(),
                item.createdAt().toEpochMilli(),
                item.updatedAt().toEpochMilli());
    }

    @Override
    public Optional<PipelineQueueItem> findQueueItem(UUID tenantId, UUID queueItemId) {
        return jdbc
                .query(currentRead(SELECT_QUEUE_BY_ID), QUEUE_ROW, tenantId.toString(), queueItemId.toString())
                .stream()
                .findFirst();
    }

    @Override
    public Optional<PipelineQueueItem> findQueueItemGlobally(UUID queueItemId) {
        return jdbc.query(currentRead(SELECT_QUEUE_GLOBAL), QUEUE_ROW, queueItemId.toString()).stream()
                .findFirst();
    }

    @Override
    public Optional<PipelineQueueItem> findQueueItemForSubject(
            UUID tenantId, PipelineQueueItem.SubjectType subjectType, UUID subjectId) {
        return jdbc
                .query(
                        currentRead(SELECT_QUEUE_BY_SUBJECT),
                        QUEUE_ROW,
                        tenantId.toString(),
                        subjectType.name(),
                        subjectId.toString())
                .stream()
                .findFirst();
    }

    @Override
    public List<PipelineQueueItem> queueItems(UUID tenantId, PipelineQueueItem.State state, int limit, long offset) {
        return jdbc.query(
                SELECT_QUEUE_TENANT,
                QUEUE_ROW,
                tenantId.toString(),
                state == null ? null : state.name(),
                state == null ? null : state.name(),
                limit,
                offset);
    }

    @Override
    public int countQueueItems(UUID tenantId, PipelineQueueItem.State state) {
        Integer count = jdbc.queryForObject(
                COUNT_QUEUE_TENANT,
                Integer.class,
                tenantId.toString(),
                state == null ? null : state.name(),
                state == null ? null : state.name());
        return count == null ? 0 : count;
    }

    @Override
    public List<PipelineQueueItem> allQueueItems(PipelineQueueItem.State state, int limit, long offset) {
        return jdbc.query(
                SELECT_QUEUE_ALL,
                QUEUE_ROW,
                state == null ? null : state.name(),
                state == null ? null : state.name(),
                limit,
                offset);
    }

    @Override
    public int countAllQueueItems(PipelineQueueItem.State state) {
        Integer count = jdbc.queryForObject(
                COUNT_QUEUE_ALL,
                Integer.class,
                state == null ? null : state.name(),
                state == null ? null : state.name());
        return count == null ? 0 : count;
    }

    @Override
    public int countWaitingQueueItems(UUID tenantId) {
        Integer count = jdbc.queryForObject(currentRead(COUNT_WAITING_QUEUE), Integer.class, tenantId.toString());
        return count == null ? 0 : count;
    }

    @Override
    public boolean claimQueueItem(UUID tenantId, UUID queueItemId, String token, Instant expiresAt, Instant now) {
        return jdbc.update(
                        CLAIM_QUEUE_ITEM,
                        token,
                        expiresAt.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        queueItemId.toString(),
                        now.toEpochMilli())
                == 1;
    }

    @Override
    public boolean admitQueueItem(UUID tenantId, UUID queueItemId, String token, Instant now) {
        return jdbc.update(ADMIT_QUEUE_ITEM, now.toEpochMilli(), tenantId.toString(), queueItemId.toString(), token)
                == 1;
    }

    @Override
    public boolean expireQueueItem(UUID tenantId, UUID queueItemId, Instant now) {
        return jdbc.update(EXPIRE_QUEUE_ITEM, now.toEpochMilli(), tenantId.toString(), queueItemId.toString()) == 1;
    }

    @Override
    public boolean cancelQueueItem(UUID tenantId, UUID queueItemId, Instant now) {
        return jdbc.update(CANCEL_QUEUE_ITEM, now.toEpochMilli(), tenantId.toString(), queueItemId.toString()) == 1;
    }

    @Override
    public boolean admitSubject(UUID tenantId, PipelineQueueItem.SubjectType subjectType, UUID subjectId, Instant now) {
        String sql = subjectType == PipelineQueueItem.SubjectType.RUN ? ADMIT_RUN_SUBJECT : ADMIT_STAGE_SUBJECT;
        return jdbc.update(sql, now.toEpochMilli(), tenantId.toString(), subjectId.toString()) == 1;
    }

    @Override
    public boolean expireSubject(
            UUID tenantId, PipelineQueueItem.SubjectType subjectType, UUID subjectId, Instant now) {
        String sql = subjectType == PipelineQueueItem.SubjectType.RUN ? EXPIRE_RUN_SUBJECT : EXPIRE_STAGE_SUBJECT;
        return jdbc.update(sql, now.toEpochMilli(), now.toEpochMilli(), tenantId.toString(), subjectId.toString()) == 1;
    }

    @Override
    public void lockAdmission(UUID tenantId) {
        if (findPolicy(tenantId, PipelineConcurrencyPolicy.Scope.TENANT, tenantId.toString())
                .isEmpty()) {
            savePolicy(PipelineConcurrencyPolicy.defaults(
                    tenantId, PipelineConcurrencyPolicy.Scope.TENANT, tenantId.toString()));
        }
        if (findPolicy(PipelineConcurrencyPolicy.GLOBAL_TENANT, PipelineConcurrencyPolicy.Scope.GLOBAL, "*")
                .isEmpty()) {
            savePolicy(PipelineConcurrencyPolicy.defaults(
                    PipelineConcurrencyPolicy.GLOBAL_TENANT, PipelineConcurrencyPolicy.Scope.GLOBAL, "*"));
        }
        String tenantLock = switch (vendor) {
            case SQLITE -> LOCK_TENANT_POLICY_SQLITE;
            case MYSQL, POSTGRESQL -> LOCK_TENANT_POLICY_MYSQL;
        };
        String globalLock = switch (vendor) {
            case SQLITE -> LOCK_GLOBAL_POLICY_SQLITE;
            case MYSQL, POSTGRESQL -> LOCK_GLOBAL_POLICY_MYSQL;
        };
        jdbc.queryForObject(tenantLock, Long.class, tenantId.toString(), tenantId.toString());
        jdbc.queryForObject(globalLock, Long.class, PipelineConcurrencyPolicy.GLOBAL_TENANT.toString());
    }

    @Override
    public boolean acquireResourceLock(
            UUID tenantId,
            String lockKey,
            PipelineQueueItem.SubjectType holderType,
            UUID holderId,
            int maxHolders,
            Instant now) {
        lockAdmission(tenantId);
        Integer held =
                jdbc.queryForObject(currentRead(COUNT_ACTIVE_LOCKS), Integer.class, tenantId.toString(), lockKey);
        if (held != null && held >= maxHolders) {
            return false;
        }
        return jdbc.update(
                        INSERT_RESOURCE_LOCK,
                        tenantId.toString(),
                        lockKey,
                        holderType.name(),
                        holderId.toString(),
                        now.toEpochMilli())
                == 1;
    }

    @Override
    public boolean releaseResourceLock(UUID tenantId, String lockKey, UUID holderId, Instant now) {
        return jdbc.update(RELEASE_RESOURCE_LOCK, now.toEpochMilli(), tenantId.toString(), lockKey, holderId.toString())
                == 1;
    }

    @Override
    public int releaseResourceLocksForRun(UUID tenantId, UUID runId, Instant now) {
        return jdbc.update(
                RELEASE_RUN_LOCKS, now.toEpochMilli(), tenantId.toString(), tenantId.toString(), runId.toString());
    }

    @Override
    public Optional<PipelineConcurrencyPolicy> findPolicy(
            UUID tenantId, PipelineConcurrencyPolicy.Scope scope, String key) {
        return jdbc.query(SELECT_POLICY, POLICY_ROW, tenantId.toString(), scope.name(), key).stream()
                .findFirst();
    }

    @Override
    public Optional<PipelineConcurrencyPolicy> findPolicyForUpdate(
            UUID tenantId, PipelineConcurrencyPolicy.Scope scope, String key) {
        return jdbc.query(currentRead(SELECT_POLICY), POLICY_ROW, tenantId.toString(), scope.name(), key).stream()
                .findFirst();
    }

    @Override
    public List<PipelineConcurrencyPolicy> policies(int limit, long offset) {
        return jdbc.query(SELECT_POLICIES, POLICY_ROW, limit, offset);
    }

    @Override
    public int countPolicies() {
        Integer count = jdbc.queryForObject(COUNT_POLICIES, Integer.class);
        return count == null ? 0 : count;
    }

    @Override
    public PipelineConcurrencyPolicy savePolicy(PipelineConcurrencyPolicy policy) {
        // PostgreSQL spells the conflict update like SQLite does.
        String sql = switch (vendor) {
            case MYSQL -> UPSERT_POLICY_MYSQL;
            case SQLITE, POSTGRESQL -> UPSERT_POLICY_SQLITE;
        };
        jdbc.update(
                sql,
                policy.tenantId().toString(),
                policy.scope().name(),
                policy.scopeKey(),
                policy.maxActiveRuns(),
                policy.maxActiveStages(),
                policy.weight(),
                policy.version(),
                policy.updatedBy(),
                policy.updatedAt().toEpochMilli());
        return findPolicy(policy.tenantId(), policy.scope(), policy.scopeKey()).orElseThrow();
    }

    @Override
    public boolean updatePolicy(PipelineConcurrencyPolicy policy, long expectedVersion) {
        return jdbc.update(
                        UPDATE_POLICY,
                        policy.maxActiveRuns(),
                        policy.maxActiveStages(),
                        policy.weight(),
                        policy.updatedBy(),
                        policy.updatedAt().toEpochMilli(),
                        policy.tenantId().toString(),
                        policy.scope().name(),
                        policy.scopeKey(),
                        expectedVersion)
                == 1;
    }

    private String currentRead(String sql) {
        return vendor == DatabaseVendor.SQLITE ? sql : sql + " FOR UPDATE";
    }

    private static PipelineQueueItem queue(ResultSet row) throws SQLException {
        return new PipelineQueueItem(
                UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("tenant_id")),
                PipelineQueueItem.SubjectType.valueOf(row.getString("subject_type")),
                UUID.fromString(row.getString("subject_id")),
                UUID.fromString(row.getString("run_id")),
                uuid(row, "stage_run_id"),
                row.getString("concurrency_key"),
                row.getInt("priority"),
                PipelineQueueItem.State.valueOf(row.getString("state")),
                Instant.ofEpochMilli(row.getLong("queued_at_epoch_millis")),
                Instant.ofEpochMilli(row.getLong("expires_at_epoch_millis")),
                row.getString("claim_token"),
                instant(row, "claim_expires_at_epoch_millis"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                Instant.ofEpochMilli(row.getLong("updated_at_epoch_millis")));
    }

    private static PipelineConcurrencyPolicy policy(ResultSet row) throws SQLException {
        return new PipelineConcurrencyPolicy(
                UUID.fromString(row.getString("tenant_id")),
                PipelineConcurrencyPolicy.Scope.valueOf(row.getString("scope")),
                row.getString("scope_key"),
                row.getInt("max_active_runs"),
                row.getInt("max_active_stages"),
                row.getInt("weight"),
                row.getLong("version"),
                row.getString("updated_by"),
                Instant.ofEpochMilli(row.getLong("updated_at_epoch_millis")));
    }

    private static UUID uuid(ResultSet row, String column) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : UUID.fromString(value);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : Instant.ofEpochMilli(value);
    }
}

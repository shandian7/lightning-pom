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
package com.lightningpom.pipeline.infra.jdbc.build;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildReleaseRollback;
import com.lightningpom.core.build.BuildReleaseRollbackStatus;
import com.lightningpom.core.build.BuildReleaseRollbackStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The rollback rows: one row per operator's attempt to take a release's files back.
 *
 * <p>The row is created while the rollback runs and finished when every target has an answer, so the
 * history of a release is the history of what was done to it - forwards and backwards - without the
 * release's own terminal being rewritten.
 *
 * <p>Two facts are the engine's to answer. The running claim is the unique index over
 * (tenant_id, running_batch_id): a release may have one rollback running over its files, and the second
 * attempt is refused rather than queued behind the first. The terminal is a compare-and-set on the running
 * status, so the first ending wins and a late second one keeps the first answer.
 */
public final class JdbcBuildReleaseRollbackStore implements BuildReleaseRollbackStore {

    private static final String COLUMNS =
            "tenant_id, id, batch_id, status, target_count, succeeded_count, failed_count, requested_by,"
                    + " requested_at_epoch_millis, finished_at_epoch_millis, failure_reason, failure_detail";

    private static final String INSERT = "INSERT INTO build_release_rollback (" + COLUMNS + ", running_batch_id)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String INSERT_TARGET =
            "INSERT INTO build_release_rollback_target (tenant_id, rollback_id, target_id) VALUES (?, ?, ?)";

    private static final String SELECT_TARGETS = "SELECT target_id FROM build_release_rollback_target"
            + " WHERE tenant_id = ? AND rollback_id = ? ORDER BY target_id";

    private static final String SELECT_ONE =
            "SELECT " + COLUMNS + " FROM build_release_rollback WHERE tenant_id = ? AND id = ?";

    /** Newest first: the operator asks for the latest attempt first. */
    private static final String RECENT = "SELECT " + COLUMNS
            + " FROM build_release_rollback WHERE tenant_id = ? AND batch_id = ?"
            + " ORDER BY requested_at_epoch_millis DESC, id DESC LIMIT ?";

    private static final String COUNT =
            "SELECT COUNT(*) FROM build_release_rollback" + " WHERE tenant_id = ? AND batch_id = ?";

    private static final String PAGE = "SELECT " + COLUMNS
            + " FROM build_release_rollback WHERE tenant_id = ? AND batch_id = ?"
            + " ORDER BY requested_at_epoch_millis DESC, id DESC LIMIT ? OFFSET ?";

    /** The terminal write: only a running row may end, and ending it frees the claim. */
    private static final String FINISH = "UPDATE build_release_rollback SET status = ?, succeeded_count = ?,"
            + " failed_count = ?, failure_reason = ?, failure_detail = ?, finished_at_epoch_millis = ?,"
            + " running_batch_id = NULL"
            + " WHERE tenant_id = ? AND id = ? AND status = 'RUNNING'";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    /**
     * The writes run through the transaction template, so a caller that is already inside a transaction
     * (the use case that starts a rollback, or the one that ends it) has this row written inside its own
     * transaction rather than beside it.
     */
    public JdbcBuildReleaseRollbackStore(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = Objects.requireNonNull(transactions, "transactions");
    }

    @Override
    public boolean createRunning(BuildReleaseRollback rollback, List<UUID> targetIds) {
        if (rollback.status() != BuildReleaseRollbackStatus.RUNNING) {
            throw new IllegalArgumentException("a new rollback starts RUNNING, not " + rollback.status());
        }
        List<UUID> selected = targetIds == null ? List.of() : List.copyOf(targetIds);
        if (selected.isEmpty()
                || selected.size() != rollback.targetCount()
                || new LinkedHashSet<>(selected).size() != selected.size()) {
            throw new IllegalArgumentException("a rollback needs one distinct persisted id for every target");
        }
        try {
            Boolean created = transactions.execute(tx -> {
                jdbc.update(
                        INSERT,
                        rollback.tenant().toString(),
                        rollback.id().toString(),
                        rollback.batchId().toString(),
                        rollback.status().name(),
                        rollback.targetCount(),
                        rollback.succeededCount(),
                        rollback.failedCount(),
                        rollback.requestedBy(),
                        rollback.requestedAt().toEpochMilli(),
                        null,
                        rollback.failureReason(),
                        rollback.failureDetail(),
                        // The claim: the unique index over (tenant_id, running_batch_id) refuses a second
                        // rollback over one release. The terminal write clears it.
                        rollback.batchId().toString());
                for (UUID targetId : selected) {
                    jdbc.update(
                            INSERT_TARGET,
                            rollback.tenant().toString(),
                            rollback.id().toString(),
                            targetId.toString());
                }
                return Boolean.TRUE;
            });
            return Boolean.TRUE.equals(created);
        } catch (DataAccessException e) {
            if (ConstraintViolations.isBuildReleaseRollbackRunningViolation(e)) {
                return false;
            }
            throw e;
        }
    }

    @Override
    public List<UUID> targetIds(TenantId tenant, UUID rollbackId) {
        return jdbc.queryForList(SELECT_TARGETS, String.class, tenant.toString(), rollbackId.toString()).stream()
                .map(UUID::fromString)
                .toList();
    }

    @Override
    public Optional<BuildReleaseRollback> find(TenantId tenant, UUID rollbackId) {
        return jdbc.query(SELECT_ONE, MAPPER, tenant.toString(), rollbackId.toString()).stream()
                .findFirst();
    }

    @Override
    public List<BuildReleaseRollback> recentForBatch(TenantId tenant, UUID batchId, int limit) {
        return jdbc.query(RECENT, MAPPER, tenant.toString(), batchId.toString(), limit);
    }

    /**
     * One page of a release's rollback history, counted by the engine rather than sliced in memory.
     * The default on the port is the right answer for an adapter that owns no database; this one owns one,
     * and a history that silently stops at the fallback window would report a total that is not the total.
     */
    @Override
    public PageResult<BuildReleaseRollback> pageRecentForBatch(TenantId tenant, UUID batchId, PageRequest request) {
        Long total = jdbc.queryForObject(COUNT, Long.class, tenant.toString(), batchId.toString());
        List<BuildReleaseRollback> records =
                jdbc.query(PAGE, MAPPER, tenant.toString(), batchId.toString(), request.size(), request.offset());
        return PageResult.of(records, total == null ? 0 : total.intValue(), request);
    }

    @Override
    public boolean finish(
            TenantId tenant,
            UUID rollbackId,
            BuildReleaseRollbackStatus status,
            int succeededCount,
            int failedCount,
            String failureReason,
            String failureDetail,
            Instant finishedAt) {
        Integer updated = transactions.execute(tx -> jdbc.update(
                FINISH,
                status.name(),
                succeededCount,
                failedCount,
                failureReason,
                failureDetail,
                finishedAt.toEpochMilli(),
                tenant.toString(),
                rollbackId.toString()));
        return updated != null && updated == 1;
    }

    private static final RowMapper<BuildReleaseRollback> MAPPER = JdbcBuildReleaseRollbackStore::map;

    private static BuildReleaseRollback map(ResultSet row, int index) throws SQLException {
        return new BuildReleaseRollback(
                UUID.fromString(row.getString("id")),
                TenantId.parse(row.getString("tenant_id")),
                UUID.fromString(row.getString("batch_id")),
                BuildReleaseRollbackStatus.valueOf(row.getString("status")),
                row.getInt("target_count"),
                row.getInt("succeeded_count"),
                row.getInt("failed_count"),
                row.getString("requested_by"),
                Instant.ofEpochMilli(row.getLong("requested_at_epoch_millis")),
                instant(row, "finished_at_epoch_millis"),
                row.getString("failure_reason"),
                row.getString("failure_detail"));
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : Instant.ofEpochMilli(value);
    }
}

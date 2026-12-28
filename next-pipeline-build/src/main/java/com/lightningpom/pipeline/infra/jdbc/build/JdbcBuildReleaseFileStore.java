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
import com.lightningpom.core.build.BuildReleaseFileRollbackState;
import com.lightningpom.pipeline.core.build.BuildReleaseFile;
import com.lightningpom.pipeline.core.build.BuildReleaseFileAction;
import com.lightningpom.pipeline.core.build.BuildReleaseFileStore;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The captured files of a release: what it changed on each machine, and where the old content is kept.
 *
 * <p>Two facts live only here, and both are the engine's to answer rather than the use case's. The first is
 * "a release touches each path once": the unique index over
 * (tenant_id, batch_id, target_id, relative_path) refuses a second row for the same place, and the refusal
 * is translated here rather than handed to the caller as a driver message. The second is the
 * compare-and-set that moves a captured file out of the pending state, so a rollback that runs twice
 * cannot report its second pass as a second undo of the same file.
 */
public final class JdbcBuildReleaseFileStore implements BuildReleaseFileStore {

    private static final String COLUMNS =
            "tenant_id, id, batch_id, target_id, relative_path, file_action, old_sha256, old_size_bytes, backup_path,"
                    + " rollback_state, captured_at_epoch_millis, rolled_back_at_epoch_millis";

    private static final String INSERT =
            "INSERT INTO build_release_file (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    /**
     * Oldest first: the order the release wrote them in, which is the order a rollback undoes them in. The
     * capture time has millisecond resolution, so rows written inside the same millisecond are ordered by
     * their id - a stable order, though not the release's own sequence.
     */
    private static final String SELECT_BATCH = "SELECT " + COLUMNS
            + " FROM build_release_file WHERE tenant_id = ? AND batch_id = ?"
            + " ORDER BY captured_at_epoch_millis, id";

    private static final String SELECT_TARGET = "SELECT " + COLUMNS
            + " FROM build_release_file WHERE tenant_id = ? AND batch_id = ? AND target_id = ?"
            + " ORDER BY captured_at_epoch_millis, id";

    /**
     * Every captured file of one tenant, oldest first. The retention sweep reads this: a backup is kept
     * exactly as long as the release that took it is inside its own window, and the window belongs to the
     * release's configuration, so the sweep has to see the releases to ask each one how long its own
     * backups may live.
     */
    private static final String SELECT_TENANT =
            "SELECT " + COLUMNS + " FROM build_release_file WHERE tenant_id = ? ORDER BY captured_at_epoch_millis, id";

    /** The compare-and-set: a row that already left the pending state is not moved again. */
    private static final String MARK_ROLLBACK = "UPDATE build_release_file SET rollback_state = ?,"
            + " rolled_back_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND batch_id = ? AND target_id = ? AND relative_path = ?"
            + " AND rollback_state = 'PENDING'";

    private static final String DELETE_BATCH = "DELETE FROM build_release_file WHERE tenant_id = ? AND batch_id = ?";

    /**
     * The target rows name the rollback they belong to with {@code ON DELETE RESTRICT}, so they must go
     * first. Deleting the rollback row while a target still references it fails the whole clear, which is
     * the retention sweep's failure mode: one rolled-back release would keep its batch alive for ever and
     * make every later publish of that tenant report INTERNAL.
     */
    private static final String DELETE_ROLLBACK_TARGETS =
            "DELETE FROM build_release_rollback_target WHERE tenant_id = ? AND rollback_id IN"
                    + " (SELECT id FROM build_release_rollback WHERE tenant_id = ? AND batch_id = ?)";

    private static final String DELETE_ROLLBACKS =
            "DELETE FROM build_release_rollback WHERE tenant_id = ? AND batch_id = ?";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public JdbcBuildReleaseFileStore(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = Objects.requireNonNull(transactions, "transactions");
    }

    @Override
    public void capture(BuildReleaseFile file) {
        try {
            jdbc.update(
                    INSERT,
                    file.tenant().toString(),
                    file.id().toString(),
                    file.batchId().toString(),
                    file.targetId().toString(),
                    file.relativePath(),
                    file.action().name(),
                    file.oldSha256(),
                    file.oldSizeBytes(),
                    file.backupPath(),
                    file.rollbackState().name(),
                    file.capturedAt().toEpochMilli(),
                    file.rolledBackAt() == null ? null : file.rolledBackAt().toEpochMilli());
        } catch (DataAccessException e) {
            if (ConstraintViolations.isBuildReleaseFilePathViolation(e)) {
                // A release touches each path once, so a second row for the same place is a second fact
                // about the same file rather than a correction of the first. The index is what knows that;
                // the caller is told in the port's own words rather than in the driver's.
                throw new IllegalStateException(
                        "release " + file.batchId() + " already captured " + file.relativePath() + " on target "
                                + file.targetId(),
                        e);
            }
            throw e;
        }
    }

    @Override
    public List<BuildReleaseFile> forBatch(TenantId tenant, UUID batchId) {
        return jdbc.query(SELECT_BATCH, MAPPER, tenant.toString(), batchId.toString());
    }

    @Override
    public List<BuildReleaseFile> forTarget(TenantId tenant, UUID batchId, UUID targetId) {
        return jdbc.query(SELECT_TARGET, MAPPER, tenant.toString(), batchId.toString(), targetId.toString());
    }

    @Override
    public List<BuildReleaseFile> forTenant(TenantId tenant) {
        return jdbc.query(SELECT_TENANT, MAPPER, tenant.toString());
    }

    @Override
    public boolean markRollback(
            TenantId tenant,
            UUID batchId,
            UUID targetId,
            String relativePath,
            BuildReleaseFileRollbackState state,
            Instant at) {
        // A pending row carries no rolling-back time (the domain says so), so a write that leaves it
        // pending clears the stamp rather than contradicting the row it just wrote.
        Long stamped = state == BuildReleaseFileRollbackState.PENDING ? null : at.toEpochMilli();
        return jdbc.update(
                        MARK_ROLLBACK,
                        state.name(),
                        stamped,
                        tenant.toString(),
                        batchId.toString(),
                        targetId.toString(),
                        relativePath)
                == 1;
    }

    /**
     * {@inheritDoc}
     *
     * <p>The count this returns is the number of captured file rows taken back - the backups whose ground
     * is now free. The rollback rows of the same release go with them, because a rollback row that outlived
     * its release would claim an attempt over files nobody can name any more.
     *
     * <p>The instant is part of the port's signature; this implementation deletes rows and writes no
     * timestamp, so it has nothing to stamp it with.
     */
    @Override
    public int clear(TenantId tenant, UUID batchId, Instant now) {
        Integer removed = transactions.execute(status -> {
            int files = jdbc.update(DELETE_BATCH, tenant.toString(), batchId.toString());
            jdbc.update(DELETE_ROLLBACK_TARGETS, tenant.toString(), tenant.toString(), batchId.toString());
            jdbc.update(DELETE_ROLLBACKS, tenant.toString(), batchId.toString());
            return files;
        });
        return removed == null ? 0 : removed;
    }

    private static final RowMapper<BuildReleaseFile> MAPPER = JdbcBuildReleaseFileStore::map;

    private static BuildReleaseFile map(ResultSet row, int index) throws SQLException {
        return new BuildReleaseFile(
                UUID.fromString(row.getString("id")),
                TenantId.parse(row.getString("tenant_id")),
                UUID.fromString(row.getString("batch_id")),
                UUID.fromString(row.getString("target_id")),
                row.getString("relative_path"),
                BuildReleaseFileAction.valueOf(row.getString("file_action")),
                row.getString("old_sha256"),
                row.getLong("old_size_bytes"),
                row.getString("backup_path"),
                BuildReleaseFileRollbackState.valueOf(row.getString("rollback_state")),
                Instant.ofEpochMilli(row.getLong("captured_at_epoch_millis")),
                instant(row, "rolled_back_at_epoch_millis"));
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : Instant.ofEpochMilli(value);
    }
}

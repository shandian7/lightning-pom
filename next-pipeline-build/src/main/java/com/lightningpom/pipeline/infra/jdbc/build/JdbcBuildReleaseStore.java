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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The release rows. The batch owns the "one running release per run" claim through
 * {@code uq_build_release_running}; its target rows are written in the same transaction, so a batch cannot
 * exist without the machines it names.
 *
 * <p>The aggregate counts are updated only by {@link #finishBatch}; while the batch runs, the target rows are
 * the progress. The child's {@code running_run_id} column from V57 is left untouched and always NULL for new
 * rows - the claim moved to the batch in V58.
 */
public final class JdbcBuildReleaseStore implements BuildReleaseStore {

    private static final String BATCH_COLUMNS =
            "tenant_id, id, config_id, run_id, status, target_count, succeeded_count, failed_count,"
                    + " pre_script_id, post_script_id, requested_by, requested_at_epoch_millis,"
                    + " finished_at_epoch_millis, artifact_count, artifact_bytes, failure_reason, failure_detail";

    private static final String INSERT_BATCH = "INSERT INTO build_release_batch (" + BATCH_COLUMNS + ", running_run_id)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SELECT_BATCH =
            "SELECT " + BATCH_COLUMNS + " FROM build_release_batch WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_RUNNING =
            "SELECT " + BATCH_COLUMNS + " FROM build_release_batch WHERE tenant_id = ? AND running_run_id = ?";

    private static final String RECENT_RUN = "SELECT " + BATCH_COLUMNS
            + " FROM build_release_batch WHERE tenant_id = ? AND run_id = ?"
            + " ORDER BY requested_at_epoch_millis DESC, id DESC LIMIT ?";

    private static final String RECENT_CONFIG = "SELECT " + BATCH_COLUMNS
            + " FROM build_release_batch WHERE tenant_id = ? AND config_id = ?"
            + " ORDER BY requested_at_epoch_millis DESC, id DESC LIMIT ?";

    private static final String TARGET_COLUMNS =
            "tenant_id, id, batch_id, config_id, run_id, status, target_agent_id, root_id, target_path,"
                    + " replace_existing, pre_script_id, post_script_id, requested_by, requested_at_epoch_millis,"
                    + " started_at_epoch_millis, finished_at_epoch_millis, artifact_count, artifact_bytes,"
                    + " failure_reason, failure_detail";

    private static final String INSERT_TARGET = "INSERT INTO build_release (" + TARGET_COLUMNS + ", target_index)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SELECT_TARGETS = "SELECT " + TARGET_COLUMNS
            + " FROM build_release WHERE tenant_id = ? AND batch_id = ? ORDER BY target_index, id";

    private static final String SELECT_TARGET =
            "SELECT " + TARGET_COLUMNS + " FROM build_release WHERE tenant_id = ? AND id = ?";

    private static final String START_TARGET = "UPDATE build_release SET started_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND status = 'RUNNING'";

    private static final String FINISH_TARGET = "UPDATE build_release SET status = ?, artifact_count = ?,"
            + " artifact_bytes = ?, failure_reason = ?, failure_detail = ?, finished_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND status = 'RUNNING'";

    private static final String FINISH_BATCH = "UPDATE build_release_batch SET status = ?, succeeded_count = ?,"
            + " failed_count = ?, artifact_count = ?, artifact_bytes = ?, failure_reason = ?, failure_detail = ?,"
            + " finished_at_epoch_millis = ?, running_run_id = NULL"
            + " WHERE tenant_id = ? AND id = ? AND status = 'RUNNING'";

    private static final String REQUEST_CANCEL = "UPDATE build_release_batch SET cancel_requested = TRUE"
            + " WHERE tenant_id = ? AND id = ? AND status = 'RUNNING' AND cancel_requested = FALSE";

    private static final String CANCEL_REQUESTED =
            "SELECT cancel_requested FROM build_release_batch WHERE tenant_id = ? AND id = ?";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public JdbcBuildReleaseStore(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = Objects.requireNonNull(transactions, "transactions");
    }

    @Override
    public boolean createRunning(BuildReleaseBatch batch, List<BuildRelease> targets) {
        requireConsistentTargets(batch, targets);
        try {
            Boolean claimed = transactions.execute(status -> {
                insertBatch(batch);
                insertTargets(targets);
                return true;
            });
            return Boolean.TRUE.equals(claimed);
        } catch (DataAccessException e) {
            if (ConstraintViolations.isBuildReleaseRunningViolation(e)) {
                return false;
            }
            throw e;
        }
    }

    private static void requireConsistentTargets(BuildReleaseBatch batch, List<BuildRelease> targets) {
        if (batch.status() != BuildReleaseBatchStatus.RUNNING) {
            throw new IllegalArgumentException("a new release starts RUNNING, not " + batch.status());
        }
        if (targets == null || targets.size() != batch.targetCount()) {
            throw new IllegalArgumentException("release " + batch.id() + " says " + batch.targetCount()
                    + " targets but was handed " + (targets == null ? 0 : targets.size()));
        }
        for (BuildRelease target : targets) {
            if (!target.batchId().equals(batch.id())
                    || !target.tenant().equals(batch.tenant())
                    || !target.configId().equals(batch.configId())
                    || !target.runId().equals(batch.runId())) {
                throw new IllegalArgumentException("target " + target.id() + " does not belong to batch " + batch.id());
            }
        }
    }

    private void insertBatch(BuildReleaseBatch batch) {
        jdbc.update(
                INSERT_BATCH,
                batch.tenant().toString(),
                batch.id().toString(),
                batch.configId().toString(),
                batch.runId().toString(),
                batch.status().name(),
                batch.targetCount(),
                batch.succeededCount(),
                batch.failedCount(),
                uuid(batch.preScriptId()),
                uuid(batch.postScriptId()),
                batch.requestedBy(),
                batch.requestedAt().toEpochMilli(),
                null,
                0,
                0L,
                null,
                null,
                // The claim: the unique index over (tenant_id, running_run_id) refuses a second batch
                // for one run. A terminal write clears it.
                batch.runId().toString());
    }

    private void insertTargets(List<BuildRelease> targets) {
        int index = 0;
        for (BuildRelease target : targets) {
            jdbc.update(
                    INSERT_TARGET,
                    target.tenant().toString(),
                    target.id().toString(),
                    target.batchId().toString(),
                    target.configId().toString(),
                    target.runId().toString(),
                    target.status().name(),
                    target.targetAgentId().toString(),
                    target.rootId(),
                    target.targetPath(),
                    target.replaceExisting(),
                    uuid(target.preScriptId()),
                    uuid(target.postScriptId()),
                    target.requestedBy(),
                    target.requestedAt().toEpochMilli(),
                    target.startedAt() == null ? null : target.startedAt().toEpochMilli(),
                    target.finishedAt() == null ? null : target.finishedAt().toEpochMilli(),
                    target.artifactCount(),
                    target.artifactBytes(),
                    target.failureReason(),
                    target.failureDetail(),
                    index++);
        }
    }

    @Override
    public Optional<BuildReleaseBatch> findBatch(TenantId tenant, UUID batchId) {
        return jdbc.query(SELECT_BATCH, BATCH_MAPPER, tenant.toString(), batchId.toString()).stream()
                .findFirst();
    }

    @Override
    public Optional<BuildReleaseBatch> findRunningForRun(TenantId tenant, UUID runId) {
        return jdbc.query(SELECT_RUNNING, BATCH_MAPPER, tenant.toString(), runId.toString()).stream()
                .findFirst();
    }

    @Override
    public List<BuildReleaseBatch> recentForRun(TenantId tenant, UUID runId, int limit) {
        return jdbc.query(RECENT_RUN, BATCH_MAPPER, tenant.toString(), runId.toString(), limit);
    }

    @Override
    public List<BuildReleaseBatch> recentForConfig(TenantId tenant, UUID configId, int limit) {
        return jdbc.query(RECENT_CONFIG, BATCH_MAPPER, tenant.toString(), configId.toString(), limit);
    }

    @Override
    public PageResult<BuildReleaseBatch> pageRecentForRun(TenantId tenant, UUID runId, PageRequest request) {
        return pageRecent("run_id", tenant, runId, request);
    }

    @Override
    public PageResult<BuildReleaseBatch> pageRecentForConfig(TenantId tenant, UUID configId, PageRequest request) {
        return pageRecent("config_id", tenant, configId, request);
    }

    private PageResult<BuildReleaseBatch> pageRecent(String keyColumn, TenantId tenant, UUID key, PageRequest request) {
        String predicate = " FROM build_release_batch WHERE tenant_id = ? AND " + keyColumn + " = ?";
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        args.add(key.toString());
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*)" + predicate,
                "SELECT " + BATCH_COLUMNS + predicate
                        + " ORDER BY requested_at_epoch_millis DESC, id DESC LIMIT ? OFFSET ?",
                BATCH_MAPPER,
                request,
                args);
    }

    @Override
    public boolean requestCancel(TenantId tenant, UUID batchId, Instant requestedAt) {
        return jdbc.update(REQUEST_CANCEL, tenant.toString(), batchId.toString()) == 1;
    }

    @Override
    public boolean cancelRequested(TenantId tenant, UUID batchId) {
        Integer flagged =
                jdbc.query(CANCEL_REQUESTED, rs -> rs.next() ? rs.getInt(1) : 0, tenant.toString(), batchId.toString());
        return flagged != null && flagged != 0;
    }

    @Override
    public List<BuildRelease> targets(TenantId tenant, UUID batchId) {
        return jdbc.query(SELECT_TARGETS, TARGET_MAPPER, tenant.toString(), batchId.toString());
    }

    @Override
    public Optional<BuildRelease> findTarget(TenantId tenant, UUID targetId) {
        return jdbc.query(SELECT_TARGET, TARGET_MAPPER, tenant.toString(), targetId.toString()).stream()
                .findFirst();
    }

    @Override
    public boolean startTarget(TenantId tenant, UUID targetId, Instant startedAt) {
        return jdbc.update(START_TARGET, startedAt.toEpochMilli(), tenant.toString(), targetId.toString()) == 1;
    }

    @Override
    public boolean finishTarget(
            TenantId tenant,
            UUID targetId,
            BuildReleaseStatus status,
            int artifactCount,
            long artifactBytes,
            String failureReason,
            String failureDetail,
            Instant finishedAt) {
        return jdbc.update(
                        FINISH_TARGET,
                        status.name(),
                        artifactCount,
                        artifactBytes,
                        failureReason,
                        failureDetail,
                        finishedAt.toEpochMilli(),
                        tenant.toString(),
                        targetId.toString())
                == 1;
    }

    @Override
    public boolean finishBatch(
            TenantId tenant,
            UUID batchId,
            BuildReleaseBatchStatus status,
            int succeededCount,
            int failedCount,
            int artifactCount,
            long artifactBytes,
            String failureReason,
            String failureDetail,
            Instant finishedAt) {
        return jdbc.update(
                        FINISH_BATCH,
                        status.name(),
                        succeededCount,
                        failedCount,
                        artifactCount,
                        artifactBytes,
                        failureReason,
                        failureDetail,
                        finishedAt.toEpochMilli(),
                        tenant.toString(),
                        batchId.toString())
                == 1;
    }

    private static String uuid(UUID value) {
        return value == null ? null : value.toString();
    }

    private static final RowMapper<BuildReleaseBatch> BATCH_MAPPER = JdbcBuildReleaseStore::mapBatch;

    private static BuildReleaseBatch mapBatch(ResultSet row, int index) throws SQLException {
        return new BuildReleaseBatch(
                UUID.fromString(row.getString("id")),
                TenantId.parse(row.getString("tenant_id")),
                UUID.fromString(row.getString("config_id")),
                UUID.fromString(row.getString("run_id")),
                BuildReleaseBatchStatus.valueOf(row.getString("status")),
                row.getInt("target_count"),
                row.getInt("succeeded_count"),
                row.getInt("failed_count"),
                uuid(row, "pre_script_id"),
                uuid(row, "post_script_id"),
                row.getString("requested_by"),
                Instant.ofEpochMilli(row.getLong("requested_at_epoch_millis")),
                instant(row, "finished_at_epoch_millis"),
                row.getInt("artifact_count"),
                row.getLong("artifact_bytes"),
                row.getString("failure_reason"),
                row.getString("failure_detail"));
    }

    private static final RowMapper<BuildRelease> TARGET_MAPPER = JdbcBuildReleaseStore::mapTarget;

    private static BuildRelease mapTarget(ResultSet row, int index) throws SQLException {
        return new BuildRelease(
                UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("batch_id")),
                TenantId.parse(row.getString("tenant_id")),
                UUID.fromString(row.getString("config_id")),
                UUID.fromString(row.getString("run_id")),
                BuildReleaseStatus.valueOf(row.getString("status")),
                AgentId.parse(row.getString("target_agent_id")),
                row.getString("root_id"),
                row.getString("target_path"),
                row.getBoolean("replace_existing"),
                uuid(row, "pre_script_id"),
                uuid(row, "post_script_id"),
                row.getString("requested_by"),
                Instant.ofEpochMilli(row.getLong("requested_at_epoch_millis")),
                instant(row, "started_at_epoch_millis"),
                instant(row, "finished_at_epoch_millis"),
                row.getInt("artifact_count"),
                row.getLong("artifact_bytes"),
                row.getString("failure_reason"),
                row.getString("failure_detail"));
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : Instant.ofEpochMilli(value);
    }

    private static UUID uuid(ResultSet row, String column) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : UUID.fromString(value);
    }
}

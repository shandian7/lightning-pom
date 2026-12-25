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
package com.lightningpom.platform.infra.jdbc.build;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import com.lightningpom.protocol.StageExitResult;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The run rows. Two facts live only here: the per-configuration build number and the state machine's
 * compare-and-set - both are the engine's to answer, not the use case's.
 */
public class JdbcBuildRunStore implements BuildRunStore {

    private static final String COLUMNS =
            "tenant_id, id, config_id, build_no, status, runner_id, requested_by, requested_at_epoch_millis,"
                    + " started_at_epoch_millis, finished_at_epoch_millis, exit_code, failure_reason, log_truncated,"
                    + " commit_sha, source_revision, cancel_requested_at_epoch_millis,"
                    + " cancel_deadline_at_epoch_millis, cancel_ack_token, cancel_ack_at_epoch_millis, cancel_ack_result";

    private static final String INSERT = "INSERT INTO build_run (" + COLUMNS + ")"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SELECT_ONE = "SELECT " + COLUMNS + " FROM build_run WHERE tenant_id = ? AND id = ?";

    /** Newest first: {@code build_no} is the per-configuration counter, so it is the history's own order. */
    private static final String RECENT = "SELECT " + COLUMNS
            + " FROM build_run WHERE tenant_id = ? AND config_id = ? ORDER BY build_no DESC LIMIT ?";

    private static final String NEXT_NUMBER =
            "SELECT COALESCE(MAX(build_no), 0) + 1 FROM build_run WHERE tenant_id = ? AND config_id = ?";

    /**
     * The commit the last successful run built. Failed and cancelled runs are skipped on purpose: a commit
     * that never produced an artifact must be retried by the next automatic start, not treated as done.
     */
    private static final String LAST_SUCCEEDED_COMMIT =
            "SELECT commit_sha FROM build_run WHERE tenant_id = ? AND config_id = ? AND status = 'SUCCEEDED'"
                    + " AND commit_sha IS NOT NULL ORDER BY build_no DESC LIMIT 1";

    private static final String LAST_SUCCEEDED_REVISION =
            "SELECT source_revision FROM build_run WHERE tenant_id = ? AND config_id = ? AND status = 'SUCCEEDED'"
                    + " AND source_revision IS NOT NULL ORDER BY build_no DESC LIMIT 1";

    private static final String MARK_RUNNING = "UPDATE build_run SET status = 'RUNNING', started_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND status = 'QUEUED'";

    private static final String REQUEST_CANCEL =
            "UPDATE build_run SET cancel_requested_at_epoch_millis = ?, cancel_deadline_at_epoch_millis = ?,"
                    + " cancel_ack_token = ? WHERE tenant_id = ? AND id = ? AND status IN ('QUEUED', 'RUNNING')"
                    + " AND cancel_requested_at_epoch_millis IS NULL";

    private static final String ACKNOWLEDGE_CANCEL =
            "UPDATE build_run SET cancel_ack_at_epoch_millis = ?, cancel_ack_result = ?,"
                    + " status = CASE WHEN ? = 1 THEN 'CANCELLED' ELSE 'FAILED' END,"
                    + " failure_reason = CASE WHEN ? = 1 THEN NULL ELSE ? END,"
                    + " finished_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND cancel_ack_token = ?"
                    + " AND status IN ('QUEUED', 'RUNNING') AND cancel_ack_at_epoch_millis IS NULL";

    private static final String CANCELLATIONS_DUE =
            "SELECT " + COLUMNS + " FROM build_run WHERE status IN ('QUEUED', 'RUNNING')"
                    + " AND cancel_requested_at_epoch_millis IS NOT NULL AND cancel_ack_at_epoch_millis IS NULL"
                    + " AND cancel_deadline_at_epoch_millis <= ? ORDER BY cancel_deadline_at_epoch_millis LIMIT 100";

    private static final String FINISH =
            "UPDATE build_run SET status = ?, exit_code = ?, failure_reason = ?, commit_sha = ?,"
                    + " source_revision = ?, log_truncated = ?, finished_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status IN ('QUEUED', 'RUNNING')";

    /** Three attempts: a collision under concurrency is a retry, a fourth is a broken index. */
    private static final int NUMBER_ATTEMPTS = 3;

    private final JdbcTemplate jdbc;

    public JdbcBuildRunStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public BuildRun createQueued(
            TenantId tenant, UUID id, UUID configId, AgentId runnerId, String requestedBy, Instant requestedAt) {
        for (int attempt = 1; attempt <= NUMBER_ATTEMPTS; attempt++) {
            Long buildNo = jdbc.queryForObject(NEXT_NUMBER, Long.class, tenant.toString(), configId.toString());
            if (buildNo == null) {
                throw new IllegalStateException("the build number query answered nothing");
            }
            try {
                jdbc.update(
                        INSERT,
                        tenant.toString(),
                        id.toString(),
                        configId.toString(),
                        buildNo,
                        BuildRunStatus.QUEUED.name(),
                        runnerId.toString(),
                        requestedBy,
                        requestedAt.toEpochMilli(),
                        null,
                        null,
                        null,
                        null,
                        false,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null);
                return new BuildRun(
                        id,
                        tenant,
                        configId,
                        buildNo,
                        BuildRunStatus.QUEUED,
                        runnerId,
                        requestedBy,
                        requestedAt,
                        null,
                        null,
                        null,
                        null,
                        false,
                        null);
            } catch (DataAccessException e) {
                if (ConstraintViolations.isBuildRunReferenceViolation(e)) {
                    // The configuration was deleted between the use case's read and this insert; the answer is
                    // the same 404 that read would have given.
                    throw new BuildConfigNotFoundException("no build configuration " + configId + " in this tenant");
                }
                if (ConstraintViolations.isUniqueViolation(e) && attempt < NUMBER_ATTEMPTS) {
                    continue;
                }
                throw e;
            }
        }
        throw new IllegalStateException("could not allocate a build number for " + configId + " after "
                + NUMBER_ATTEMPTS + " attempts; the unique index is doing its job, the caller should retry");
    }

    @Override
    public Optional<BuildRun> find(TenantId tenant, UUID id) {
        return jdbc.query(SELECT_ONE, MAPPER, tenant.toString(), id.toString()).stream()
                .findFirst();
    }

    @Override
    public List<BuildRun> recent(TenantId tenant, UUID configId, int limit) {
        return jdbc.query(RECENT, MAPPER, tenant.toString(), configId.toString(), limit);
    }

    @Override
    public PageResult<BuildRun> pageRecent(TenantId tenant, UUID configId, PageRequest request) {
        String predicate = " FROM build_run WHERE tenant_id = ? AND config_id = ?";
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        args.add(configId.toString());
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*)" + predicate,
                "SELECT " + COLUMNS + predicate + " ORDER BY build_no DESC LIMIT ? OFFSET ?",
                MAPPER,
                request,
                args);
    }

    @Override
    public boolean requestCancel(TenantId tenant, UUID id, String ackToken, Instant deadline, Instant requestedAt) {
        return jdbc.update(
                        REQUEST_CANCEL,
                        requestedAt.toEpochMilli(),
                        deadline.toEpochMilli(),
                        ackToken,
                        tenant.toString(),
                        id.toString())
                == 1;
    }

    @Override
    public boolean acknowledgeCancel(
            TenantId tenant, UUID id, String ackToken, StageExitResult result, boolean descendantsExited, Instant at) {
        boolean clean =
                descendantsExited && (result == StageExitResult.EXITED || result == StageExitResult.ALREADY_EXITED);
        String failureReason = clean
                ? null
                : !descendantsExited || result == StageExitResult.TIMEOUT
                        ? BuildRun.CANCEL_TIMEOUT
                        : BuildRun.RUNNER_LOST;
        return jdbc.update(
                        ACKNOWLEDGE_CANCEL,
                        at.toEpochMilli(),
                        result.name(),
                        clean,
                        clean,
                        failureReason,
                        at.toEpochMilli(),
                        tenant.toString(),
                        id.toString(),
                        ackToken)
                == 1;
    }

    @Override
    public List<BuildRun> cancellationsDue(Instant now) {
        return jdbc.query(CANCELLATIONS_DUE, MAPPER, now.toEpochMilli());
    }

    @Override
    public Optional<String> findLastSucceededCommit(TenantId tenant, UUID configId) {
        return jdbc
                .query(LAST_SUCCEEDED_COMMIT, (row, index) -> row.getString(1), tenant.toString(), configId.toString())
                .stream()
                .findFirst();
    }

    @Override
    public boolean markRunning(TenantId tenant, UUID id, Instant startedAt) {
        return jdbc.update(MARK_RUNNING, startedAt.toEpochMilli(), tenant.toString(), id.toString()) == 1;
    }

    @Override
    public Optional<String> findLastSucceededRevision(TenantId tenant, UUID configId) {
        return jdbc
                .query(
                        LAST_SUCCEEDED_REVISION,
                        (row, index) -> row.getString(1),
                        tenant.toString(),
                        configId.toString())
                .stream()
                .findFirst();
    }

    @Override
    public boolean finish(
            TenantId tenant,
            UUID id,
            BuildRunStatus status,
            Integer exitCode,
            String failureReason,
            String commitSha,
            String sourceRevision,
            boolean logTruncated,
            Instant finishedAt) {
        return jdbc.update(
                        FINISH,
                        status.name(),
                        exitCode,
                        failureReason,
                        commitSha,
                        sourceRevision,
                        logTruncated,
                        finishedAt.toEpochMilli(),
                        tenant.toString(),
                        id.toString())
                == 1;
    }

    private static final RowMapper<BuildRun> MAPPER = JdbcBuildRunStore::map;

    private static BuildRun map(ResultSet row, int index) throws SQLException {
        return new BuildRun(
                UUID.fromString(row.getString("id")),
                TenantId.parse(row.getString("tenant_id")),
                UUID.fromString(row.getString("config_id")),
                row.getLong("build_no"),
                BuildRunStatus.valueOf(row.getString("status")),
                AgentId.parse(row.getString("runner_id")),
                row.getString("requested_by"),
                Instant.ofEpochMilli(row.getLong("requested_at_epoch_millis")),
                instant(row, "started_at_epoch_millis"),
                instant(row, "finished_at_epoch_millis"),
                integer(row, "exit_code"),
                row.getString("failure_reason"),
                row.getBoolean("log_truncated"),
                row.getString("commit_sha"),
                row.getString("source_revision"),
                instant(row, "cancel_requested_at_epoch_millis"),
                instant(row, "cancel_deadline_at_epoch_millis"),
                row.getString("cancel_ack_token"),
                instant(row, "cancel_ack_at_epoch_millis"),
                row.getString("cancel_ack_result"));
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : Instant.ofEpochMilli(value);
    }

    private static Integer integer(ResultSet row, String column) throws SQLException {
        int value = row.getInt(column);
        return row.wasNull() ? null : value;
    }
}

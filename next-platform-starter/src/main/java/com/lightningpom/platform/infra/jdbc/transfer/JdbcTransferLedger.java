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
package com.lightningpom.platform.infra.jdbc.transfer;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import com.lightningpom.platform.infra.jdbc.ScopeSql;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileDirection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The cluster delivery's ledger: the same rows every instance can see, and the same answers as the memory
 * adapter — which is what the conformance suite is for.
 *
 * <p>Visible is not the same as resumable. The session belongs to whichever instance holds the socket, so a
 * second instance can read this row, list it, and report that it is running somewhere else; it cannot pick
 * the transfer up, and nothing here pretends it can.
 *
 * <p>The insert-then-update pair is not laziness. An upsert would be the third place in this codebase where
 * the two databases need different SQL, and {@code openedAt} has to survive a resume — so the duplicate is
 * caught and turned into the update, which reads the same on both engines.
 */
public class JdbcTransferLedger implements TransferLedger {

    private static final String COLUMNS =
            "transfer_id, tenant_id, agent_id, direction, path_digest, size_bytes, sha256, state,"
                    + " bytes_transferred, detail, opened_at_epoch_millis, updated_at_epoch_millis,"
                    + " progress_at_epoch_millis";

    private static final String INSERT =
            "INSERT INTO file_transfer (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    // Reopening names the tenant in the WHERE like every other row-level write here. `transfer_id` is the
    // primary key on its own, so an id that another tenant already holds is a collision, not a resume: without
    // this condition the statement would retarget that tenant's row - same numbers, different owner - and the
    // caller would never hear about it.
    private static final String UPDATE_OPEN =
            "UPDATE file_transfer SET state = ?, size_bytes = ?, sha256 = ?, bytes_transferred = ?, detail = ?,"
                    + " updated_at_epoch_millis = ?, progress_at_epoch_millis = ? WHERE transfer_id = ?"
                    + " AND tenant_id = ?";

    /**
     * The one write that moves the progress stamp, and the only one allowed to. It carries
     * {@code updated_at} with it because bytes arriving is also a touch — a transfer that has been moving for
     * three hours is not a stale row waiting to be collected — and it refuses anything that is not in flight,
     * in the {@code WHERE} rather than in a read before it, for the same reason the suspend and revoke guards
     * do: a late report has to be impossible, not merely unlikely.
     */
    private static final String UPDATE_PROGRESS =
            "UPDATE file_transfer SET bytes_transferred = ?, updated_at_epoch_millis = ?,"
                    + " progress_at_epoch_millis = ? WHERE tenant_id = ? AND transfer_id = ?"
                    + " AND state = 'IN_FLIGHT'";

    private static final String UPDATE_FINISHED =
            "UPDATE file_transfer SET state = ?, bytes_transferred = ?, detail = ?, cancel_requested = '',"
                    + " updated_at_epoch_millis = ?"
                    + " WHERE transfer_id = ? AND tenant_id = ? AND state = 'IN_FLIGHT'";

    /**
     * The same close, this time carrying the numbers the receiver measured. Two statements rather than one with
     * {@code COALESCE(?…)} and a bound null: the choice is a real branch — "nothing new was learned" is not the
     * same claim as "the size is zero" — and it should read that way instead of depending on how each driver
     * reports an untyped null.
     */
    private static final String UPDATE_FINISHED_WITH_NUMBERS =
            "UPDATE file_transfer SET state = ?, size_bytes = ?, sha256 = ?, bytes_transferred = ?, detail = ?,"
                    + " cancel_requested = '', updated_at_epoch_millis = ?"
                    + " WHERE transfer_id = ? AND tenant_id = ? AND state = 'IN_FLIGHT'";

    private static final String SELECT_BY_ID = "SELECT " + COLUMNS + " FROM file_transfer WHERE transfer_id = ?";

    private static final String SELECT_ONE =
            "SELECT " + COLUMNS + " FROM file_transfer WHERE tenant_id = ? AND transfer_id = ?";

    /**
     * Only an in-flight row can be told to stop: a terminal row is a record of what already happened, and
     * writing an instruction onto it would be the second place in this table where "finished" and "asked to be
     * finished" mean the same thing.
     */
    private static final String REQUEST_CANCEL =
            "UPDATE file_transfer SET cancel_requested = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND transfer_id = ? AND state = 'IN_FLIGHT'";

    private static final String SELECT_CANCEL_REQUEST =
            "SELECT cancel_requested FROM file_transfer WHERE tenant_id = ? AND transfer_id = ?"
                    + " AND state = 'IN_FLIGHT'";

    private static final String SELECT_RECENT =
            "SELECT " + COLUMNS + " FROM file_transfer WHERE tenant_id = ? AND agent_id = ?"
                    + " ORDER BY opened_at_epoch_millis DESC, transfer_id DESC LIMIT ?";

    /**
     * The fleet window: every named agent's newest rows, each agent capped on its own by a window function,
     * plus the cancel instruction that a fleet report asks for every visible row. The cap is applied by the
     * engine rather than by fetching a machine's whole history and trimming it in Java, which is what makes
     * this one statement instead of one per machine. The instruction is a column of the same row, so a row and
     * its instruction cannot be read at two moments that disagree; both engines this project pins (MySQL 26,
     * SQLite 3.25+) have window functions, so the statement needs no per-engine fork. The tenant condition is
     * in the inner predicate, where the rows are chosen.
     */
    private static final String SELECT_RECENT_FOR_AGENTS =
            "SELECT ranked.*, CASE WHEN ranked.state = 'IN_FLIGHT' AND ranked.cancel_requested <> ''"
                    + " THEN 1 ELSE 0 END AS cancel_pending FROM ("
                    + "SELECT " + COLUMNS + ", cancel_requested, ROW_NUMBER() OVER (PARTITION BY agent_id"
                    + " ORDER BY opened_at_epoch_millis DESC, transfer_id DESC) AS window_rank"
                    + " FROM file_transfer WHERE tenant_id = ? AND agent_id IN (?agents?)) ranked"
                    + " WHERE ranked.window_rank <= ?"
                    + " ORDER BY ranked.agent_id, ranked.opened_at_epoch_millis DESC, ranked.transfer_id DESC";

    private static final String COLLECT = "DELETE FROM file_transfer WHERE updated_at_epoch_millis < ?";

    private static final RowMapper<Transfer> MAPPER = JdbcTransferLedger::map;

    private final JdbcTemplate jdbc;

    public JdbcTransferLedger(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void opened(Transfer transfer) {
        try {
            jdbc.update(
                    INSERT,
                    transfer.transferId(),
                    transfer.tenant().toString(),
                    transfer.agent().toString(),
                    transfer.direction().name(),
                    transfer.pathDigest(),
                    transfer.sizeBytes(),
                    transfer.sha256(),
                    transfer.state().name(),
                    transfer.bytesTransferred(),
                    TransferLedger.clipToRow(transfer.detail()),
                    transfer.openedAt().toEpochMilli(),
                    transfer.updatedAt().toEpochMilli(),
                    transfer.progressAt().toEpochMilli());
        } catch (DataAccessException existing) {
            if (!ConstraintViolations.isUniqueViolation(existing)) {
                throw existing;
            }
            int rewritten = jdbc.update(
                    UPDATE_OPEN,
                    transfer.state().name(),
                    transfer.sizeBytes(),
                    transfer.sha256(),
                    transfer.bytesTransferred(),
                    TransferLedger.clipToRow(transfer.detail()),
                    transfer.updatedAt().toEpochMilli(),
                    transfer.progressAt().toEpochMilli(),
                    transfer.transferId(),
                    transfer.tenant().toString());
            if (rewritten == 0) {
                // The key that collided is held by a different tenant. Returning quietly would leave the caller
                // holding a chain event that says a transfer started, over a row that does not describe it -
                // so this refuses instead, and the unit of work rolls the event back with it.
                throw new FileTransferRejectedException(
                        ErrorCode.CONFLICT, "transfer " + transfer.transferId() + " already belongs to another tenant");
            }
        }
    }

    @Override
    public boolean finished(
            TenantId tenant,
            String transferId,
            State state,
            long bytesTransferred,
            Verified verified,
            String detail,
            Instant at) {
        if (verified == null) {
            return jdbc.update(
                            UPDATE_FINISHED,
                            state.name(),
                            bytesTransferred,
                            TransferLedger.clipToRow(detail),
                            at.toEpochMilli(),
                            transferId,
                            tenant.toString())
                    > 0;
        }
        return jdbc.update(
                        UPDATE_FINISHED_WITH_NUMBERS,
                        state.name(),
                        verified.sizeBytes(),
                        verified.sha256(),
                        bytesTransferred,
                        TransferLedger.clipToRow(detail),
                        at.toEpochMilli(),
                        transferId,
                        tenant.toString())
                > 0;
    }

    @Override
    public Optional<Transfer> find(TenantId tenant, String transferId) {
        return jdbc.query(SELECT_ONE, MAPPER, tenant.toString(), transferId).stream()
                .findFirst();
    }

    @Override
    public Optional<Transfer> findById(String transferId) {
        return jdbc.query(SELECT_BY_ID, MAPPER, transferId).stream().findFirst();
    }

    @Override
    public boolean requestCancel(TenantId tenant, String transferId, String reason, Instant at) {
        return jdbc.update(
                        REQUEST_CANCEL,
                        TransferLedger.clipToRow(reason),
                        at.toEpochMilli(),
                        tenant.toString(),
                        transferId)
                > 0;
    }

    @Override
    public Optional<String> cancelRequested(TenantId tenant, String transferId) {
        // queryForList rather than queryForObject: "no row" and "a row with no instruction on it" are the same
        // answer here, and neither is allowed to become an exception on a driver's hot path.
        return jdbc.queryForList(SELECT_CANCEL_REQUEST, String.class, tenant.toString(), transferId).stream()
                .filter(reason -> !reason.isEmpty())
                .findFirst();
    }

    @Override
    public boolean progress(TenantId tenant, String transferId, long bytesTransferred, Instant at) {
        return jdbc.update(
                        UPDATE_PROGRESS,
                        bytesTransferred,
                        at.toEpochMilli(),
                        at.toEpochMilli(),
                        tenant.toString(),
                        transferId)
                > 0;
    }

    @Override
    public List<Transfer> recent(TenantId tenant, AgentId agent, int limit) {
        return jdbc.query(SELECT_RECENT, MAPPER, tenant.toString(), agent.toString(), limit);
    }

    @Override
    public PageResult<Transfer> pageRecent(
            TenantId tenant, AgentId agent, ResolvedScope scope, String callerId, PageRequest request) {
        ScopeSql scoped = ScopeSql.of(scope, callerId, "transfer_id", null);
        String predicate = " FROM file_transfer WHERE tenant_id = ? AND agent_id = ? AND " + scoped.sql();
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        args.add(agent.toString());
        args.addAll(scoped.args());
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*)" + predicate,
                "SELECT " + COLUMNS + predicate
                        + " ORDER BY opened_at_epoch_millis DESC, transfer_id DESC LIMIT ? OFFSET ?",
                MAPPER,
                request,
                args);
    }

    /**
     * The fleet read in one statement, with the per-agent cap and the cancel instruction read together. A
     * window with no rows gets an empty answer here rather than a missing entry: a caller counting the windows
     * is counting machines, and a machine that has moved nothing is still a machine.
     */
    @Override
    public List<AgentWindow> recentForAgents(TenantId tenant, List<AgentId> agents, int perAgentLimit) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(agents, "agents");
        if (perAgentLimit < 1) {
            throw new IllegalArgumentException("perAgentLimit must be positive, got " + perAgentLimit);
        }
        if (agents.isEmpty()) {
            return List.of();
        }
        List<Object> args = new ArrayList<>(agents.size() + 2);
        args.add(tenant.toString());
        for (AgentId agent : agents) {
            args.add(agent.toString());
        }
        args.add(perAgentLimit);
        Map<String, List<RecentTransfer>> byAgent = new LinkedHashMap<>();
        jdbc.query(
                agentsJoin(SELECT_RECENT_FOR_AGENTS, agents.size()),
                (ResultSet row, int number) -> {
                    RecentTransfer transfer = mapRecent(row, number);
                    byAgent.computeIfAbsent(row.getString("agent_id"), key -> new ArrayList<>())
                            .add(transfer);
                    return null;
                },
                args.toArray());
        List<AgentWindow> windows = new ArrayList<>(agents.size());
        for (AgentId agent : agents) {
            windows.add(new AgentWindow(agent, byAgent.getOrDefault(agent.toString(), List.of())));
        }
        return List.copyOf(windows);
    }

    @Override
    public int collect(Instant now, Duration keep) {
        return jdbc.update(COLLECT, now.minus(keep).toEpochMilli());
    }

    /** Fills the {@code ?agents?} placeholder list, which is as long as the fleet the caller named. */
    private static String agentsJoin(String template, int agentCount) {
        return template.replace("?agents?", String.join(", ", Collections.nCopies(agentCount, "?")));
    }

    private static RecentTransfer mapRecent(ResultSet row, int number) throws SQLException {
        return new RecentTransfer(map(row, number), row.getInt("cancel_pending") == 1);
    }

    private static Transfer map(ResultSet row, int number) throws SQLException {
        return new Transfer(
                row.getString("transfer_id"),
                TenantId.parse(row.getString("tenant_id")),
                AgentId.parse(row.getString("agent_id")),
                FileDirection.valueOf(row.getString("direction")),
                row.getString("path_digest"),
                row.getLong("size_bytes"),
                row.getString("sha256"),
                State.valueOf(row.getString("state")),
                row.getLong("bytes_transferred"),
                row.getString("detail"),
                Instant.ofEpochMilli(row.getLong("opened_at_epoch_millis")),
                Instant.ofEpochMilli(row.getLong("updated_at_epoch_millis")),
                Instant.ofEpochMilli(row.getLong("progress_at_epoch_millis")));
    }
}

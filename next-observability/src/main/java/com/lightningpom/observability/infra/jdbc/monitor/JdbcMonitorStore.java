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
package com.lightningpom.observability.infra.jdbc.monitor;

import com.lightningpom.core.TenantId;
import com.lightningpom.observability.core.monitor.MonitorCheck;
import com.lightningpom.observability.core.monitor.MonitorItem;
import com.lightningpom.observability.core.monitor.MonitorKind;
import com.lightningpom.observability.core.monitor.MonitorNotification;
import com.lightningpom.observability.core.monitor.MonitorStatus;
import com.lightningpom.observability.core.monitor.MonitorStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** JDBC implementation of {@link MonitorStore}; SQL is shared by the three dialects as written. */
public final class JdbcMonitorStore implements MonitorStore {

    private static final String COLUMNS = "tenant_id, id, name, kind, target, metric, threshold, interval_minutes,"
            + " enabled, status, last_checked_at_epoch_millis, last_detail, last_notified_at_epoch_millis,"
            + " next_check_at_epoch_millis, repeat_minutes, created_by, created_at_epoch_millis, updated_by,"
            + " updated_at_epoch_millis";

    private static final String SELECT_BY_TENANT = "SELECT " + COLUMNS + " FROM monitor_item WHERE tenant_id = ?"
            + " ORDER BY created_at_epoch_millis DESC, id";

    private static final String SELECT_ONE = "SELECT " + COLUMNS + " FROM monitor_item WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_NAME =
            "SELECT COUNT(*) FROM monitor_item WHERE tenant_id = ? AND name = ?" + " AND id <> ?";

    private static final String INSERT = "INSERT INTO monitor_item (" + COLUMNS
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String UPDATE = "UPDATE monitor_item SET name = ?, kind = ?, target = ?, metric = ?,"
            + " threshold = ?, interval_minutes = ?, enabled = ?, next_check_at_epoch_millis = ?, repeat_minutes = ?,"
            + " updated_by = ?, updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?";

    private static final String DELETE = "DELETE FROM monitor_item WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_CHANNELS = "SELECT item_id, channel_id FROM monitor_item_channel"
            + " WHERE tenant_id = ? ORDER BY item_id, channel_id";

    private static final String DELETE_CHANNELS =
            "DELETE FROM monitor_item_channel WHERE tenant_id = ? AND item_id = ?";

    private static final String INSERT_CHANNEL =
            "INSERT INTO monitor_item_channel (tenant_id, item_id, channel_id) VALUES (?, ?, ?)";

    private static final String SELECT_TENANTS_DUE =
            "SELECT DISTINCT tenant_id FROM monitor_item WHERE enabled = TRUE AND next_check_at_epoch_millis <= ?";

    private static final String SELECT_DUE = "SELECT " + COLUMNS + " FROM monitor_item WHERE tenant_id = ?"
            + " AND enabled = TRUE AND next_check_at_epoch_millis <= ? ORDER BY next_check_at_epoch_millis LIMIT ?";

    private static final String CLAIM = "UPDATE monitor_item SET next_check_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND enabled = TRUE AND next_check_at_epoch_millis = ?";

    private static final String INSERT_CHECK = "INSERT INTO monitor_check (tenant_id, id, item_id,"
            + " checked_at_epoch_millis, status, value, message, duration_millis) VALUES (?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String UPDATE_STATE = "UPDATE monitor_item SET status = ?, last_checked_at_epoch_millis = ?,"
            + " last_detail = ?, last_notified_at_epoch_millis = ?, next_check_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_CHECKS = "SELECT tenant_id, id, item_id, checked_at_epoch_millis, status, value,"
            + " message, duration_millis FROM monitor_check WHERE tenant_id = ? AND item_id = ?"
            + " AND checked_at_epoch_millis >= ? AND checked_at_epoch_millis <= ?"
            + " ORDER BY checked_at_epoch_millis DESC, id LIMIT ?";

    private static final String PRUNE_CHECKS = "DELETE FROM monitor_check WHERE checked_at_epoch_millis < ?";

    private static final String INSERT_NOTIFICATION = "INSERT INTO monitor_notification (tenant_id, id, item_id,"
            + " channel_id, kind, status, attempts, last_error, created_at_epoch_millis, sent_at_epoch_millis)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SELECT_PENDING = "SELECT tenant_id, id, item_id, channel_id, kind, status, attempts,"
            + " last_error, created_at_epoch_millis, sent_at_epoch_millis FROM monitor_notification"
            + " WHERE status = 'PENDING' ORDER BY created_at_epoch_millis LIMIT ?";

    private static final String SELECT_NOTIFICATIONS = "SELECT tenant_id, id, item_id, channel_id, kind, status,"
            + " attempts, last_error, created_at_epoch_millis, sent_at_epoch_millis FROM monitor_notification"
            + " WHERE tenant_id = ? AND item_id = ? ORDER BY created_at_epoch_millis DESC LIMIT ?";

    private static final String SETTLE_NOTIFICATION = "UPDATE monitor_notification SET status = ?, attempts = ?,"
            + " last_error = ?, sent_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?";

    private final JdbcTemplate jdbc;

    public JdbcMonitorStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<MonitorItem> list(TenantId tenant) {
        String id = tenant.toString();
        Map<UUID, List<UUID>> channels = channels(id);
        List<MonitorItem> items = jdbc.query(SELECT_BY_TENANT, ITEM, id);
        return withChannels(items, channels);
    }

    @Override
    public Optional<MonitorItem> find(TenantId tenant, UUID id) {
        List<MonitorItem> rows = jdbc.query(SELECT_ONE, ITEM, tenant.toString(), id.toString());
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Map<UUID, List<UUID>> channels = channels(tenant.toString());
        return Optional.of(withChannels(rows, channels).get(0));
    }

    @Override
    public boolean nameTaken(TenantId tenant, String name, UUID exceptId) {
        Integer count = jdbc.queryForObject(
                SELECT_NAME, Integer.class, tenant.toString(), name, exceptId == null ? "" : exceptId.toString());
        return count != null && count > 0;
    }

    @Override
    public void create(MonitorItem item) {
        jdbc.update(INSERT, insertValues(item));
        replaceChannels(item);
    }

    @Override
    public void update(MonitorItem item) {
        jdbc.update(
                UPDATE,
                item.name(),
                item.config().kind().name(),
                item.config().target(),
                item.config().metric(),
                item.config().threshold(),
                item.intervalMinutes(),
                item.enabled(),
                item.state().nextCheckAt().toEpochMilli(),
                item.repeatMinutes(),
                item.updatedBy(),
                item.updatedAt().toEpochMilli(),
                item.tenant().toString(),
                item.id().toString());
        replaceChannels(item);
    }

    @Override
    public void delete(TenantId tenant, UUID id) {
        jdbc.update(DELETE, tenant.toString(), id.toString());
    }

    @Override
    public List<TenantId> tenantsWithDue(Instant now) {
        return jdbc.query(SELECT_TENANTS_DUE, (rs, _) -> TenantId.parse(rs.getString("tenant_id")), now.toEpochMilli());
    }

    @Override
    public List<MonitorItem> due(TenantId tenant, Instant now, int limit) {
        List<MonitorItem> done = jdbc.query(SELECT_DUE, ITEM, tenant.toString(), now.toEpochMilli(), limit);
        return withChannels(done, channels(tenant.toString()));
    }

    @Override
    public boolean claim(TenantId tenant, UUID id, Instant expectedNextCheckAt, Instant newNextCheckAt) {
        int rows = jdbc.update(
                CLAIM,
                newNextCheckAt.toEpochMilli(),
                tenant.toString(),
                id.toString(),
                expectedNextCheckAt.toEpochMilli());
        return rows == 1;
    }

    @Override
    public void recordCheck(MonitorCheck check, MonitorItem stateAfter) {
        jdbc.update(
                INSERT_CHECK,
                check.tenant().toString(),
                check.id().toString(),
                check.itemId().toString(),
                check.checkedAt().toEpochMilli(),
                check.status().name(),
                check.value(),
                check.message(),
                check.durationMillis());
        jdbc.update(
                UPDATE_STATE,
                stateAfter.state().status().name(),
                stateAfter.state().lastCheckedAt() == null
                        ? null
                        : stateAfter.state().lastCheckedAt().toEpochMilli(),
                stateAfter.state().lastDetail(),
                stateAfter.state().lastNotifiedAt() == null
                        ? null
                        : stateAfter.state().lastNotifiedAt().toEpochMilli(),
                stateAfter.state().nextCheckAt().toEpochMilli(),
                stateAfter.tenant().toString(),
                stateAfter.id().toString());
    }

    @Override
    public List<MonitorCheck> checks(
            TenantId tenant, UUID itemId, Long fromEpochMillis, Long toEpochMillis, int limit) {
        long from = fromEpochMillis == null ? 0L : fromEpochMillis;
        long to = toEpochMillis == null ? Long.MAX_VALUE : toEpochMillis;
        return jdbc.query(SELECT_CHECKS, CHECK, tenant.toString(), itemId.toString(), from, to, limit);
    }

    @Override
    public int pruneChecks(long beforeEpochMillis) {
        return jdbc.update(PRUNE_CHECKS, beforeEpochMillis);
    }

    @Override
    public void enqueue(MonitorNotification n) {
        jdbc.update(
                INSERT_NOTIFICATION,
                n.tenant().toString(),
                n.id().toString(),
                n.itemId().toString(),
                n.channelId().toString(),
                n.kind().name(),
                n.status().name(),
                n.attempts(),
                n.lastError(),
                n.createdAt().toEpochMilli(),
                n.sentAt() == null ? null : n.sentAt().toEpochMilli());
    }

    @Override
    public List<MonitorNotification> pending(int limit) {
        return jdbc.query(SELECT_PENDING, NOTIFICATION, limit);
    }

    @Override
    public List<MonitorNotification> notifications(TenantId tenant, UUID itemId, int limit) {
        return jdbc.query(SELECT_NOTIFICATIONS, NOTIFICATION, tenant.toString(), itemId.toString(), limit);
    }

    @Override
    public void settleNotification(
            TenantId tenant, UUID id, MonitorNotification.Status status, int attempts, String error, Instant sentAt) {
        String boundedError = error != null && error.length() > 400 ? error.substring(0, 400) : error;
        jdbc.update(
                SETTLE_NOTIFICATION,
                status.name(),
                attempts,
                boundedError,
                sentAt == null ? null : sentAt.toEpochMilli(),
                tenant.toString(),
                id.toString());
    }

    private void replaceChannels(MonitorItem item) {
        jdbc.update(DELETE_CHANNELS, item.tenant().toString(), item.id().toString());
        for (UUID channelId : item.channelIds()) {
            jdbc.update(INSERT_CHANNEL, item.tenant().toString(), item.id().toString(), channelId.toString());
        }
    }

    private Map<UUID, List<UUID>> channels(String tenant) {
        Map<UUID, List<UUID>> out = new HashMap<>();
        jdbc.query(
                SELECT_CHANNELS,
                rs -> {
                    out.computeIfAbsent(UUID.fromString(rs.getString("item_id")), _ -> new ArrayList<>())
                            .add(UUID.fromString(rs.getString("channel_id")));
                },
                tenant);
        return out;
    }

    private static List<MonitorItem> withChannels(List<MonitorItem> items, Map<UUID, List<UUID>> channels) {
        List<MonitorItem> out = new ArrayList<>(items.size());
        for (MonitorItem item : items) {
            out.add(new MonitorItem(
                    item.id(),
                    item.tenant(),
                    item.name(),
                    item.config(),
                    item.intervalMinutes(),
                    item.repeatMinutes(),
                    item.enabled(),
                    item.state(),
                    channels.getOrDefault(item.id(), List.of()),
                    item.createdBy(),
                    item.createdAt(),
                    item.updatedBy(),
                    item.updatedAt()));
        }
        return out;
    }

    private static Object[] insertValues(MonitorItem item) {
        return new Object[] {
            item.tenant().toString(),
            item.id().toString(),
            item.name(),
            item.config().kind().name(),
            item.config().target(),
            item.config().metric(),
            item.config().threshold(),
            item.intervalMinutes(),
            item.enabled(),
            item.state().status().name(),
            item.state().lastCheckedAt() == null
                    ? null
                    : item.state().lastCheckedAt().toEpochMilli(),
            item.state().lastDetail(),
            item.state().lastNotifiedAt() == null
                    ? null
                    : item.state().lastNotifiedAt().toEpochMilli(),
            item.state().nextCheckAt().toEpochMilli(),
            item.repeatMinutes(),
            item.createdBy(),
            item.createdAt().toEpochMilli(),
            item.updatedBy(),
            item.updatedAt().toEpochMilli()
        };
    }

    private static final RowMapper<MonitorItem> ITEM = (rs, _) -> new MonitorItem(
            UUID.fromString(rs.getString("id")),
            TenantId.parse(rs.getString("tenant_id")),
            rs.getString("name"),
            new MonitorItem.Config(
                    MonitorKind.valueOf(rs.getString("kind")),
                    rs.getString("target"),
                    rs.getString("metric"),
                    nullableInt(rs, "threshold")),
            rs.getInt("interval_minutes"),
            rs.getInt("repeat_minutes"),
            rs.getBoolean("enabled"),
            new MonitorItem.RunState(
                    MonitorStatus.valueOf(rs.getString("status")),
                    nullableInstant(rs, "last_checked_at_epoch_millis"),
                    rs.getString("last_detail"),
                    nullableInstant(rs, "last_notified_at_epoch_millis"),
                    Instant.ofEpochMilli(rs.getLong("next_check_at_epoch_millis"))),
            List.of(),
            rs.getString("created_by"),
            Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
            rs.getString("updated_by"),
            Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")));

    private static final RowMapper<MonitorCheck> CHECK = (rs, _) -> new MonitorCheck(
            UUID.fromString(rs.getString("id")),
            TenantId.parse(rs.getString("tenant_id")),
            UUID.fromString(rs.getString("item_id")),
            Instant.ofEpochMilli(rs.getLong("checked_at_epoch_millis")),
            MonitorStatus.valueOf(rs.getString("status")),
            nullableDouble(rs, "value"),
            rs.getString("message"),
            rs.getInt("duration_millis"));

    private static final RowMapper<MonitorNotification> NOTIFICATION = (rs, _) -> new MonitorNotification(
            UUID.fromString(rs.getString("id")),
            TenantId.parse(rs.getString("tenant_id")),
            UUID.fromString(rs.getString("item_id")),
            UUID.fromString(rs.getString("channel_id")),
            MonitorNotification.Kind.valueOf(rs.getString("kind")),
            MonitorNotification.Status.valueOf(rs.getString("status")),
            rs.getInt("attempts"),
            rs.getString("last_error"),
            Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
            nullableInstant(rs, "sent_at_epoch_millis"));

    private static Integer nullableInt(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static Double nullableDouble(ResultSet rs, String column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }

    private static Instant nullableInstant(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : Instant.ofEpochMilli(value);
    }
}

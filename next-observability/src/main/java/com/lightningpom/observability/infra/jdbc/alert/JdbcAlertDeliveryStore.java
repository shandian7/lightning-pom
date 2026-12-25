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
package com.lightningpom.observability.infra.jdbc.alert;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.observability.core.alert.AlertDelivery;
import com.lightningpom.observability.core.alert.AlertDeliveryKind;
import com.lightningpom.observability.core.alert.AlertDeliveryStatus;
import com.lightningpom.observability.core.alert.AlertDeliveryStore;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** The delivery queue. Due rows are selected by the same tenant filter every other read uses. */
public class JdbcAlertDeliveryStore implements AlertDeliveryStore {

    private static final String COLUMNS = "id, tenant_id, event_id, channel_id, kind, status, attempts,"
            + " resend_count, next_attempt_at_epoch_millis, last_attempt_at_epoch_millis, last_error,"
            + " created_at_epoch_millis";

    private static final String INSERT =
            "INSERT INTO alert_delivery (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String UPDATE = "UPDATE alert_delivery SET status = ?, attempts = ?, resend_count = ?,"
            + " next_attempt_at_epoch_millis = ?, last_attempt_at_epoch_millis = ?, last_error = ?"
            + " WHERE tenant_id = ? AND id = ?";

    private static final String RESEND = "UPDATE alert_delivery SET status = 'PENDING', attempts = 0, resend_count = ?,"
            + " next_attempt_at_epoch_millis = ?, last_error = ?"
            + " WHERE tenant_id = ? AND id = ? AND status = 'DEAD'";

    private static final String SELECT_ONE =
            "SELECT " + COLUMNS + " FROM alert_delivery WHERE tenant_id = ? AND id = ?";

    private static final String DUE = "SELECT " + COLUMNS + " FROM alert_delivery"
            + " WHERE tenant_id = ? AND status = 'PENDING' AND next_attempt_at_epoch_millis <= ?"
            + " ORDER BY next_attempt_at_epoch_millis LIMIT ?";

    /** One row, one tenant, four numbers, with the empty queue still naming every status as zero. */
    private static final String SUMMARY = "SELECT COUNT(*) AS total,"
            + " COALESCE(SUM(CASE WHEN status = 'PENDING' THEN 1 ELSE 0 END), 0) AS pending,"
            + " COALESCE(SUM(CASE WHEN status = 'SENT' THEN 1 ELSE 0 END), 0) AS sent,"
            + " COALESCE(SUM(CASE WHEN status = 'DEAD' THEN 1 ELSE 0 END), 0) AS dead"
            + " FROM alert_delivery WHERE tenant_id = ?";

    private final JdbcTemplate jdbc;

    public JdbcAlertDeliveryStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void create(AlertDelivery delivery) {
        jdbc.update(
                INSERT,
                delivery.id().toString(),
                delivery.tenant().toString(),
                delivery.eventId() == null ? null : delivery.eventId().toString(),
                delivery.channelId().toString(),
                delivery.kind().name(),
                delivery.status().name(),
                delivery.attempts(),
                delivery.resendCount(),
                delivery.nextAttemptAt().toEpochMilli(),
                delivery.lastAttemptAt() == null
                        ? null
                        : delivery.lastAttemptAt().toEpochMilli(),
                delivery.lastError(),
                delivery.createdAt().toEpochMilli());
    }

    @Override
    public List<AlertDelivery> due(TenantId tenant, Instant now, int limit) {
        return jdbc.query(DUE, MAPPER, tenant.toString(), now.toEpochMilli(), limit);
    }

    @Override
    public Summary summary(TenantId tenant) {
        return jdbc.queryForObject(
                SUMMARY,
                (row, _) ->
                        new Summary(row.getInt("total"), row.getInt("pending"), row.getInt("sent"), row.getInt("dead")),
                tenant.toString());
    }

    @Override
    public Optional<AlertDelivery> find(TenantId tenant, UUID id) {
        return jdbc.query(SELECT_ONE, MAPPER, tenant.toString(), id.toString()).stream()
                .findFirst();
    }

    @Override
    public void update(AlertDelivery delivery) {
        jdbc.update(
                UPDATE,
                delivery.status().name(),
                delivery.attempts(),
                delivery.resendCount(),
                delivery.nextAttemptAt().toEpochMilli(),
                delivery.lastAttemptAt() == null
                        ? null
                        : delivery.lastAttemptAt().toEpochMilli(),
                delivery.lastError(),
                delivery.tenant().toString(),
                delivery.id().toString());
    }

    @Override
    public boolean resend(AlertDelivery delivery) {
        return jdbc.update(
                        RESEND,
                        delivery.resendCount(),
                        delivery.nextAttemptAt().toEpochMilli(),
                        delivery.lastError(),
                        delivery.tenant().toString(),
                        delivery.id().toString())
                == 1;
    }

    @Override
    public PageResult<AlertDelivery> page(TenantId tenant, PageRequest request) {
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*) FROM alert_delivery WHERE tenant_id = ?",
                "SELECT " + COLUMNS + " FROM alert_delivery WHERE tenant_id = ?"
                        + " ORDER BY created_at_epoch_millis DESC, id DESC LIMIT ? OFFSET ?",
                MAPPER,
                request,
                List.of(tenant.toString()));
    }

    private static final RowMapper<AlertDelivery> MAPPER = (rs, _) -> {
        String eventId = rs.getString("event_id");
        long lastAttempt = rs.getLong("last_attempt_at_epoch_millis");
        boolean lastAttemptNull = rs.wasNull();
        return new AlertDelivery(
                UUID.fromString(rs.getString("id")),
                TenantId.parse(rs.getString("tenant_id")),
                eventId == null ? null : UUID.fromString(eventId),
                UUID.fromString(rs.getString("channel_id")),
                AlertDeliveryKind.valueOf(rs.getString("kind")),
                AlertDeliveryStatus.valueOf(rs.getString("status")),
                rs.getInt("attempts"),
                rs.getInt("resend_count"),
                Instant.ofEpochMilli(rs.getLong("next_attempt_at_epoch_millis")),
                lastAttemptNull ? null : Instant.ofEpochMilli(lastAttempt),
                rs.getString("last_error"),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")));
    };
}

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
import com.lightningpom.observability.core.alert.AlertEvent;
import com.lightningpom.observability.core.alert.AlertEventState;
import com.lightningpom.observability.core.alert.AlertState;
import com.lightningpom.observability.core.alert.AlertStateStore;
import com.lightningpom.observability.core.alert.AlertStateValue;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** Current states and the transition log. Writes are single-tenant because the evaluator holds the lease. */
public class JdbcAlertStateStore implements AlertStateStore {

    private final JdbcTemplate jdbc;

    private final String selectStates;
    private final String updateState;
    private final String insertState;

    public JdbcAlertStateStore(JdbcTemplate jdbc, DatabaseVendor vendor) {
        this.jdbc = jdbc;
        // LAST_VALUE is reserved on MySQL 26; PostgreSQL accepts the bare word but quotes identifiers
        // with the double quote, while SQLite and MySQL both take the backtick.
        String q = vendor == DatabaseVendor.POSTGRESQL ? "\"" : "`";
        String stateColumns = "tenant_id, rule_id, target_key, state, since_epoch_millis,"
                + " " + q + "last_value" + q + ", last_threshold, data_untrusted, last_evaluated_at_epoch_millis,"
                + " last_evaluator, consecutive_clean";
        this.selectStates = "SELECT " + stateColumns + " FROM alert_state WHERE tenant_id = ? AND rule_id = ?";
        this.updateState = "UPDATE alert_state SET state = ?, since_epoch_millis = ?,"
                + " " + q + "last_value" + q + " = ?, last_threshold = ?, data_untrusted = ?,"
                + " last_evaluated_at_epoch_millis = ?, last_evaluator = ?, consecutive_clean = ?"
                + " WHERE tenant_id = ? AND rule_id = ? AND target_key = ?";
        this.insertState = "INSERT INTO alert_state (" + stateColumns + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    }

    private static final String DELETE_STATE =
            "DELETE FROM alert_state WHERE tenant_id = ? AND rule_id = ? AND target_key = ?";

    private static final String EVENT_COLUMNS = "id, tenant_id, rule_id, target_key, state, value, threshold,"
            + " data_untrusted, evaluated_at_epoch_millis, evaluator_instance";

    private static final String INSERT_EVENT =
            "INSERT INTO alert_event (" + EVENT_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    @Override
    public List<AlertState> list(TenantId tenant, UUID ruleId) {
        return jdbc.query(selectStates, STATE_MAPPER, tenant.toString(), ruleId.toString());
    }

    @Override
    public void upsert(AlertState state) {
        int updated = jdbc.update(
                updateState,
                state.state().name(),
                state.since().toEpochMilli(),
                state.lastValue(),
                state.lastThreshold(),
                state.dataUntrusted(),
                state.lastEvaluatedAt().toEpochMilli(),
                state.lastEvaluator(),
                state.consecutiveClean(),
                state.tenant().toString(),
                state.ruleId().toString(),
                state.targetKey());
        if (updated > 0) {
            return;
        }
        jdbc.update(
                insertState,
                state.tenant().toString(),
                state.ruleId().toString(),
                state.targetKey(),
                state.state().name(),
                state.since().toEpochMilli(),
                state.lastValue(),
                state.lastThreshold(),
                state.dataUntrusted(),
                state.lastEvaluatedAt().toEpochMilli(),
                state.lastEvaluator(),
                state.consecutiveClean());
    }

    @Override
    public void delete(TenantId tenant, UUID ruleId, String targetKey) {
        jdbc.update(DELETE_STATE, tenant.toString(), ruleId.toString(), targetKey);
    }

    @Override
    public void append(AlertEvent event) {
        jdbc.update(
                INSERT_EVENT,
                event.id().toString(),
                event.tenant().toString(),
                event.ruleId().toString(),
                event.targetKey(),
                event.state().name(),
                event.value(),
                event.threshold(),
                event.dataUntrusted(),
                event.evaluatedAt().toEpochMilli(),
                event.evaluatorInstance());
    }

    @Override
    public Optional<Instant> lastFiringEventAt(TenantId tenant, UUID ruleId, String targetKey) {
        // Backed by idx_alert_event_rule_time (tenant_id, rule_id, evaluated_at). FIRING only: a repeat
        // notification is a second FIRING for a target that never left the state.
        List<Long> latest = jdbc.queryForList(
                "SELECT MAX(evaluated_at_epoch_millis) FROM alert_event"
                        + " WHERE tenant_id = ? AND rule_id = ? AND target_key = ? AND state = 'FIRING'",
                Long.class,
                tenant.toString(),
                ruleId.toString(),
                targetKey);
        Long millis = latest.isEmpty() ? null : latest.getFirst();
        return millis == null ? Optional.empty() : Optional.of(Instant.ofEpochMilli(millis));
    }

    @Override
    public Optional<AlertEvent> findEvent(TenantId tenant, UUID id) {
        return jdbc
                .query(
                        "SELECT " + EVENT_COLUMNS + " FROM alert_event WHERE tenant_id = ? AND id = ?",
                        EVENT_MAPPER,
                        tenant.toString(),
                        id.toString())
                .stream()
                .findFirst();
    }

    @Override
    public PageResult<AlertEvent> pageEvents(TenantId tenant, UUID ruleId, PageRequest request) {
        String predicate = ruleId == null
                ? " FROM alert_event WHERE tenant_id = ?"
                : " FROM alert_event WHERE tenant_id = ? AND rule_id = ?";
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        if (ruleId != null) {
            args.add(ruleId.toString());
        }
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*)" + predicate,
                "SELECT " + EVENT_COLUMNS + predicate
                        + " ORDER BY evaluated_at_epoch_millis DESC, id DESC LIMIT ? OFFSET ?",
                EVENT_MAPPER,
                request,
                args);
    }

    private static final RowMapper<AlertState> STATE_MAPPER = (rs, _) -> {
        return new AlertState(
                TenantId.parse(rs.getString("tenant_id")),
                UUID.fromString(rs.getString("rule_id")),
                rs.getString("target_key"),
                AlertStateValue.valueOf(rs.getString("state")),
                Instant.ofEpochMilli(rs.getLong("since_epoch_millis")),
                rs.getString("last_value"),
                rs.getString("last_threshold"),
                rs.getBoolean("data_untrusted"),
                Instant.ofEpochMilli(rs.getLong("last_evaluated_at_epoch_millis")),
                rs.getString("last_evaluator"),
                rs.getInt("consecutive_clean"));
    };

    private static final RowMapper<AlertEvent> EVENT_MAPPER = (rs, _) -> {
        return new AlertEvent(
                UUID.fromString(rs.getString("id")),
                TenantId.parse(rs.getString("tenant_id")),
                UUID.fromString(rs.getString("rule_id")),
                rs.getString("target_key"),
                AlertEventState.valueOf(rs.getString("state")),
                rs.getString("value"),
                rs.getString("threshold"),
                rs.getBoolean("data_untrusted"),
                Instant.ofEpochMilli(rs.getLong("evaluated_at_epoch_millis")),
                rs.getString("evaluator_instance"));
    };
}

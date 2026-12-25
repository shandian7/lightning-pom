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
package com.lightningpom.platform.infra.jdbc.service;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.service.ServiceRuntime;
import com.lightningpom.core.service.ServiceRuntimeStore;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.protocol.ServiceActualState;
import com.lightningpom.protocol.ServiceDesiredState;
import com.lightningpom.protocol.ServiceHealth;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The runtime mirror rows. A report replaces the whole row keyed by (tenant, service); the two dialects spell
 * the upsert differently, so the vendor picks the statement. Crash timestamps travel as a comma-separated list
 * of epoch millis — evidence the agent owns, stored here only so a read face can show the window.
 */
public class JdbcServiceRuntimeStore implements ServiceRuntimeStore {

    private static final String COLUMNS = "tenant_id, service_id, agent_id, desired_state, actual_state, pid,"
            + " exit_code, restart_count, crash_timestamps, last_error, reported_at_epoch_millis, definition_version,"
            + " health, probe_error";

    private static final String UPSERT_MYSQL = "INSERT INTO service_runtime (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?,"
            + " ?, ?, ?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE agent_id = VALUES(agent_id),"
            + " desired_state = VALUES(desired_state), actual_state = VALUES(actual_state), pid = VALUES(pid),"
            + " exit_code = VALUES(exit_code), restart_count = VALUES(restart_count),"
            + " crash_timestamps = VALUES(crash_timestamps), last_error = VALUES(last_error),"
            + " reported_at_epoch_millis = VALUES(reported_at_epoch_millis),"
            + " definition_version = VALUES(definition_version), health = VALUES(health),"
            + " probe_error = VALUES(probe_error)";

    private static final String UPSERT_SQLITE =
            "INSERT INTO service_runtime (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?,"
                    + " ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT(tenant_id, service_id) DO UPDATE SET"
                    + " agent_id = excluded.agent_id, desired_state = excluded.desired_state,"
                    + " actual_state = excluded.actual_state, pid = excluded.pid, exit_code = excluded.exit_code,"
                    + " restart_count = excluded.restart_count, crash_timestamps = excluded.crash_timestamps,"
                    + " last_error = excluded.last_error, reported_at_epoch_millis = excluded.reported_at_epoch_millis,"
                    + " definition_version = excluded.definition_version, health = excluded.health,"
                    + " probe_error = excluded.probe_error";

    private static final String SELECT_ONE =
            "SELECT " + COLUMNS + " FROM service_runtime WHERE tenant_id = ? AND service_id = ?";

    private static final String SELECT_ALL =
            "SELECT " + COLUMNS + " FROM service_runtime WHERE tenant_id = ? ORDER BY service_id";

    private static final String DELETE = "DELETE FROM service_runtime WHERE tenant_id = ? AND service_id = ?";

    private final JdbcTemplate jdbc;
    private final DatabaseVendor vendor;

    public JdbcServiceRuntimeStore(JdbcTemplate jdbc, DatabaseVendor vendor) {
        this.jdbc = jdbc;
        this.vendor = vendor;
    }

    @Override
    public Optional<ServiceRuntime> find(TenantId tenant, UUID serviceId) {
        return jdbc.query(SELECT_ONE, MAPPER, tenant.toString(), serviceId.toString()).stream()
                .findFirst();
    }

    @Override
    public List<ServiceRuntime> list(TenantId tenant) {
        return jdbc.query(SELECT_ALL, MAPPER, tenant.toString());
    }

    @Override
    public void upsert(ServiceRuntime runtime) {
        // PostgreSQL spells the conflict update exactly like SQLite does; MySQL keeps its own.
        String sql = switch (vendor) {
            case MYSQL -> UPSERT_MYSQL;
            case SQLITE, POSTGRESQL -> UPSERT_SQLITE;
        };
        jdbc.update(
                sql,
                runtime.tenant().toString(),
                runtime.serviceId().toString(),
                runtime.agentId().toString(),
                runtime.desiredState().name(),
                runtime.actualState().name(),
                runtime.pid(),
                runtime.exitCode(),
                runtime.restartCount(),
                joinCrashes(runtime.crashTimestamps()),
                runtime.lastError(),
                runtime.reportedAt().toEpochMilli(),
                runtime.definitionVersion(),
                runtime.health().name(),
                runtime.probeError());
    }

    @Override
    public boolean delete(TenantId tenant, UUID serviceId) {
        return jdbc.update(DELETE, tenant.toString(), serviceId.toString()) > 0;
    }

    private static String joinCrashes(List<Long> timestamps) {
        if (timestamps.isEmpty()) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (Long timestamp : timestamps) {
            if (out.length() > 0) {
                out.append(',');
            }
            out.append(timestamp);
        }
        return out.toString();
    }

    private static List<Long> parseCrashes(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<Long> out = new ArrayList<>();
        for (String part : text.split(",")) {
            out.add(Long.parseLong(part.trim()));
        }
        return out;
    }

    private static final RowMapper<ServiceRuntime> MAPPER = (rs, _) -> {
        long pid = rs.getLong("pid");
        boolean pidNull = rs.wasNull();
        int exitCode = rs.getInt("exit_code");
        boolean exitNull = rs.wasNull();
        return new ServiceRuntime(
                TenantId.parse(rs.getString("tenant_id")),
                UUID.fromString(rs.getString("service_id")),
                UUID.fromString(rs.getString("agent_id")),
                ServiceDesiredState.valueOf(rs.getString("desired_state")),
                ServiceActualState.valueOf(rs.getString("actual_state")),
                pidNull ? null : pid,
                exitNull ? null : exitCode,
                rs.getInt("restart_count"),
                parseCrashes(rs.getString("crash_timestamps")),
                rs.getString("last_error"),
                Instant.ofEpochMilli(rs.getLong("reported_at_epoch_millis")),
                rs.getLong("definition_version"),
                ServiceHealth.valueOf(rs.getString("health")),
                rs.getString("probe_error"));
    };
}

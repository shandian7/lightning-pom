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
package com.lightningpom.gateway.infra.jdbc.session;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.core.port.AgentSessionRegistry.Registration;
import com.lightningpom.core.port.AgentSessionRegistry.Route;
import com.lightningpom.core.port.AgentSessionRegistry.SessionState;
import com.lightningpom.core.port.AgentSessionTaskCipher;
import com.lightningpom.core.port.AgentSessionTaskStore;
import com.lightningpom.core.port.AgentSessionTaskStore.NewTask;
import com.lightningpom.core.port.AgentSessionTaskStore.TaskMetadata;
import com.lightningpom.core.port.AgentSessionTaskStore.Type;
import com.lightningpom.core.port.UnitOfWork;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** Shared, generation-fenced websocket routing for the cluster delivery. */
public final class JdbcAgentSessionRegistry implements AgentSessionRegistry {

    private static final String ROUTE_COLUMNS =
            "tenant_id, id, active_session_id, active_session_owner_instance_id, active_session_generation,"
                    + " revocation_epoch, active_session_state, active_session_lease_until_epoch_millis";

    private static final String SELECT_ROUTE =
            "SELECT " + ROUTE_COLUMNS + " FROM agent" + " WHERE tenant_id = ? AND id = ?";

    private static final String REGISTER_PENDING = "UPDATE agent SET active_session_id = ?,"
            + " active_session_owner_instance_id = ?, active_session_generation = active_session_generation + 1,"
            + " active_session_state = 'PENDING', active_session_lease_until_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND revoked_at_epoch_millis IS NULL AND revocation_epoch = ?";

    private static final String ACTIVATE_VALID = "UPDATE agent SET last_seen_at_epoch_millis = ?, agent_version = ?,"
            + " running_commands_advertised = CASE WHEN ? = 1 THEN 1 ELSE running_commands_advertised END,"
            + " active_session_state = 'ACTIVE', active_session_lease_until_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND active_session_id = ?"
            + " AND active_session_owner_instance_id = ? AND active_session_generation = ?"
            + " AND active_session_state = 'PENDING' AND revoked_at_epoch_millis IS NULL AND revocation_epoch = ?";

    private static final String ACTIVATE_WITHOUT_VERSION = "UPDATE agent SET last_seen_at_epoch_millis = ?,"
            + " running_commands_advertised = CASE WHEN ? = 1 THEN 1 ELSE running_commands_advertised END,"
            + " active_session_state = 'ACTIVE', active_session_lease_until_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND active_session_id = ?"
            + " AND active_session_owner_instance_id = ? AND active_session_generation = ?"
            + " AND active_session_state = 'PENDING' AND revoked_at_epoch_millis IS NULL AND revocation_epoch = ?";

    private static final String HEARTBEAT = "UPDATE agent SET last_seen_at_epoch_millis = ?,"
            + " active_session_lease_until_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
            + " AND active_session_id = ? AND active_session_owner_instance_id = ?"
            + " AND active_session_generation = ? AND active_session_state = 'ACTIVE'"
            + " AND revoked_at_epoch_millis IS NULL AND revocation_epoch = ?";

    private static final String CLOSE = "UPDATE agent SET active_session_state = 'CLOSED'"
            + " WHERE tenant_id = ? AND id = ? AND active_session_id = ?"
            + " AND active_session_owner_instance_id = ? AND active_session_generation = ?"
            + " AND active_session_state <> 'REVOKED'";

    private static final String MARK_REVOKED =
            "UPDATE agent SET active_session_state = 'REVOKED'" + " WHERE tenant_id = ? AND id = ?";

    private final JdbcTemplate jdbc;
    private final AgentSessionTaskStore tasks;
    private final AgentSessionTaskCipher cipher;
    private final UnitOfWork unitOfWork;
    private final String instanceId;

    public JdbcAgentSessionRegistry(
            JdbcTemplate jdbc,
            AgentSessionTaskStore tasks,
            AgentSessionTaskCipher cipher,
            UnitOfWork unitOfWork,
            String instanceId) {
        this.jdbc = jdbc;
        this.tasks = tasks;
        this.cipher = cipher;
        this.unitOfWork = unitOfWork;
        if (instanceId == null || instanceId.isBlank()) {
            throw new IllegalArgumentException("a cluster instance id is required");
        }
        this.instanceId = instanceId;
    }

    @Override
    public String ownerInstanceId() {
        return instanceId;
    }

    @Override
    public Optional<Registration> registerPending(
            TenantId tenant,
            AgentId agent,
            String sessionId,
            String ownerInstanceId,
            long revocationEpoch,
            Instant now,
            Duration lease) {
        return unitOfWork.run(() -> {
            Optional<Route> previous = findRoute(tenant, agent);
            int updated = jdbc.update(
                    REGISTER_PENDING,
                    sessionId,
                    ownerInstanceId,
                    now.plus(lease).toEpochMilli(),
                    tenant.toString(),
                    agent.toString(),
                    revocationEpoch);
            if (updated != 1) {
                return Optional.<Registration>empty();
            }
            Route current = findRoute(tenant, agent)
                    .filter(route -> route.sessionId().equals(sessionId)
                            && route.ownerInstanceId().equals(ownerInstanceId)
                            && route.state() == SessionState.PENDING)
                    .orElse(null);
            if (current == null) {
                return Optional.empty();
            }
            if (previous.isPresent() && !previous.get().sessionId().equals(sessionId)) {
                enqueueDisconnect(previous.get(), "session replaced", now);
            }
            return Optional.of(new Registration(current, previous));
        });
    }

    @Override
    public boolean activate(
            TenantId tenant,
            AgentId agent,
            String sessionId,
            String ownerInstanceId,
            long generation,
            long revocationEpoch,
            Instant seenAt,
            String version,
            boolean runningCommandsAdvertised,
            Instant leaseUntil) {
        boolean validVersion =
                version != null && !version.isBlank() && version.length() <= AgentRecord.MAX_VERSION_CHARS;
        int updated = validVersion
                ? jdbc.update(
                        ACTIVATE_VALID,
                        seenAt.toEpochMilli(),
                        version,
                        runningCommandsAdvertised ? 1 : 0,
                        leaseUntil.toEpochMilli(),
                        tenant.toString(),
                        agent.toString(),
                        sessionId,
                        ownerInstanceId,
                        generation,
                        revocationEpoch)
                : jdbc.update(
                        ACTIVATE_WITHOUT_VERSION,
                        seenAt.toEpochMilli(),
                        runningCommandsAdvertised ? 1 : 0,
                        leaseUntil.toEpochMilli(),
                        tenant.toString(),
                        agent.toString(),
                        sessionId,
                        ownerInstanceId,
                        generation,
                        revocationEpoch);
        return updated == 1;
    }

    @Override
    public boolean heartbeat(
            TenantId tenant,
            AgentId agent,
            String sessionId,
            String ownerInstanceId,
            long generation,
            long revocationEpoch,
            Instant seenAt,
            Instant leaseUntil) {
        return jdbc.update(
                        HEARTBEAT,
                        seenAt.toEpochMilli(),
                        leaseUntil.toEpochMilli(),
                        tenant.toString(),
                        agent.toString(),
                        sessionId,
                        ownerInstanceId,
                        generation,
                        revocationEpoch)
                == 1;
    }

    @Override
    public Optional<Route> findActive(TenantId tenant, AgentId agent, Instant now) {
        return findRoute(tenant, agent)
                .filter(route -> route.state() == SessionState.ACTIVE)
                .filter(route ->
                        route.leaseUntil() != null && route.leaseUntil().isAfter(now));
    }

    @Override
    public void close(TenantId tenant, AgentId agent, String sessionId, String ownerInstanceId, long generation) {
        jdbc.update(CLOSE, tenant.toString(), agent.toString(), sessionId, ownerInstanceId, generation);
    }

    @Override
    public void revoked(TenantId tenant, AgentId agent, String reason, Instant now) {
        unitOfWork.run(() -> {
            findRoute(tenant, agent).ifPresent(route -> enqueueDisconnect(route, reason, now));
            jdbc.update(MARK_REVOKED, tenant.toString(), agent.toString());
            return null;
        });
    }

    private Optional<Route> findRoute(TenantId tenant, AgentId agent) {
        return jdbc.query(SELECT_ROUTE, MAPPER, tenant.toString(), agent.toString()).stream()
                .filter(route -> route.sessionId() != null)
                .findFirst();
    }

    private void enqueueDisconnect(Route route, String reason, Instant now) {
        UUID taskId = UUID.randomUUID();
        TaskMetadata metadata = new TaskMetadata(
                taskId, route.tenant(), route.agent(), Type.DISCONNECT, route.sessionId(), route.generation());
        tasks.enqueue(new NewTask(
                taskId,
                route.tenant(),
                route.agent(),
                Type.DISCONNECT,
                instanceId,
                route.ownerInstanceId(),
                route.sessionId(),
                route.generation(),
                0,
                cipher.seal(metadata, reason),
                now,
                now));
    }

    private static final RowMapper<Route> MAPPER = (rs, _) -> {
        String state = rs.getString("active_session_state");
        long lease = rs.getLong("active_session_lease_until_epoch_millis");
        boolean leaseNull = rs.wasNull();
        return new Route(
                TenantId.parse(rs.getString("tenant_id")),
                AgentId.parse(rs.getString("id")),
                rs.getString("active_session_id"),
                rs.getString("active_session_owner_instance_id"),
                rs.getLong("active_session_generation"),
                rs.getLong("revocation_epoch"),
                state == null ? null : SessionState.valueOf(state),
                leaseNull ? null : Instant.ofEpochMilli(lease));
    };
}

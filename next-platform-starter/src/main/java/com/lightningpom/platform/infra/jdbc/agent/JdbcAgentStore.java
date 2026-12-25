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
package com.lightningpom.platform.infra.jdbc.agent;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentAlreadyEnrolledException;
import com.lightningpom.core.agent.AgentNameAlreadyTakenException;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import com.lightningpom.platform.infra.jdbc.ScopeSql;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

public class JdbcAgentStore implements AgentStore {

    private static final String COLUMNS = "tenant_id, id, name, public_key, agent_version, enrolled_at_epoch_millis,"
            + " last_seen_at_epoch_millis, revoked_at_epoch_millis, kind";

    private static final String INSERT = "INSERT INTO agent (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SELECT_ONE = "SELECT " + COLUMNS + " FROM agent WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_BY_NAME =
            "SELECT " + COLUMNS + " FROM agent WHERE tenant_id = ? AND name = ? AND revoked_at_epoch_millis IS NULL";

    private static final String SELECT_ALL =
            "SELECT " + COLUMNS + " FROM agent WHERE tenant_id = ? AND kind = 'AGENT' ORDER BY name";

    private static final String SELECT_ALL_RUNNERS =
            "SELECT " + COLUMNS + " FROM agent WHERE tenant_id = ? AND kind = 'RUNNER' ORDER BY name";

    private static final String MARK_SEEN = "UPDATE agent SET last_seen_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND revoked_at_epoch_millis IS NULL";

    private static final String MARK_REVOKED =
            "UPDATE agent SET revoked_at_epoch_millis = COALESCE(revoked_at_epoch_millis, ?),"
                    + " revocation_epoch = revocation_epoch + 1 WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_BY_KEY =
            "SELECT " + COLUMNS + " FROM agent WHERE public_key = ? AND revoked_at_epoch_millis IS NULL";

    private static final String MARK_ADVERTISED =
            "UPDATE agent SET running_commands_advertised = 1 WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_ADVERTISED =
            "SELECT running_commands_advertised FROM agent WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_REVOCATION_EPOCH =
            "SELECT revocation_epoch FROM agent WHERE tenant_id = ? AND id = ?";

    private static final String ACTIVATE_VALID = "UPDATE agent SET last_seen_at_epoch_millis = ?, agent_version = ?,"
            + " running_commands_advertised = CASE WHEN ? = 1 THEN 1 ELSE running_commands_advertised END"
            + " WHERE tenant_id = ? AND id = ? AND revoked_at_epoch_millis IS NULL AND revocation_epoch = ?";

    private static final String ACTIVATE_WITHOUT_VERSION = "UPDATE agent SET last_seen_at_epoch_millis = ?,"
            + " running_commands_advertised = CASE WHEN ? = 1 THEN 1 ELSE running_commands_advertised END"
            + " WHERE tenant_id = ? AND id = ? AND revoked_at_epoch_millis IS NULL AND revocation_epoch = ?";

    private final JdbcTemplate jdbc;

    public JdbcAgentStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void save(AgentRecord agent) {
        try {
            jdbc.update(
                    INSERT,
                    agent.tenant().toString(),
                    agent.id().toString(),
                    agent.name(),
                    canonical(agent.publicKey()),
                    agent.agentVersion(),
                    agent.enrolledAt().toEpochMilli(),
                    agent.lastSeenAt().toEpochMilli(),
                    epochOrNull(agent.revokedAt()),
                    agent.kind().name());
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolationOnPublicKey(e)) {
                throw new AgentAlreadyEnrolledException("this machine's key pair is"
                        + " already managed as another agent; revoke that one before enrolling it again");
            }
            if (ConstraintViolations.isUniqueViolationOnName(e)) {
                throw new AgentNameAlreadyTakenException("agent " + agent.name() + " already enrolled for this tenant");
            }
            throw e;
        }
    }

    @Override
    public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
        return jdbc.query(SELECT_ONE, MAPPER, tenant.toString(), id.toString()).stream()
                .findFirst();
    }

    @Override
    public Optional<AgentRecord> findByName(TenantId tenant, String name) {
        return jdbc.query(SELECT_BY_NAME, MAPPER, tenant.toString(), name).stream()
                .findFirst();
    }

    @Override
    public List<AgentRecord> list(TenantId tenant) {
        return jdbc.query(SELECT_ALL, MAPPER, tenant.toString());
    }

    @Override
    public PageResult<AgentRecord> page(
            TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
        ScopeSql scoped = ScopeSql.of(scope, callerId, "id", null);
        String predicate = " FROM agent WHERE tenant_id = ? AND kind = 'AGENT' AND " + scoped.sql();
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        args.addAll(scoped.args());
        if (query != null && !query.isBlank()) {
            predicate += " AND name LIKE ?";
            args.add("%" + query.trim() + "%");
        }
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*)" + predicate,
                "SELECT " + COLUMNS + predicate + " ORDER BY name LIMIT ? OFFSET ?",
                MAPPER,
                request,
                args);
    }

    @Override
    public List<AgentRecord> listRunners(TenantId tenant) {
        return jdbc.query(SELECT_ALL_RUNNERS, MAPPER, tenant.toString());
    }

    @Override
    public void markSeen(TenantId tenant, AgentId id, Instant seenAt) {
        jdbc.update(MARK_SEEN, seenAt.toEpochMilli(), tenant.toString(), id.toString());
    }

    @Override
    public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {
        jdbc.update(MARK_REVOKED, revokedAt.toEpochMilli(), tenant.toString(), id.toString());
    }

    @Override
    public long revocationEpoch(TenantId tenant, AgentId id) {
        return jdbc.queryForList(SELECT_REVOCATION_EPOCH, Long.class, tenant.toString(), id.toString()).stream()
                .findFirst()
                .orElse(0L);
    }

    @Override
    public boolean activateIfActive(
            TenantId tenant,
            AgentId id,
            long expectedRevocationEpoch,
            Instant seenAt,
            String agentVersion,
            boolean runningCommandsAdvertised) {
        boolean validVersion = agentVersion != null
                && !agentVersion.isBlank()
                && agentVersion.length() <= AgentRecord.MAX_VERSION_CHARS;
        int updated = validVersion
                ? jdbc.update(
                        ACTIVATE_VALID,
                        seenAt.toEpochMilli(),
                        agentVersion,
                        runningCommandsAdvertised ? 1 : 0,
                        tenant.toString(),
                        id.toString(),
                        expectedRevocationEpoch)
                : jdbc.update(
                        ACTIVATE_WITHOUT_VERSION,
                        seenAt.toEpochMilli(),
                        runningCommandsAdvertised ? 1 : 0,
                        tenant.toString(),
                        id.toString(),
                        expectedRevocationEpoch);
        return updated == 1;
    }

    @Override
    public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {
        jdbc.update(MARK_ADVERTISED, tenant.toString(), id.toString());
    }

    @Override
    public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
        return jdbc.queryForList(SELECT_ADVERTISED, Integer.class, tenant.toString(), id.toString()).stream()
                        .findFirst()
                        .orElse(0)
                != 0;
    }

    @Override
    public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
        return jdbc.query(SELECT_BY_KEY, MAPPER, canonical(publicKeyHex)).stream()
                .findFirst();
    }

    private static String canonical(String publicKey) {
        return publicKey == null ? null : publicKey.toLowerCase(Locale.ROOT);
    }

    private static Long epochOrNull(Instant instant) {
        return instant == null ? null : instant.toEpochMilli();
    }

    private static final RowMapper<AgentRecord> MAPPER = (rs, _) -> {
        long lastSeen = rs.getLong("last_seen_at_epoch_millis");
        long revoked = rs.getLong("revoked_at_epoch_millis");
        boolean revokedNull = rs.wasNull();
        return new AgentRecord(
                new AgentId(UUID.fromString(rs.getString("id"))),
                TenantId.parse(rs.getString("tenant_id")),
                rs.getString("name"),
                rs.getString("public_key"),
                rs.getString("agent_version"),
                Instant.ofEpochMilli(rs.getLong("enrolled_at_epoch_millis")),
                Instant.ofEpochMilli(lastSeen),
                revokedNull ? null : Instant.ofEpochMilli(revoked),
                SubjectKind.valueOf(rs.getString("kind")));
    };
}

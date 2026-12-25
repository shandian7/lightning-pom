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
package com.lightningpom.asset.infra.jdbc.agent;

import com.lightningpom.asset.core.agent.AgentUpgradeRecord;
import com.lightningpom.asset.core.agent.AgentUpgradeStatus;
import com.lightningpom.asset.core.agent.AgentUpgradeStore;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** agent_upgrade rows; a transition is a compare-and-set on the status the caller last read. */
public class JdbcAgentUpgradeStore implements AgentUpgradeStore {

    private static final String COLUMNS =
            "tenant_id, id, agent_id, package_name, from_version, to_version, package_sha256, status, detail,"
                    + " lease_owner, lease_expires_at_epoch_millis, created_by, created_at_epoch_millis,"
                    + " updated_at_epoch_millis";

    private static final String INSERT =
            "INSERT INTO agent_upgrade (" + COLUMNS + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)";

    private static final String TRANSITION =
            "UPDATE agent_upgrade SET status = ?, detail = ?, lease_owner = ?, lease_expires_at_epoch_millis = ?,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND status = ?";

    private static final String FIND = "SELECT " + COLUMNS + " FROM agent_upgrade WHERE tenant_id = ? AND id = ?";

    /**
     * The lease is the lock. The update only succeeds while the row is in the expected status and the lease
     * is unheld, expired, or already this caller's - so two instances reading the same PRECHECKED row
     * cannot both take it.
     */
    private static final String CLAIM =
            "UPDATE agent_upgrade SET lease_owner = ?, lease_expires_at_epoch_millis = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status = ?"
                    + " AND (lease_owner IS NULL OR lease_expires_at_epoch_millis <= ? OR lease_owner = ?)";

    private static final String RELEASE =
            "UPDATE agent_upgrade SET lease_owner = NULL, lease_expires_at_epoch_millis = NULL,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND lease_owner = ?";

    private static final String APPLYING = "SELECT " + COLUMNS
            + " FROM agent_upgrade WHERE tenant_id = ? AND status = 'APPLYING'" + " AND updated_at_epoch_millis <= ?";

    private static final String FOR_AGENT =
            "SELECT " + COLUMNS + " FROM agent_upgrade WHERE tenant_id = ? AND agent_id = ?"
                    + " ORDER BY created_at_epoch_millis DESC LIMIT ?";

    private static final String RECENT = "SELECT " + COLUMNS + " FROM agent_upgrade WHERE tenant_id = ?"
            + " ORDER BY created_at_epoch_millis DESC LIMIT ?";

    private final JdbcTemplate jdbc;

    public JdbcAgentUpgradeStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void create(AgentUpgradeRecord r) {
        jdbc.update(
                INSERT,
                r.tenant().toString(),
                r.id(),
                r.agentId().toString(),
                r.packageName(),
                r.fromVersion(),
                r.toVersion(),
                r.packageSha256(),
                r.status().name(),
                r.detail(),
                r.leaseOwner(),
                r.leaseExpiresAt() == null ? null : r.leaseExpiresAt().toEpochMilli(),
                r.createdBy(),
                r.createdAt().toEpochMilli(),
                r.updatedAt().toEpochMilli());
    }

    @Override
    public boolean transition(
            TenantId tenant,
            String id,
            AgentUpgradeStatus expected,
            AgentUpgradeStatus next,
            String detail,
            String leaseOwner,
            Instant leaseExpiresAt,
            Instant now) {
        return jdbc.update(
                        TRANSITION,
                        next.name(),
                        detail == null ? "" : detail,
                        leaseOwner,
                        leaseExpiresAt == null ? null : leaseExpiresAt.toEpochMilli(),
                        now.toEpochMilli(),
                        tenant.toString(),
                        id,
                        expected.name())
                > 0;
    }

    @Override
    public boolean claim(
            TenantId tenant, String id, AgentUpgradeStatus expected, String owner, Instant now, Instant until) {
        return jdbc.update(
                        CLAIM,
                        owner,
                        until.toEpochMilli(),
                        now.toEpochMilli(),
                        tenant.toString(),
                        id,
                        expected.name(),
                        now.toEpochMilli(),
                        owner)
                > 0;
    }

    @Override
    public void release(TenantId tenant, String id, String owner, Instant now) {
        jdbc.update(RELEASE, now.toEpochMilli(), tenant.toString(), id, owner);
    }

    @Override
    public Optional<AgentUpgradeRecord> find(TenantId tenant, String id) {
        return jdbc.query(FIND, (rs, row) -> map(rs), tenant.toString(), id).stream()
                .findFirst();
    }

    @Override
    public List<AgentUpgradeRecord> listForAgent(TenantId tenant, AgentId agentId, int limit) {
        return jdbc.query(FOR_AGENT, (rs, row) -> map(rs), tenant.toString(), agentId.toString(), limit);
    }

    @Override
    public List<AgentUpgradeRecord> listRecent(TenantId tenant, int limit) {
        return jdbc.query(RECENT, (rs, row) -> map(rs), tenant.toString(), limit);
    }

    @Override
    public List<AgentUpgradeRecord> listApplying(TenantId tenant, Instant olderThan) {
        return jdbc.query(APPLYING, (rs, row) -> map(rs), tenant.toString(), olderThan.toEpochMilli());
    }

    private static AgentUpgradeRecord map(ResultSet rs) throws SQLException {
        long lease = rs.getLong("lease_expires_at_epoch_millis");
        boolean leaseNull = rs.wasNull();
        return new AgentUpgradeRecord(
                TenantId.parse(rs.getString("tenant_id")),
                rs.getString("id"),
                new AgentId(UUID.fromString(rs.getString("agent_id"))),
                rs.getString("package_name"),
                rs.getString("from_version"),
                rs.getString("to_version"),
                rs.getString("package_sha256"),
                AgentUpgradeStatus.valueOf(rs.getString("status")),
                rs.getString("detail"),
                rs.getString("lease_owner"),
                leaseNull || lease == 0 ? null : Instant.ofEpochMilli(lease),
                rs.getString("created_by"),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
                Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")));
    }
}

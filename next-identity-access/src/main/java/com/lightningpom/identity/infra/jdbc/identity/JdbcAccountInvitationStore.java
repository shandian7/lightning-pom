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
package com.lightningpom.identity.infra.jdbc.identity;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.AccountInvitationStore;
import com.lightningpom.core.identity.InvitationRecord;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.Role;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import com.lightningpom.platform.infra.jdbc.ScopeSql;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The invitation table. Two statements carry the guarantees and each does it in its own {@code WHERE}:
 * {@link #redeem} claims only an unaccepted, unrevoked, unexpired row, and {@link #revoke} only an unaccepted
 * one. Reading first and writing afterwards would leave a window in which an invitation expires or is accepted
 * between the two.
 *
 * <p>Roles are stored as a sorted comma-separated column because the set is at most three enum names and the
 * row is read whole by every caller; a second table would add a join nobody filters on.
 */
public class JdbcAccountInvitationStore implements AccountInvitationStore {

    private static final String COLUMNS = "id, digest, tenant_id, login_name, display_name, roles, created_by,"
            + " created_at_epoch_millis, expires_at_epoch_millis, accepted_at_epoch_millis,"
            + " revoked_at_epoch_millis";

    private static final String INSERT =
            "INSERT INTO account_invitation (" + COLUMNS + ")" + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, NULL)";

    private static final String SELECT_BY_DIGEST = "SELECT " + COLUMNS + " FROM account_invitation WHERE digest = ?";

    private static final String SELECT_BY_ID =
            "SELECT " + COLUMNS + " FROM account_invitation WHERE id = ? AND tenant_id = ?";

    private static final String SELECT_PENDING_IN_TENANT = "SELECT " + COLUMNS + " FROM account_invitation"
            + " WHERE tenant_id = ? AND accepted_at_epoch_millis IS NULL AND revoked_at_epoch_millis IS NULL"
            + " ORDER BY created_at_epoch_millis DESC, id";

    private static final String REVOKE = "UPDATE account_invitation SET revoked_at_epoch_millis = ?"
            + " WHERE id = ? AND tenant_id = ? AND accepted_at_epoch_millis IS NULL"
            + " AND revoked_at_epoch_millis IS NULL";

    /**
     * The claim is the guard: a row that expired a moment ago, was revoked, or was already accepted updates
     * zero rows, and the caller treats zero as "somebody else got there first".
     */
    private static final String REDEEM = "UPDATE account_invitation SET accepted_at_epoch_millis = ?"
            + " WHERE id = ? AND digest = ? AND accepted_at_epoch_millis IS NULL"
            + " AND revoked_at_epoch_millis IS NULL AND expires_at_epoch_millis > ?"
            + " AND COALESCE((SELECT status FROM tenant_status WHERE tenant_id = account_invitation.tenant_id),"
            + " 'ACTIVE') = 'ACTIVE'";

    private final JdbcTemplate jdbc;

    public JdbcAccountInvitationStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void save(InvitationRecord record) {
        jdbc.update(
                INSERT,
                record.id().toString(),
                record.digest(),
                record.tenant().toString(),
                record.loginName(),
                record.displayName(),
                rolesColumn(record.roles()),
                record.createdBy(),
                record.createdAt().toEpochMilli(),
                record.expiresAt().toEpochMilli());
    }

    @Override
    public Optional<InvitationRecord> find(String digest) {
        return jdbc.query(SELECT_BY_DIGEST, MAPPER, digest).stream().findFirst();
    }

    @Override
    public Optional<InvitationRecord> findById(UUID id, TenantId tenant) {
        return jdbc.query(SELECT_BY_ID, MAPPER, id.toString(), tenant.toString()).stream()
                .findFirst();
    }

    @Override
    public PageResult<InvitationRecord> pageInTenant(
            TenantId tenant, ResolvedScope scope, String callerId, PageRequest request) {
        ScopeSql scoped = ScopeSql.of(scope, callerId, "id", null);
        String predicate = " FROM account_invitation"
                + " WHERE tenant_id = ? AND accepted_at_epoch_millis IS NULL AND revoked_at_epoch_millis IS NULL"
                + " AND " + scoped.sql();
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        args.addAll(scoped.args());
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*)" + predicate,
                "SELECT " + COLUMNS + predicate + " ORDER BY created_at_epoch_millis DESC, id LIMIT ? OFFSET ?",
                MAPPER,
                request,
                args);
    }

    @Override
    public int revoke(UUID id, TenantId tenant, Instant now) {
        return jdbc.update(REVOKE, now.toEpochMilli(), id.toString(), tenant.toString());
    }

    @Override
    public int redeem(UUID id, String digest, Instant now) {
        return jdbc.update(REDEEM, now.toEpochMilli(), id.toString(), digest, now.toEpochMilli());
    }

    private static String rolesColumn(Set<Role> roles) {
        return roles.stream()
                .map(Enum::name)
                .sorted()
                .reduce((a, b) -> a + "," + b)
                .orElse("");
    }

    private static Set<Role> rolesOf(String column) {
        Set<Role> roles = new LinkedHashSet<>();
        for (String name : column.split(",")) {
            if (!name.isBlank()) {
                roles.add(Role.valueOf(name.trim()));
            }
        }
        return roles;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : Instant.ofEpochMilli(value);
    }

    private static final RowMapper<InvitationRecord> MAPPER = (rs, _) -> {
        return new InvitationRecord(
                UUID.fromString(rs.getString("id")),
                rs.getString("digest"),
                TenantId.parse(rs.getString("tenant_id")),
                rs.getString("login_name"),
                rs.getString("display_name"),
                rolesOf(rs.getString("roles")),
                rs.getString("created_by"),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
                Instant.ofEpochMilli(rs.getLong("expires_at_epoch_millis")),
                instant(rs, "accepted_at_epoch_millis"),
                instant(rs, "revoked_at_epoch_millis"));
    };
}

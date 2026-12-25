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
package com.lightningpom.identity.infra.jdbc.invite;

import com.lightningpom.core.invite.CrossTenantInvite;
import com.lightningpom.core.invite.CrossTenantInvite.InviteType;
import com.lightningpom.core.invite.CrossTenantInvite.OfferedSide;
import com.lightningpom.core.invite.CrossTenantInviteStore;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * JDBC persistence for cross-tenant invite codes. The plaintext token never reaches this class; every
 * lookup and update is keyed on the SHA-256 hex, and the redeeming update carries its whole guard in the
 * {@code WHERE} clause so the affected row count is the single source of truth for a lost race.
 */
public class JdbcCrossTenantInviteStore implements CrossTenantInviteStore {

    private static final String COLUMNS =
            "id, token_hash, invite_type, issuer_tenant_id, issuer_user_id, resource_id, offered_side, max_uses,"
                    + " used_count, expires_at_epoch_millis, revoked_at_epoch_millis, created_at_epoch_millis";

    private static final String INSERT =
            "INSERT INTO cross_tenant_invite (" + COLUMNS + ")" + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SELECT_BY_TOKEN_HASH =
            "SELECT " + COLUMNS + " FROM cross_tenant_invite WHERE token_hash = ?";

    /**
     * The atomic claim. Everything that can invalidate a code - revocation, expiry, exhausted uses - is a
     * predicate here rather than a check in Java first, so two concurrent redemptions cannot both pass.
     */
    private static final String REDEEM = "UPDATE cross_tenant_invite SET used_count = used_count + 1"
            + " WHERE id = ? AND revoked_at_epoch_millis IS NULL AND expires_at_epoch_millis > ?"
            + " AND used_count < max_uses";

    /** Scoped by the issuer tenant in the same statement: another tenant's id can never revoke this row. */
    private static final String REVOKE = "UPDATE cross_tenant_invite SET revoked_at_epoch_millis = ?"
            + " WHERE id = ? AND issuer_tenant_id = ? AND revoked_at_epoch_millis IS NULL";

    private static final String SELECT_BY_ISSUER = "SELECT " + COLUMNS
            + " FROM cross_tenant_invite WHERE issuer_tenant_id = ?"
            + " ORDER BY created_at_epoch_millis DESC, id LIMIT ? OFFSET ?";

    private static final String COUNT_BY_ISSUER = "SELECT COUNT(*) FROM cross_tenant_invite WHERE issuer_tenant_id = ?";

    private static final RowMapper<CrossTenantInvite> MAPPER = (row, _) -> map(row);

    private final JdbcTemplate jdbc;

    public JdbcCrossTenantInviteStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void create(CrossTenantInvite invite) {
        try {
            jdbc.update(
                    INSERT,
                    invite.id().toString(),
                    invite.tokenHash(),
                    invite.inviteType().name(),
                    invite.issuerTenantId().toString(),
                    invite.issuerUserId(),
                    invite.resourceId().toString(),
                    invite.offeredSide() == null ? null : invite.offeredSide().name(),
                    invite.maxUses(),
                    invite.usedCount(),
                    invite.expiresAt().toEpochMilli(),
                    invite.revokedAt() == null ? null : invite.revokedAt().toEpochMilli(),
                    invite.createdAt().toEpochMilli());
        } catch (DataAccessException conflict) {
            if (ConstraintViolations.isUniqueViolation(conflict)) {
                throw new IllegalStateException("invite token hash already present", conflict);
            }
            throw conflict;
        }
    }

    @Override
    public Optional<CrossTenantInvite> findByTokenHash(String hash) {
        return jdbc.query(SELECT_BY_TOKEN_HASH, MAPPER, hash).stream().findFirst();
    }

    @Override
    public int redeem(UUID id, UUID redeemerTenantId, String redeemerUserId, Instant now) {
        // redeemerTenantId and redeemerUserId are the audit identity of the claim; the row itself only moves
        // its counter, which is why they are deliberately not part of the statement's result.
        return jdbc.update(REDEEM, id.toString(), now.toEpochMilli());
    }

    @Override
    public int revoke(UUID id, UUID tenantId, Instant now) {
        return jdbc.update(REVOKE, now.toEpochMilli(), id.toString(), tenantId.toString());
    }

    @Override
    public List<CrossTenantInvite> listByIssuer(UUID tenantId, int limit, long offset) {
        return jdbc.query(SELECT_BY_ISSUER, MAPPER, tenantId.toString(), limit, offset);
    }

    @Override
    public int countByIssuer(UUID tenantId) {
        Integer count = jdbc.queryForObject(COUNT_BY_ISSUER, Integer.class, tenantId.toString());
        return count == null ? 0 : count;
    }

    private static CrossTenantInvite map(ResultSet row) throws SQLException {
        long revokedAt = row.getLong("revoked_at_epoch_millis");
        boolean revokedWasNull = row.wasNull();
        return new CrossTenantInvite(
                UUID.fromString(row.getString("id")),
                row.getString("token_hash"),
                InviteType.valueOf(row.getString("invite_type")),
                UUID.fromString(row.getString("issuer_tenant_id")),
                row.getString("issuer_user_id"),
                UUID.fromString(row.getString("resource_id")),
                row.getString("offered_side") == null ? null : OfferedSide.valueOf(row.getString("offered_side")),
                row.getInt("max_uses"),
                row.getInt("used_count"),
                Instant.ofEpochMilli(row.getLong("expires_at_epoch_millis")),
                revokedWasNull ? null : Instant.ofEpochMilli(revokedAt),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")));
    }
}

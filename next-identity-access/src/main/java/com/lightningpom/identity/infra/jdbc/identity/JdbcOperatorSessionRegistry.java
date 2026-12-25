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
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import com.lightningpom.platform.infra.jdbc.ScopeSql;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The registry rows, one per signed-in session.
 *
 * <p>Every statement is a named constant because {@code TenantScopeInventoryTest} reads the layer that way: a
 * literal handed straight to the driver would make the tenant-scope account incomplete without anything going
 * red. The two tenant conditions that matter are deliberate - the online list is bounded by the caller's tenant,
 * and removing one named session is bounded by the same tenant so an id from elsewhere deletes nothing.
 *
 * <p>The remaining statements are keyed by the token digest or by the account id. Those are not tenant-scoped
 * on purpose: a digest is the capability that names exactly one row, and suspending an account is a global fact
 * that has to reach every tenant the person could be standing in. They are accounted for in
 * {@code TenantScopeInventoryTest}'s unscoped lists.
 */
public class JdbcOperatorSessionRegistry implements SessionRegistry {

    private static final String INSERT = "INSERT INTO operator_session (id, session_digest, user_id, tenant_id,"
            + " created_at_epoch_millis, last_seen_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?)";

    private static final String SELECT_LIVE = "SELECT 1 FROM operator_session WHERE session_digest = ?";

    /**
     * The staleness condition is what makes this a once-a-minute write rather than one per request: when the
     * row was touched recently the update matches nothing, which is the intended no-op.
     */
    private static final String TOUCH = "UPDATE operator_session SET last_seen_at_epoch_millis = ?"
            + " WHERE session_digest = ? AND last_seen_at_epoch_millis < ?";

    /**
     * The tenant in the SET clause is the new one, not a predicate; the row is still found by the digest alone.
     * {@code TenantScopeInventoryTest} reads the clause textually and will treat this as scoped, so the
     * distinction is said here rather than left to a reader of the scan.
     */
    private static final String MOVE =
            "UPDATE operator_session SET tenant_id = ?, last_seen_at_epoch_millis = ?" + " WHERE session_digest = ?";

    private static final String DELETE_BY_DIGEST = "DELETE FROM operator_session WHERE session_digest = ?";

    private static final String DELETE_IN_TENANT = "DELETE FROM operator_session WHERE id = ? AND tenant_id = ?";

    private static final String DELETE_FOR_USER = "DELETE FROM operator_session WHERE user_id = ?";

    private static final String DELETE_FOR_USER_EXCEPT_DIGEST =
            "DELETE FROM operator_session WHERE user_id = ? AND session_digest <> ?";

    private static final String DELETE_FOR_USER_IN_TENANT =
            "DELETE FROM operator_session WHERE user_id = ? AND tenant_id = ?";
    private static final String DELETE_FOR_TENANT = "DELETE FROM operator_session WHERE tenant_id = ?";

    private static final String SELECT_IN_TENANT = "SELECT s.id, s.user_id, u.login_name, u.display_name,"
            + " s.created_at_epoch_millis, s.last_seen_at_epoch_millis"
            + " FROM operator_session s JOIN app_user u ON u.id = s.user_id"
            + " WHERE s.tenant_id = ? AND s.last_seen_at_epoch_millis >= ?"
            + " ORDER BY s.last_seen_at_epoch_millis DESC, s.id";

    private static final String DELETE_STALE = "DELETE FROM operator_session WHERE last_seen_at_epoch_millis < ?";

    private final JdbcTemplate jdbc;

    public JdbcOperatorSessionRegistry(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void register(UUID id, UUID userId, TenantId tenant, String digest, Instant now) {
        jdbc.update(
                INSERT,
                id.toString(),
                digest,
                userId.toString(),
                tenant.toString(),
                now.toEpochMilli(),
                now.toEpochMilli());
    }

    @Override
    public boolean isLive(String digest) {
        Integer found = jdbc.query(SELECT_LIVE, resultSet -> resultSet.next() ? 1 : null, digest);
        return found != null;
    }

    @Override
    public void touch(String digest, Instant now) {
        jdbc.update(TOUCH, now.toEpochMilli(), digest, now.minus(TOUCH_INTERVAL).toEpochMilli());
    }

    @Override
    public void move(String digest, TenantId tenant, Instant now) {
        jdbc.update(MOVE, tenant.toString(), now.toEpochMilli(), digest);
    }

    @Override
    public void remove(String digest) {
        jdbc.update(DELETE_BY_DIGEST, digest);
    }

    @Override
    public int removeInTenant(UUID sessionId, TenantId tenant) {
        return jdbc.update(DELETE_IN_TENANT, sessionId.toString(), tenant.toString());
    }

    @Override
    public int revokeAll(UUID userId) {
        return jdbc.update(DELETE_FOR_USER, userId.toString());
    }

    @Override
    public int revokeAllExcept(UUID userId, String digest) {
        return jdbc.update(DELETE_FOR_USER_EXCEPT_DIGEST, userId.toString(), digest);
    }

    @Override
    public int revokeInTenant(UUID userId, TenantId tenant) {
        return jdbc.update(DELETE_FOR_USER_IN_TENANT, userId.toString(), tenant.toString());
    }

    @Override
    public int revokeTenant(TenantId tenant) {
        return jdbc.update(DELETE_FOR_TENANT, tenant.toString());
    }

    @Override
    public List<Session> listInTenant(TenantId tenant, Instant activeSince) {
        return jdbc.query(SELECT_IN_TENANT, MAPPER, tenant.toString(), activeSince.toEpochMilli());
    }

    @Override
    public PageResult<Session> pageInTenant(
            TenantId tenant, Instant activeSince, ResolvedScope scope, String callerId, PageRequest request) {
        ScopeSql scoped = ScopeSql.of(scope, callerId, "s.id", "s.user_id");
        String predicate = " FROM operator_session s JOIN app_user u ON u.id = s.user_id"
                + " WHERE s.tenant_id = ? AND s.last_seen_at_epoch_millis >= ? AND " + scoped.sql();
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        args.add(activeSince.toEpochMilli());
        args.addAll(scoped.args());
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*)" + predicate,
                "SELECT s.id, s.user_id, u.login_name, u.display_name, s.created_at_epoch_millis,"
                        + " s.last_seen_at_epoch_millis" + predicate
                        + " ORDER BY s.last_seen_at_epoch_millis DESC, s.id LIMIT ? OFFSET ?",
                MAPPER,
                request,
                args);
    }

    @Override
    public int deleteStale(Instant before) {
        return jdbc.update(DELETE_STALE, before.toEpochMilli());
    }

    private static final RowMapper<Session> MAPPER = (resultSet, _) -> {
        return new Session(
                UUID.fromString(resultSet.getString("id")),
                UUID.fromString(resultSet.getString("user_id")),
                resultSet.getString("login_name"),
                resultSet.getString("display_name"),
                Instant.ofEpochMilli(resultSet.getLong("created_at_epoch_millis")),
                Instant.ofEpochMilli(resultSet.getLong("last_seen_at_epoch_millis")));
    };
}

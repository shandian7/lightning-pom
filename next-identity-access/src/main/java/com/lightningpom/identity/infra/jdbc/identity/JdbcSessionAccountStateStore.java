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

import com.lightningpom.core.identity.SessionAccountState;
import com.lightningpom.core.identity.SessionAccountStateStore;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The request-level account state in one statement: the live session row joined with the account facts the two
 * gates behind it read.
 *
 * <p>{@code operator_session} is the driver of the join because the digest is the capability the request presents;
 * the account and registration rows are attached with {@code LEFT JOIN}s so a session that outlived one of them
 * is still an answer about that session. Missing account facts are therefore distinguishable from a missing
 * session, which is the difference between "signed out" (the filter revokes) and "the account this session names
 * is gone" (the gates refuse conservatively).
 *
 * <p>The statement is a named constant because {@code TenantScopeInventoryTest} reads this layer that way: it is
 * a read whose scope is the digest and the account id, taken before any tenant is chosen, and it is listed there
 * with that reason rather than passing as an unscoped statement nobody accounted for.
 *
 * <p>One statement, not one per fact. The row count is bounded by the digest's unique index and the
 * registration's primary key, so the joins cannot multiply the answer.
 */
public class JdbcSessionAccountStateStore implements SessionAccountStateStore {

    private static final String SELECT_LIVE_SESSION = "SELECT s.user_id, s.last_seen_at_epoch_millis,"
            + " u.id AS account_id, u.password_change_required,"
            + " f.user_id AS mfa_user_id, f.confirmed_at_epoch_millis"
            + " FROM operator_session s"
            + " LEFT JOIN app_user u ON u.id = s.user_id"
            + " LEFT JOIN app_user_mfa f ON f.user_id = s.user_id"
            + " WHERE s.session_digest = ? AND s.user_id = ?";

    private final JdbcTemplate jdbc;

    public JdbcSessionAccountStateStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<SessionAccountState> findForSession(String sessionDigest, UUID userId) {
        return jdbc.query(SELECT_LIVE_SESSION, MAPPER, sessionDigest, userId.toString()).stream()
                .findFirst();
    }

    private static final RowMapper<SessionAccountState> MAPPER = (resultSet, _) -> {
        String accountId = resultSet.getString("account_id");
        boolean accountPresent = accountId != null;
        String mfaUserId = resultSet.getString("mfa_user_id");
        long confirmedAt = resultSet.getLong("confirmed_at_epoch_millis");
        boolean confirmed = !resultSet.wasNull();
        boolean mfaPresent = accountPresent && mfaUserId != null;
        return new SessionAccountState(
                UUID.fromString(resultSet.getString("user_id")),
                accountPresent,
                accountPresent && resultSet.getBoolean("password_change_required"),
                mfaPresent && confirmed,
                mfaPresent && !confirmed,
                Instant.ofEpochMilli(resultSet.getLong("last_seen_at_epoch_millis")));
    };
}

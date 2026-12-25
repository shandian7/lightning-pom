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

import com.lightningpom.core.port.OidcIdentityStore;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The binding between an external subject and a local account.
 *
 * <p>Every statement is a named constant because {@code TenantScopeInventoryTest} accounts for the unscoped ones
 * by name: the table is global like {@code app_user}, and a literal handed straight to the driver would make that
 * account incomplete without anything going red.
 *
 * <p>{@link #bindIfAbsent} lets the engine decide the race. Both unique rules - one subject, and one subject per
 * account and issuer - are enforced by the schema, so a concurrent first sign-in either writes one row or is told
 * no; the caller reads the row back and distinguishes "the other writer bound the same person" from a conflict.
 */
public class JdbcOidcIdentityStore implements OidcIdentityStore {

    private static final String SELECT_USER_ID = "SELECT user_id FROM app_user_oidc WHERE issuer = ? AND subject = ?";

    private static final String INSERT = "INSERT INTO app_user_oidc (user_id, issuer, subject, email,"
            + " created_at_epoch_millis, last_login_at_epoch_millis) VALUES (?, ?, ?, ?, ?, NULL)";

    /**
     * The email is refreshed only when the issuer supplied one: a second sign-in without an email claim should not
     * erase the value the first one recorded, and this column is evidence rather than a matching input.
     */
    private static final String RECORD_LOGIN = "UPDATE app_user_oidc SET email = COALESCE(?, email),"
            + " last_login_at_epoch_millis = ? WHERE issuer = ? AND subject = ?";

    /**
     * Scoped by account <em>and</em> issuer: an account has at most one subject per issuer (V32's unique index),
     * so "unbind this issuer" is one row or none and can never reach a second person.
     */
    private static final String UNBIND = "DELETE FROM app_user_oidc WHERE user_id = ? AND issuer = ?";

    private final JdbcTemplate jdbc;

    public JdbcOidcIdentityStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<UUID> findUserId(String issuer, String subject) {
        return jdbc.query(
                SELECT_USER_ID,
                resultSet -> resultSet.next()
                        ? Optional.of(UUID.fromString(resultSet.getString("user_id")))
                        : Optional.empty(),
                issuer,
                subject);
    }

    @Override
    public boolean bindIfAbsent(UUID userId, String issuer, String subject, String email, Instant at) {
        try {
            return jdbc.update(INSERT, userId.toString(), issuer, subject, email, at.toEpochMilli()) > 0;
        } catch (DataAccessException refused) {
            if (ConstraintViolations.isUniqueViolation(refused)) {
                return false;
            }
            throw refused;
        }
    }

    @Override
    public void recordLogin(UUID userId, String issuer, String subject, String email, Instant at) {
        jdbc.update(RECORD_LOGIN, email, at.toEpochMilli(), issuer, subject);
    }

    @Override
    public boolean unbind(UUID userId, String issuer) {
        return jdbc.update(UNBIND, userId.toString(), issuer) > 0;
    }
}

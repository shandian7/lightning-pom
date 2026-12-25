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

import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The TOTP registration row, keyed by account id.
 *
 * <p>Every statement is a named constant because {@code TenantScopeInventoryTest} accounts for the unscoped
 * statements by name: the table is global like {@code app_user}, and a literal handed straight to the driver
 * would make that account incomplete without anything going red.
 *
 * <p>Enrollment changes are conditional updates rather than read-then-write upserts. The sealed secret is an
 * opaque revision, so a stale activation cannot confirm a replacement and a late begin cannot clear confirmation.
 */
public class JdbcMfaStore implements MfaStore {

    private static final String SELECT =
            "SELECT secret_ciphertext, confirmed_at_epoch_millis, last_used_step FROM app_user_mfa WHERE user_id = ?";

    private static final String INSERT_PENDING = "INSERT INTO app_user_mfa (user_id, secret_ciphertext,"
            + " confirmed_at_epoch_millis, last_used_step, created_at_epoch_millis, updated_at_epoch_millis)"
            + " VALUES (?, ?, NULL, 0, ?, ?)";

    private static final String UPDATE_PENDING = "UPDATE app_user_mfa SET secret_ciphertext = ?,"
            + " confirmed_at_epoch_millis = NULL, last_used_step = 0, updated_at_epoch_millis = ?"
            + " WHERE user_id = ? AND secret_ciphertext = ? AND confirmed_at_epoch_millis IS NULL";

    private static final String CONFIRM = "UPDATE app_user_mfa SET confirmed_at_epoch_millis = ?,"
            + " last_used_step = ?, updated_at_epoch_millis = ?"
            + " WHERE user_id = ? AND secret_ciphertext = ? AND confirmed_at_epoch_millis IS NULL";

    private static final String CONSUME_STEP = "UPDATE app_user_mfa SET last_used_step = ?,"
            + " updated_at_epoch_millis = ? WHERE user_id = ? AND secret_ciphertext = ?"
            + " AND confirmed_at_epoch_millis IS NOT NULL AND last_used_step < ?";

    private static final String DELETE_IF_MATCHES = "DELETE FROM app_user_mfa WHERE user_id = ?"
            + " AND secret_ciphertext = ? AND confirmed_at_epoch_millis IS NOT NULL";

    private static final String DELETE = "DELETE FROM app_user_mfa WHERE user_id = ?";

    private final JdbcTemplate jdbc;

    public JdbcMfaStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<MfaRecord> find(UUID userId) {
        return jdbc.query(SELECT, MAPPER, userId.toString()).stream().findFirst();
    }

    @Override
    public boolean savePending(UUID userId, String ciphertext, Optional<String> expectedCiphertext, Instant at) {
        if (expectedCiphertext.isEmpty()) {
            try {
                jdbc.update(INSERT_PENDING, userId.toString(), ciphertext, at.toEpochMilli(), at.toEpochMilli());
                return true;
            } catch (DataAccessException failure) {
                if (ConstraintViolations.isUniqueViolation(failure)) {
                    return false;
                }
                throw failure;
            }
        }
        return jdbc.update(UPDATE_PENDING, ciphertext, at.toEpochMilli(), userId.toString(), expectedCiphertext.get())
                > 0;
    }

    @Override
    public boolean confirm(UUID userId, String expectedCiphertext, long step, Instant at) {
        return jdbc.update(CONFIRM, at.toEpochMilli(), step, at.toEpochMilli(), userId.toString(), expectedCiphertext)
                > 0;
    }

    @Override
    public boolean consumeStep(UUID userId, String expectedCiphertext, long step, Instant at) {
        return jdbc.update(CONSUME_STEP, step, at.toEpochMilli(), userId.toString(), expectedCiphertext, step) > 0;
    }

    @Override
    public boolean deleteIfMatches(UUID userId, String expectedCiphertext) {
        return jdbc.update(DELETE_IF_MATCHES, userId.toString(), expectedCiphertext) > 0;
    }

    @Override
    public boolean delete(UUID userId) {
        return jdbc.update(DELETE, userId.toString()) > 0;
    }

    private static final RowMapper<MfaRecord> MAPPER = (resultSet, _) -> {
        long confirmed = resultSet.getLong("confirmed_at_epoch_millis");
        Instant confirmedAt = resultSet.wasNull() ? null : Instant.ofEpochMilli(confirmed);
        return new MfaRecord(
                resultSet.getString("secret_ciphertext"), confirmedAt, resultSet.getLong("last_used_step"));
    };
}

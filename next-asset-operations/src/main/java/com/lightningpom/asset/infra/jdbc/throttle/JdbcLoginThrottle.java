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
package com.lightningpom.asset.infra.jdbc.throttle;

import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The clustered throttle: counters in the shared database, because several control-plane instances have
 * to agree about whether an address has spent its attempts.
 *
 * <p>Admission is one short transaction per key. A guard row is the serialization point; the failure count,
 * prune and insert then happen under that same lock. Password hashing and TOTP verification never hold it.
 *
 * <p>The fleet-wide sweep is throttled because it runs on the unauthenticated path. The per-key prune answers
 * the key currently being tried; the indexed global sweep retires rows and guard keys that will never write
 * again without making every guess pay for a full-table scan.
 */
public final class JdbcLoginThrottle implements LoginThrottle {

    private static final String INSERT_FAILURE =
            "INSERT INTO login_failure (throttle_key, failed_at_epoch_millis) VALUES (?, ?)";

    private static final String DELETE_EXPIRED =
            "DELETE FROM login_failure WHERE throttle_key = ? AND failed_at_epoch_millis < ?";

    private static final String DELETE_EXPIRED_ANYWHERE = "DELETE FROM login_failure WHERE failed_at_epoch_millis < ?";

    private static final String COUNT_WINDOW =
            "SELECT COUNT(*) FROM login_failure WHERE throttle_key = ? AND failed_at_epoch_millis >= ?";

    private static final String DELETE_RESERVATION = "DELETE FROM login_failure WHERE id = ? AND throttle_key = ?";

    private static final String CLEAR_THROUGH = "DELETE FROM login_failure WHERE throttle_key = ? AND id <= ?";

    private static final String UPSERT_GUARD_MYSQL = "INSERT INTO login_throttle_state (throttle_key,"
            + " last_seen_at_epoch_millis) VALUES (?, ?) ON DUPLICATE KEY UPDATE"
            + " last_seen_at_epoch_millis = VALUES(last_seen_at_epoch_millis)";

    private static final String UPSERT_GUARD_SQLITE = "INSERT INTO login_throttle_state (throttle_key,"
            + " last_seen_at_epoch_millis) VALUES (?, ?) ON CONFLICT (throttle_key) DO UPDATE SET"
            + " last_seen_at_epoch_millis = excluded.last_seen_at_epoch_millis";

    private static final String DELETE_EXPIRED_GUARDS =
            "DELETE FROM login_throttle_state WHERE last_seen_at_epoch_millis < ?";

    /** How many admitted attempts between fleet-wide sweeps of expired failures and guard rows. */
    public static final int SWEEP_EVERY = 64;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final String upsertGuard;
    private final AtomicInteger attemptsUntilSweep = new AtomicInteger(SWEEP_EVERY);

    public JdbcLoginThrottle(JdbcTemplate jdbc, TransactionTemplate transactions, DatabaseVendor vendor) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.upsertGuard = switch (vendor) {
            case MYSQL -> UPSERT_GUARD_MYSQL;
            // PostgreSQL spells the conflict update the same way SQLite does - EXCLUDED carries the proposed
            // row - so the statement is shared rather than duplicated.
            case SQLITE, POSTGRESQL -> UPSERT_GUARD_SQLITE;
        };
    }

    @Override
    public AttemptReservation tryAcquire(String key, Instant at, int maxFailures, Duration window) {
        return transactions.execute(status -> {
            jdbc.update(upsertGuard, key, at.toEpochMilli());
            jdbc.update(DELETE_EXPIRED, key, at.minus(window).toEpochMilli());
            Integer counted = jdbc.queryForObject(
                    COUNT_WINDOW, Integer.class, key, at.minus(window).toEpochMilli());
            if (counted != null && counted >= maxFailures) {
                return null;
            }
            long sequence = insertFailure(key, at.toEpochMilli());
            sweepIfDue(at);
            return new AttemptReservation(key, sequence);
        });
    }

    @Override
    public void release(AttemptReservation reservation) {
        jdbc.update(DELETE_RESERVATION, reservation.sequence(), reservation.key());
    }

    @Override
    public void clearOnSuccess(AttemptReservation reservation) {
        jdbc.update(CLEAR_THROUGH, reservation.key(), reservation.sequence());
    }

    private long insertFailure(String key, long at) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(
                connection -> {
                    PreparedStatement statement = connection.prepareStatement(INSERT_FAILURE, new String[] {"id"});
                    try {
                        statement.setString(1, key);
                        statement.setLong(2, at);
                        return statement;
                    } catch (SQLException | RuntimeException failure) {
                        try {
                            statement.close();
                        } catch (SQLException closeFailure) {
                            failure.addSuppressed(closeFailure);
                        }
                        throw failure;
                    }
                },
                keys);
        Number generated = keys.getKey();
        if (generated == null) {
            throw new IllegalStateException("the login-throttle insert returned no generated id");
        }
        return generated.longValue();
    }

    private void sweepIfDue(Instant at) {
        if (attemptsUntilSweep.decrementAndGet() <= 0) {
            attemptsUntilSweep.set(SWEEP_EVERY);
            long expiredBefore = at.minus(LoginThrottle.ACCOUNT_WINDOW).toEpochMilli();
            jdbc.update(DELETE_EXPIRED_ANYWHERE, expiredBefore);
            jdbc.update(DELETE_EXPIRED_GUARDS, expiredBefore);
        }
    }
}

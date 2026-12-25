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
package com.lightningpom.identity.infra.jdbc.throttle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.lightningpom.asset.infra.jdbc.throttle.JdbcLoginThrottle;
import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.identity.tck.LoginThrottleTck;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The clustered adapter, exercised through the same suite as the in-memory one, so the two deliveries
 * cannot drift apart on when they decide to block someone.
 */
class JdbcLoginThrottleTckTest extends LoginThrottleTck {

    @TempDir
    static Path dir;

    static SqliteFixture fixture;

    @BeforeAll
    static void migrate() {
        fixture = new SqliteFixture(dir.resolve("throttle.db"));
    }

    @AfterAll
    static void close() {
        fixture.close();
    }

    @Override
    protected LoginThrottle freshThrottle() {
        fixture.jdbc().update("DELETE FROM login_failure");
        fixture.jdbc().update("DELETE FROM login_throttle_state");
        return new IdentityLoginThrottleAdapter(new JdbcLoginThrottle(
                fixture.jdbc(),
                new TransactionTemplate(new DataSourceTransactionManager(fixture.dataSource())),
                DatabaseVendor.SQLITE));
    }

    /**
     * The growth the per-key prune cannot touch: a key nobody logs in as never gets the successful clear, so
     * the only thing that ever removes its rows is a later failure's fleet-wide sweep - which now runs every
     * {@link JdbcLoginThrottle#SWEEP_EVERY} failures instead of on every failure, because the sweep is part of
     * the price an unauthenticated attacker pays per request. This is the adapter's own test because the port
     * interface cannot express what the table is doing to the disk; it watches the cadence through the table's
     * contents: failures short of the cadence leave the fifty expired rows standing, the cadence failure
     * sweeps them, and the sweep's own author's rows stay.
     */
    @Test
    void theSweepRunsEveryNthFailureAndRetiresTheExpiredRowsOfKeysThatWillNeverWriteAgain() {
        LoginThrottle throttle = freshThrottle();
        // The litter is already on disk - a spray from before this instance started counting - so the
        // cadence below is the throttle's own, undiluted by the writes that made the rows.
        for (int i = 0; i < 50; i++) {
            fixture.jdbc()
                    .update(
                            "INSERT INTO login_failure (throttle_key, failed_at_epoch_millis) VALUES (?, ?)",
                            "guesser-" + i,
                            BASE_INSTANT.toEpochMilli());
        }
        assertEquals(50, rows());

        Instant anHourAndASecondLater =
                BASE_INSTANT.plus(LoginThrottle.ACCOUNT_WINDOW).plusSeconds(1);
        for (int i = 0; i < JdbcLoginThrottle.SWEEP_EVERY - 1; i++) {
            admit(throttle, "someone-real", anHourAndASecondLater.plusMillis(i));
        }
        assertEquals(
                50 + JdbcLoginThrottle.SWEEP_EVERY - 1,
                rows(),
                "the sweep is throttled, so the expired rows survive failures that have not"
                        + " reached the cadence yet");

        admit(throttle, "someone-real", anHourAndASecondLater.plusMillis(JdbcLoginThrottle.SWEEP_EVERY));
        assertEquals(
                JdbcLoginThrottle.SWEEP_EVERY,
                rows(),
                "the cadence failure pays for the sweep, and the fifty expired rows belonged to"
                        + " keys that will never write again");
    }

    private int rows() {
        Integer counted = fixture.jdbc().queryForObject("SELECT COUNT(*) FROM login_failure", Integer.class);
        return counted == null ? 0 : counted;
    }

    private static void admit(LoginThrottle throttle, String key, Instant at) {
        assertNotNull(throttle.tryAcquire(key, at, Integer.MAX_VALUE, LoginThrottle.ACCOUNT_WINDOW));
    }
}

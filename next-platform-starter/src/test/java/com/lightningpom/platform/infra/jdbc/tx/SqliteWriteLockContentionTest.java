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
package com.lightningpom.platform.infra.jdbc.tx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.audit.JdbcAuditRecorder;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/**
 * The retry rule against a database that really does refuse the write, not against a fake that says it would.
 *
 * <p>{@code RetryingUnitOfWorkTest} pins the classification - a conflict is repeated, anything else is not - by
 * throwing the exceptions a driver would throw. What it cannot show is that the driver throws them: SQLite
 * reports a held writer lock as an error code, Spring turns that code into a {@code DataAccessException}, and
 * whether {@code ConstraintViolations.isRetryableContention} recognises it is a fact about two libraries meeting,
 * not about this repository's own reasoning. The same shape is why the audit recorder's javadoc cites measured
 * deadlock counts instead of a guess.
 *
 * <p>Two connections, one writer. The holder takes the write lock and keeps it across the append's first
 * attempts; the append is expected to lose, be repeated, and land once the holder commits - and the assertion
 * is that the event is there exactly once, with its chain link intact. The second case holds the lock past the
 * budget and expects the failure to surface rather than hang, and the third proves on the same real database
 * that a grammar error is <em>not</em> treated as contention, because repeating a broken statement twelve times
 * is how one error becomes ten.
 *
 * <p>Deliberately no threads racing to write: SQLite has one writer, so a race here would only measure the
 * scheduler. MySQL is where two writers genuinely overlap, and {@code MysqlLockContentionTest} is that reading.
 */
class SqliteWriteLockContentionTest {

    private static final Instant AT = Instant.parse("2026-12-03T00:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    /**
     * A short busy timeout is the point: with SQLite's default the first attempt would simply wait out the
     * lock, the retry would never run, and the test would pass while proving nothing about retries.
     */
    private static final int BUSY_TIMEOUT_MILLIS = 40;

    @Test
    void theStandalonePragmaDefaultsReachARealConnection(@TempDir Path dir) throws Exception {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:sqlite:" + dir.resolve("pragma-defaults.db"));
        config.setMaximumPoolSize(1);
        config.setConnectionInitSql("PRAGMA journal_mode = WAL");
        config.addDataSourceProperty("busy_timeout", "4321");
        config.addDataSourceProperty("synchronous", "NORMAL");
        try (HikariDataSource dataSource = new HikariDataSource(config);
                Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            assertEquals("wal", pragma(statement, "PRAGMA journal_mode"));
            assertEquals("1", pragma(statement, "PRAGMA synchronous"), "NORMAL is SQLite's synchronous level 1");
            assertEquals("4321", pragma(statement, "PRAGMA busy_timeout"));
        }
    }

    @Test
    void anAppendThatLosesTheWriteLockLandsOnceTheOtherWriterCommits(@TempDir Path dir) throws Exception {
        try (HikariDataSource dataSource = sqlite(dir.resolve("lock-waits.db"))) {
            JdbcTemplate jdbc = migrate(dataSource);
            JdbcAuditRecorder recorder = new JdbcAuditRecorder(jdbc, DatabaseVendor.SQLITE);
            UnitOfWork retrying = retrying(dataSource);

            Thread holder = holdTheWriteLock(dataSource, 150);
            AtomicInteger attempts = new AtomicInteger();
            retrying.run(() -> {
                attempts.incrementAndGet();
                recorder.append(AuditEvent.of(TENANT, "system", "agent.file.write", "probe", "held", AT));
                return null;
            });
            holder.join(TimeUnit.SECONDS.toMillis(5));

            assertTrue(
                    attempts.get() >= 2,
                    "the append succeeded on attempt " + attempts.get()
                            + " - the lock was never held across it, so the retry path was not exercised");
            List<AuditChainEntry> chain = recorder.chainAfter(TENANT, 0, 10);
            assertEquals(1, chain.size(), "the event has to land exactly once, not once per attempt");
            assertTrue(
                    AuditChain.firstViolation(chain).isEmpty(),
                    "the retried append left a broken chain link behind: " + chain);
        }
    }

    @Test
    void anAppendGivesUpWhenTheLockOutlastsTheRetryBudget(@TempDir Path dir) throws Exception {
        try (HikariDataSource dataSource = sqlite(dir.resolve("lock-outlasts.db"))) {
            JdbcTemplate jdbc = migrate(dataSource);
            JdbcAuditRecorder recorder = new JdbcAuditRecorder(jdbc, DatabaseVendor.SQLITE);
            UnitOfWork retrying = retrying(dataSource);

            Thread holder = holdTheWriteLock(dataSource, 1_200);
            AtomicInteger attempts = new AtomicInteger();
            DataAccessException failure = assertThrows(
                    DataAccessException.class,
                    () -> retrying.run(() -> {
                        attempts.incrementAndGet();
                        recorder.append(AuditEvent.of(TENANT, "system", "agent.file.write", "probe", "never", AT));
                        return null;
                    }));
            holder.join(TimeUnit.SECONDS.toMillis(6));

            assertEquals(
                    RetryingUnitOfWork.MAX_ATTEMPTS,
                    attempts.get(),
                    "the budget is " + RetryingUnitOfWork.MAX_ATTEMPTS + " attempts; the run made " + attempts.get()
                            + " and reported " + failure);
            assertTrue(
                    ConstraintViolations.isRetryableContention(failure),
                    "the failure the budget ran out on has to be the contention itself, not something else: "
                            + failure);
            assertEquals(0, recorder.chainAfter(TENANT, 0, 10).size(), "a refused append must not leave an event");
        }
    }

    @Test
    void aGrammarErrorIsNotRetriedOnTheRealDatabase(@TempDir Path dir) throws Exception {
        try (HikariDataSource dataSource = sqlite(dir.resolve("not-contention.db"))) {
            JdbcTemplate jdbc = migrate(dataSource);
            UnitOfWork retrying = retrying(dataSource);

            AtomicInteger attempts = new AtomicInteger();
            DataAccessException failure = assertThrows(
                    DataAccessException.class,
                    () -> retrying.run(() -> {
                        attempts.incrementAndGet();
                        return jdbc.update("INSERT INTO no_such_table (id) VALUES (1)");
                    }));

            assertEquals(
                    1,
                    attempts.get(),
                    "SQLite's 'no such table' arrived as a contention failure - the classification is reading"
                            + " the code and not the meaning: " + failure);
            assertTrue(
                    !ConstraintViolations.isRetryableContention(failure),
                    "a missing table is not a lost race: " + failure);
        }
    }

    /**
     * Holds SQLite's single write lock on its own connection. The holder writes to a table of its own so the
     * tenant chain stays as the append left it, and it commits from its own thread because the lock is a fact
     * about this connection, not about the caller.
     */
    private static Thread holdTheWriteLock(HikariDataSource dataSource, long holdMillis) throws Exception {
        CountDownLatch held = new CountDownLatch(1);
        Thread holder = Thread.ofPlatform().name("sqlite-lock-holder", 0).start(() -> {
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                try (Statement statement = connection.createStatement()) {
                    statement.executeUpdate(
                            "CREATE TABLE IF NOT EXISTS lock_probe (id INTEGER PRIMARY KEY, note TEXT)");
                    statement.executeUpdate("INSERT INTO lock_probe (id, note) VALUES (1, 'held')");
                }
                held.countDown();
                Thread.sleep(holdMillis);
                connection.commit();
            } catch (Exception e) {
                throw new IllegalStateException("the lock holder failed", e);
            }
        });
        assertTrue(held.await(5, TimeUnit.SECONDS), "the holder never took the write lock");
        return holder;
    }

    private static UnitOfWork retrying(HikariDataSource dataSource) {
        return new RetryingUnitOfWork(new SpringUnitOfWork(new DataSourceTransactionManager(dataSource)));
    }

    private static HikariDataSource sqlite(Path database) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:sqlite:" + database + "?busy_timeout=" + BUSY_TIMEOUT_MILLIS);
        // One for the holder, one for the retried transaction; a larger pool would only add idle connections.
        config.setMaximumPoolSize(2);
        return new HikariDataSource(config);
    }

    private static String pragma(Statement statement, String query) throws Exception {
        try (var row = statement.executeQuery(query)) {
            assertTrue(row.next(), query + " returned no row");
            return row.getString(1);
        }
    }

    private static JdbcTemplate migrate(HikariDataSource dataSource) {
        new FlywayMigrator(dataSource);
        return new JdbcTemplate(dataSource);
    }
}

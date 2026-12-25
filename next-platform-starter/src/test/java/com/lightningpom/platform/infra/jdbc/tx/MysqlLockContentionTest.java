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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.audit.JdbcAuditRecorder;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/**
 * What the retry rules look like on the engine the cluster ships on, where two writers really do overlap.
 *
 * <p>The unit test proves the classification against exceptions a driver <em>would</em> throw, and the SQLite
 * suite proves it against a lock that is genuinely held; neither can produce the two shapes only InnoDB has.
 * A row lock wait is a writer queued behind another writer's uncommitted update, reported as 1205 once
 * {@code innodb_lock_wait_timeout} expires; a deadlock is two transactions each holding what the other wants,
 * reported as 1213. Both are transient, both are what a hash chain under concurrent operators looks like, and
 * both are one retry away from completing - the claim {@code RetryingUnitOfWork}'s javadoc makes from earlier
 * measurements, and the one this class makes from a run.
 *
 * <p>The third case is the measurement itself rather than a mechanism: eight writers appending to one tenant's
 * chain through the retry wrapper, and the assertion that every event is there once, numbered without a hole.
 *
 * <p>Each case opens its own small pool and closes it. The observations are about connections - who holds a
 * lock, who is queued behind it - so a pool shared across cases would let one case's leftovers decide another's
 * outcome, which is exactly the coupling these tests exist to rule out.
 */
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class MysqlLockContentionTest {

    private static final Instant AT = Instant.parse("2026-12-03T00:00:00Z");

    /** Fixed probe identities: the shared server keeps rows between runs, so the names have to be obvious. */
    private static final TenantId LEFT = TenantId.parse("00000000-0000-0000-0000-0000000000a1");

    private static final TenantId RIGHT = TenantId.parse("00000000-0000-0000-0000-0000000000a2");

    /**
     * V163 made {@code (service, tenant_id)} the primary key of {@code chain_head}. Every probe statement below
     * names the service too: a bare {@code WHERE tenant_id = ?} scans the whole primary index and locks every
     * tenant's head row under InnoDB's REPEATABLE READ, which turns two independent writers into a queue on
     * whichever row the scan meets first instead of the row lock this suite exists to measure.
     */
    private static final String SERVICE = "control-plane";

    @BeforeAll
    static void migrate() {
        try (HikariDataSource dataSource = pool()) {
            new FlywayMigrator(dataSource);
        }
    }

    /** A chain at zero for both probe tenants: every case counts from the same place, whatever ran before it. */
    private static void reseat(JdbcTemplate jdbc) {
        for (TenantId tenant : List.of(LEFT, RIGHT)) {
            jdbc.update("DELETE FROM audit_outbox WHERE service = ? AND tenant_id = ?", SERVICE, tenant.toString());
            jdbc.update("DELETE FROM audit_event WHERE tenant_id = ?", tenant.toString());
            jdbc.update("DELETE FROM chain_head WHERE service = ? AND tenant_id = ?", SERVICE, tenant.toString());
            jdbc.update(
                    "INSERT INTO chain_head (service, tenant_id, seq, last_hash) VALUES (?, ?, 0, ?)",
                    SERVICE,
                    tenant.toString(),
                    AuditChain.GENESIS);
        }
    }

    /**
     * A writer queued behind another writer's uncommitted row update, retried once the holder commits.
     *
     * <p>{@code innodb_lock_wait_timeout} is lowered to one second on the waiting transaction so the first
     * attempt fails inside the test instead of after the server's fifty-second default, and the holder keeps the
     * row for half again as long - a retry that never had a reason to happen would make the assertion vacuous.
     */
    @Test
    void aRowLockWaitIsRepeatedOnceTheOtherWriterCommits() throws Exception {
        try (HikariDataSource dataSource = pool()) {
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            reseat(jdbc);
            Recording retried = new Recording();
            UnitOfWork retrying = new RetryingUnitOfWork(retried.inside(dataSource));

            CountDownLatch held = new CountDownLatch(1);
            Thread holder = Thread.ofPlatform().name("mysql-row-lock-holder", 0).start(() -> {
                try (Connection connection = dataSource.getConnection()) {
                    connection.setAutoCommit(false);
                    try (Statement statement = connection.createStatement();
                            ResultSet rows = statement.executeQuery("SELECT seq FROM chain_head WHERE service = '"
                                    + SERVICE + "' AND tenant_id = '" + LEFT + "' FOR UPDATE")) {
                        if (!rows.next()) {
                            throw new IllegalStateException("the probe tenant has no head row to lock");
                        }
                    }
                    held.countDown();
                    Thread.sleep(1_500);
                    connection.commit();
                } catch (Exception e) {
                    throw new IllegalStateException("the lock holder failed", e);
                }
            });
            assertTrue(held.await(5, TimeUnit.SECONDS), "the holder never took the row lock");

            AtomicInteger attempts = new AtomicInteger();
            retrying.run(() -> {
                attempts.incrementAndGet();
                jdbc.execute("SET SESSION innodb_lock_wait_timeout = 1");
                return jdbc.update(
                        "UPDATE chain_head SET seq = seq + 1 WHERE service = '" + SERVICE + "' AND tenant_id = ?",
                        LEFT.toString());
            });
            holder.join(TimeUnit.SECONDS.toMillis(5));

            assertTrue(
                    retried.failures().contains(1205),
                    "the first attempt was expected to time out on the row lock (1205); the run reported "
                            + retried.failures());
            assertEquals(2, attempts.get(), "one timeout, then the commit let the second attempt through");
            assertEquals(
                    1L,
                    jdbc.queryForObject(
                            "SELECT seq FROM chain_head WHERE service = '" + SERVICE + "' AND tenant_id = ?",
                            Long.class,
                            LEFT.toString()),
                    "the increment has to land exactly once, not once per attempt");
        }
    }

    /**
     * Two transactions taking the same two rows in opposite order: InnoDB detects the cycle, kills one with
     * 1213, and the retry completes it. Both increments must end up on the rows - a deadlock "handled" by
     * dropping one of the two writes is the failure this case exists to catch.
     */
    @Test
    void aDeadlockIsRepeatedAndBothTransactionsComplete() throws Exception {
        try (HikariDataSource dataSource = pool()) {
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            reseat(jdbc);
            Recording leftFailures = new Recording();
            Recording rightFailures = new Recording();
            UnitOfWork left = new RetryingUnitOfWork(leftFailures.inside(dataSource));
            UnitOfWork right = new RetryingUnitOfWork(rightFailures.inside(dataSource));
            CyclicBarrier gate = new CyclicBarrier(2);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            AtomicInteger leftAttempts = new AtomicInteger();
            AtomicInteger rightAttempts = new AtomicInteger();
            try {
                Future<?> first = pool.submit(() -> left.run(() -> {
                    jdbc.execute("SET SESSION innodb_lock_wait_timeout = 5");
                    jdbc.update(
                            "UPDATE chain_head SET seq = seq + 1 WHERE service = '" + SERVICE + "' AND tenant_id = ?",
                            LEFT.toString());
                    // The gate is a one-shot meeting, not a property of the work: the retry after a deadlock
                    // arrives alone, and waiting again would turn the loser's retry into a second timeout.
                    if (leftAttempts.incrementAndGet() == 1) {
                        arrive(gate);
                    }
                    return jdbc.update(
                            "UPDATE chain_head SET seq = seq + 1 WHERE service = '" + SERVICE + "' AND tenant_id = ?",
                            RIGHT.toString());
                }));
                Future<?> second = pool.submit(() -> right.run(() -> {
                    jdbc.execute("SET SESSION innodb_lock_wait_timeout = 5");
                    jdbc.update(
                            "UPDATE chain_head SET seq = seq + 1 WHERE service = '" + SERVICE + "' AND tenant_id = ?",
                            RIGHT.toString());
                    if (rightAttempts.incrementAndGet() == 1) {
                        arrive(gate);
                    }
                    return jdbc.update(
                            "UPDATE chain_head SET seq = seq + 1 WHERE service = '" + SERVICE + "' AND tenant_id = ?",
                            LEFT.toString());
                }));
                List<String> outcomes = new ArrayList<>();
                for (Future<?> future : List.of(first, second)) {
                    try {
                        future.get(20, TimeUnit.SECONDS);
                    } catch (java.util.concurrent.ExecutionException e) {
                        outcomes.add(String.valueOf(e.getCause()));
                    }
                }
                assertTrue(outcomes.isEmpty(), "a transaction did not complete: " + outcomes);
            } finally {
                pool.shutdownNow();
            }

            List<Integer> seen = new ArrayList<>(leftFailures.failures());
            seen.addAll(rightFailures.failures());
            assertTrue(
                    seen.contains(1213) || seen.contains(1205),
                    "neither transaction was told it lost the cycle (1213) or timed out (1205): " + seen);
            // Each transaction touches both rows, so each row carries two increments once both commit. A count
            // of one is the failure worth naming: it means the "completed" side of the deadlock dropped a write.
            assertEquals(
                    2L,
                    jdbc.queryForObject(
                            "SELECT seq FROM chain_head WHERE service = '" + SERVICE + "' AND tenant_id = ?",
                            Long.class,
                            LEFT.toString()),
                    "the left row lost an increment across the deadlock: " + seen);
            assertEquals(
                    2L,
                    jdbc.queryForObject(
                            "SELECT seq FROM chain_head WHERE service = '" + SERVICE + "' AND tenant_id = ?",
                            Long.class,
                            RIGHT.toString()),
                    "the right row lost an increment across the deadlock: " + seen);
        }
    }

    /**
     * Eight writers, one tenant, the retry wrapper in front of the recorder: no event lost, no number spent
     * twice. The recorder's javadoc cites this reading from an earlier sequence design; here it is the shape
     * that ships.
     */
    @Test
    void concurrentAppendsLeaveEveryEventAndNoHole() throws Exception {
        try (HikariDataSource dataSource = pool()) {
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            reseat(jdbc);
            JdbcAuditRecorder recorder = new JdbcAuditRecorder(jdbc, DatabaseVendor.MYSQL);
            UnitOfWork retrying = new RetryingUnitOfWork(new Recording().inside(dataSource));
            int writers = 8;
            int perWriter = 10;
            ExecutorService pool = Executors.newFixedThreadPool(writers);
            try {
                CountDownLatch start = new CountDownLatch(1);
                List<Future<?>> futures = new ArrayList<>();
                for (int writer = 0; writer < writers; writer++) {
                    final int id = writer;
                    futures.add(pool.submit(() -> {
                        start.await(5, TimeUnit.SECONDS);
                        for (int i = 0; i < perWriter; i++) {
                            final int round = i;
                            retrying.run(() -> {
                                recorder.append(AuditEvent.of(
                                        LEFT,
                                        "writer-" + id,
                                        "agent.file.write",
                                        "probe/" + id + "/" + round,
                                        "x",
                                        AT));
                                return null;
                            });
                        }
                        return null;
                    }));
                }
                start.countDown();
                for (Future<?> future : futures) {
                    future.get(60, TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }

            List<AuditChainEntry> chain = recorder.chainAfter(LEFT, 0, writers * perWriter + 10);
            assertEquals(
                    writers * perWriter,
                    chain.size(),
                    "an append was lost: " + chain.size() + " of " + (writers * perWriter)
                            + " events are on the chain");
            for (int at = 0; at < chain.size(); at++) {
                assertEquals(at + 1L, chain.get(at).seq(), "the sequence has a hole or a repeat at index " + at);
            }
            assertTrue(AuditChain.firstViolation(chain).isEmpty(), "the concurrent appends left a broken link");
        }
    }

    private static void arrive(CyclicBarrier gate) {
        try {
            gate.await(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("the two writers never met", e);
        }
    }

    private static HikariDataSource pool() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(System.getProperty("lightningpom.test.mysql.url"));
        config.setUsername(System.getProperty("lightningpom.test.mysql.username", "root"));
        config.setPassword(System.getProperty("lightningpom.test.mysql.password", ""));
        // Two connections: every case needs both transactions to hold a lock at the same time.
        config.setMaximumPoolSize(2);
        return new HikariDataSource(config);
    }

    /**
     * Wraps the transaction, not the retry: the retry swallows the failures it repeats, so a recorder outside it
     * would only ever see the outcome. Inside, it sees each attempt and can name the mechanism.
     */
    private static final class Recording {

        private final List<Integer> failures = Collections.synchronizedList(new ArrayList<>());

        UnitOfWork inside(HikariDataSource dataSource) {
            UnitOfWork transaction = new SpringUnitOfWork(new DataSourceTransactionManager(dataSource));
            return new UnitOfWork() {
                @Override
                public <T> T run(Supplier<T> work) {
                    try {
                        return transaction.run(work);
                    } catch (DataAccessException failure) {
                        SQLException sql = root(failure);
                        if (sql != null) {
                            failures.add(sql.getErrorCode());
                        }
                        throw failure;
                    }
                }
            };
        }

        List<Integer> failures() {
            return List.copyOf(failures);
        }

        private static SQLException root(Throwable failure) {
            Throwable current = failure;
            while (current != null) {
                if (current instanceof SQLException sql) {
                    return sql;
                }
                current = current.getCause();
            }
            return null;
        }
    }
}

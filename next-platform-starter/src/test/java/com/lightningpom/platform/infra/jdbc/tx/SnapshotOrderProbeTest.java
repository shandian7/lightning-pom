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

import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Why the per-tenant guard in {@code SetAccountStatusUseCase} and {@code RevokeMembershipUseCase} holds inside
 * one tenant and fails across two, measured against the engine rather than argued from documentation.
 *
 * <p>The claim both guards rest on is this: <em>re-reading a count after this transaction has taken the
 * tenant's chain-head lock is enough to see another writer's committed change.</em> It holds when the two
 * writers contend for the <em>same</em> head row, because that block pushes the transaction's first consistent
 * read past the other one's commit. It does not hold when the transaction has already read something — in this
 * delivery, {@code JdbcAuditRecorder.append} issues a plain {@code SELECT seq, last_hash} immediately after its
 * own upsert, and that is the transaction's first consistent read. InnoDB's REPEATABLE READ builds the snapshot
 * there, and every later plain read reuses it no matter what the transaction blocked on in between.
 *
 * <p>That distinction is the difference between "the guard is serialized" and "the guard reads a snapshot that
 * happens to be fresh", and only the second framing explains what was measured: the same-tenant suspension probe
 * refuses exactly one writer in 8 of 8 rounds, while the cross-tenant probe strands a third tenant in 8 of 8 —
 * including after an attempt to fix it by recording the event in every affected tenant's chain.
 *
 * <p><b>What this run settles.</b> Same-tenant contention works as a guard <em>by accident of statement order</em>:
 * the two writers block on the same head row, and since the upsert is the transaction's first statement, the
 * loser's snapshot is only taken after the winner has already committed. Across tenants nothing blocks early, so
 * each writer's snapshot comes from its own head read and both counts are stale. The consequence for the open
 * defect is specific: <b>no arrangement of appends or re-reads can fix it</b>, because the defect is in what a
 * plain read returns, not in when it happens. The decision has to be made by a statement that reads the current
 * value — a locking read, or the conditional write whose {@code WHERE} the engine evaluates as a current read.
 *
 * <p>Both guards are conditional writes now, and the two follow-up tests measure the engine behaviour each one
 * relies on: the {@code UPDATE} behind {@code suspendUnlessLastActiveOwner} and the {@code DELETE} behind
 * {@code removeRolesUnlessLastOwner} each let exactly one of two racers through on InnoDB. The delivery's own SQL
 * is pinned elsewhere — {@code JdbcUserStoreTest} on SQLite and the revoke race in
 * {@code TenantMembershipOnMysqlTest} on InnoDB — and that is where deleting a condition is what makes a probe
 * report a stranded tenant.
 */
// No delivery tag here: this module configures no tag filtering, so a tag would decide nothing -
// the probe talks to the engine through its own pool, and the url property below is the whole gate.
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class SnapshotOrderProbeTest {

    private static HikariDataSource pool;

    @BeforeAll
    static void openPool() throws Exception {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(System.getProperty("lightningpom.test.mysql.url"));
        config.setUsername(System.getProperty("lightningpom.test.mysql.username", "root"));
        config.setPassword(System.getProperty("lightningpom.test.mysql.password", ""));
        // Two writers plus this thread: a small pool makes a blocked statement wait on the lock rather than on
        // a connection being handed out.
        config.setMaximumPoolSize(4);
        pool = new HikariDataSource(config);
        // The probe shares the MySQL schema with the Flyway-migrated suites, and Surefire does not promise
        // their order: creating probe tables first would leave a non-empty schema with no history table and
        // make the next migration fail. Establish the baseline here as the other MySQL suites do.
        new FlywayMigrator(pool);
        try (Connection connection = pool.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS probe_head (k VARCHAR(64) PRIMARY KEY,"
                    + " seq INT NOT NULL) ENGINE=InnoDB");
            statement.execute("CREATE TABLE IF NOT EXISTS probe_state (s VARCHAR(64) PRIMARY KEY,"
                    + " v INT NOT NULL) ENGINE=InnoDB");
            statement.execute("DELETE FROM probe_head");
            statement.execute("DELETE FROM probe_state");
            statement.execute("INSERT INTO probe_state VALUES ('C', 2)");
        }
    }

    @AfterAll
    static void closePool() {
        pool.close();
    }

    @Test
    void aBlockedWriterStillReadsTheSnapshotTakenAtItsFirstRead() throws Exception {
        String isolation;
        try (Connection connection = pool.getConnection();
                ResultSet rs = connection.createStatement().executeQuery("SELECT @@transaction_isolation")) {
            assertTrue(rs.next(), "no isolation level came back");
            isolation = rs.getString(1);
        }

        CountDownLatch holderHasTheHead = new CountDownLatch(1);
        ExecutorService writers = Executors.newFixedThreadPool(
                2, Thread.ofPlatform().name("snapshot-order-probe-", 0).factory());
        Outcome holder;
        Outcome waiter;
        try {
            // Both submitted before either is awaited: awaiting the holder first would run it to completion and
            // leave the waiter with nothing to contend for, which would make the run quietly meaningless.
            Future<Outcome> holderFuture = writers.submit(() -> write("A", holderHasTheHead));
            assertTrue(holderHasTheHead.await(10, TimeUnit.SECONDS), "the holder never reached C");
            Future<Outcome> waiterFuture = writers.submit(() -> waitOn("B", holderHasTheHead));

            holder = holderFuture.get(30, TimeUnit.SECONDS);
            waiter = waiterFuture.get(30, TimeUnit.SECONDS);
        } finally {
            writers.shutdownNow();
        }

        System.out.println("[snapshot-order] isolation=" + isolation
                + " holder: countBeforeCommit=" + holder.countAfterBlocking
                + " | waiter: countAfterOwnHead=" + waiter.countSeen
                + " cHeadUpsertWaitedMillis=" + waiter.cHeadUpsertMillis
                + " countAfterBeingUnblocked=" + waiter.countAfterBlocking);

        // What this class is a test of is one engine's snapshot rule, so it says so when it is not running on
        // that rule instead of failing as if a use case had regressed. READ COMMITTED would rebuild the
        // snapshot per statement and make ordering-after-a-lock work — a deployment that changes the isolation
        // level has changed the ground under RevokeMembershipUseCase and SetAccountStatusUseCase, and the
        // visible place to learn that is this skip.
        Assumptions.assumeTrue(
                "REPEATABLE-READ".equalsIgnoreCase(isolation),
                "this probe characterises REPEATABLE READ, the level the guards' reasoning assumes; the"
                        + " server reported " + isolation);

        // The premise of the whole experiment: the waiter really did block on C's head. Without this the run
        // would be measuring two transactions that never met, and its result would mean nothing.
        assertTrue(
                waiter.cHeadUpsertMillis > 200,
                "the waiter never waited on C's head (" + waiter.cHeadUpsertMillis + "ms); no contention was"
                        + " created, so this run cannot say anything about ordering");

        // The finding, and the reason one candidate fix is ruled out: being unblocked by the other
        // transaction's commit does not refresh what a plain read returns, because the snapshot was taken at
        // this transaction's first read — which in this delivery is the SELECT inside an append to some other
        // tenant's head. So no arrangement of appends can make a later plain count correct across tenants.
        assertEquals(
                2,
                waiter.countAfterBlocking,
                "a re-check ordered after acquiring the other tenant's chain head still reads the stale value;"
                        + " if this reads 1 the engine stopped behaving like this and the cross-tenant guard"
                        + " needs re-deriving rather than this sentence being repeated");
        assertEquals(2, waiter.countSeen, "the waiter's first read predates the holder's write");

        // And on disk the value really did change, so the stale read is not a read of an unchanged database.
        try (Connection connection = pool.getConnection();
                ResultSet rs = connection.createStatement().executeQuery("SELECT v FROM probe_state WHERE s = 'C'")) {
            assertTrue(rs.next());
            assertEquals(1, rs.getInt(1), "the committed state is what the waiter refused to see");
        }
    }

    /**
     * A transaction that mirrors the delivery's own statement order: upsert its tenant head, read that head
     * back with a plain select (this is the append's second statement and the transaction's first consistent
     * read), then contend for C's head, then re-read the shared value the way a guard's count would.
     */
    private Outcome write(String ownTenant, CountDownLatch holderHasTheHead) throws Exception {
        try (Connection connection = pool.getConnection()) {
            connection.setAutoCommit(false);
            Outcome outcome = new Outcome();
            try {
                upsertHead(connection, ownTenant);
                outcome.ownHeadSeq = readHead(connection, ownTenant);
                outcome.countSeen = readState(connection);

                long started = System.nanoTime();
                upsertHead(connection, "C");
                outcome.cHeadUpsertMillis =
                        Duration.ofNanos(System.nanoTime() - started).toMillis();
                outcome.countAfterBlocking = readState(connection);

                // Hold C's head while the other transaction takes its snapshot and arrives at the same row,
                // then move the shared value and commit.
                holderHasTheHead.countDown();
                Thread.sleep(1_500);

                try (PreparedStatement statement =
                        connection.prepareStatement("UPDATE probe_state SET v = 1 WHERE s = 'C' AND v = 2")) {
                    statement.executeUpdate();
                }
                connection.commit();
            } catch (RuntimeException | InterruptedException failure) {
                connection.rollback();
                if (failure instanceof InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
                throw (RuntimeException) failure;
            }
            return outcome;
        }
    }

    /**
     * The follow-up question, asked because the previous test's finding invalidates a class of fixes and this
     * session has already shipped one claim about the engine that it had not measured: <b>can a conditional
     * {@code UPDATE} do what a read-then-decide cannot?</b> The candidate fix for the cross-tenant lockout is to
     * put the invariant in the write's own {@code WHERE}, so the engine decides while evaluating the statement
     * instead of the application deciding from a snapshot.
     *
     * <p>Two transactions each try to retire one of two rows, and may only do so if <em>another</em> live row
     * still stands behind it. If the subquery is evaluated against a current, locked view exactly one wins and
     * a row is left standing; if it is evaluated with the same consistent read the first test just characterised,
     * both win and nothing is left. The outcome is what the next slice should be built on either way, so both
     * results are recorded rather than only the convenient one.
     */
    @Test
    void aConditionalUpdateEitherDecidesOnCurrentValueOrItDoesNot() throws Exception {
        try (Connection connection = pool.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS probe_owner (id VARCHAR(64) PRIMARY KEY,"
                    + " grp VARCHAR(64) NOT NULL, live INT NOT NULL) ENGINE=InnoDB");
            statement.execute("DELETE FROM probe_owner");
            statement.execute("INSERT INTO probe_owner VALUES ('x', 'C', 1), ('y', 'C', 1)");
        }

        CountDownLatch bothReady = new CountDownLatch(2);
        ExecutorService racers = Executors.newFixedThreadPool(
                2, Thread.ofPlatform().name("snapshot-order-probe-", 0).factory());
        List<Boolean> applied;
        try {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (String id : List.of("x", "y")) {
                futures.add(racers.submit(() -> retireIfSomeoneElseLives(id, bothReady)));
            }
            bothReady.await(10, TimeUnit.SECONDS);
            applied = List.of(
                    futures.getFirst().get(30, TimeUnit.SECONDS), futures.get(1).get(30, TimeUnit.SECONDS));
        } finally {
            racers.shutdownNow();
        }

        int leftStanding;
        try (Connection connection = pool.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rs =
                        statement.executeQuery("SELECT COUNT(*) FROM probe_owner WHERE grp = 'C' AND live = 1")) {
            assertTrue(rs.next());
            leftStanding = rs.getInt(1);
        }

        System.out.println("[conditional-update] bothApplied=" + applied + " liveOwnersLeft=" + leftStanding);

        // Either the engine let one racer through and stopped the other (by refusing the write or by
        // deadlocking it), or nothing was left standing and the mechanism is no better than a plain read.
        assertTrue(
                leftStanding >= 1,
                "the conditional UPDATE let both racers retire their own row while checking that the other was"
                        + " live — that would mean the subquery reads a snapshot too, and the invariant cannot be"
                        + " enforced in the write's WHERE at all");
        assertTrue(
                applied.stream().anyMatch(appliedOne -> !appliedOne),
                "both statements reported a write while only one row could have been retired: the return values"
                        + " are lying, or the deadlock went somewhere the harness did not look");

        // The committed-on-disk count is the finding, and it is read back over a fresh connection rather than
        // inferred from the statements: a conclusion about current reads must not rest on the same mechanism it
        // is testing.
        assertEquals(1, leftStanding, "exactly one owner was left live, which is what the invariant asks for");
    }

    /**
     * The same question for the shape {@code RevokeMembershipUseCase} actually needs, because the guarded
     * delete removes a row rather than setting a column: <b>does a conditional {@code DELETE} decide
     * against current values the
     * way the conditional {@code UPDATE} above was measured to?</b> It has to — the last-owner guarantee for a
     * revoke is the {@code WHERE} of a {@code DELETE}, and a {@code DELETE} whose subquery reads the transaction
     * snapshot would let two owners revoke each other and leave the tenant with no rows at all.
     *
     * <p>Two racers each delete one of two owner rows, and may only do so while another owner of the same group
     * remains. The statement here is the delivery's own shape, spelled out again rather than imported, because
     * what this class measures is the engine and not the adapter: <b>it cannot be reddened by editing
     * {@code JdbcUserStore}</b>. The statement the product runs is pinned by {@code JdbcUserStoreTest} on SQLite
     * and by the eight-round revoke race in {@code TenantMembershipOnMysqlTest} on InnoDB, and deleting the
     * condition there is what makes those report a stranded tenant.
     */
    @Test
    void aConditionalDeleteEitherDecidesOnCurrentValueOrItDoesNot() throws Exception {
        try (Connection connection = pool.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS probe_membership (id VARCHAR(64),"
                    + " grp VARCHAR(64) NOT NULL, is_owner INT NOT NULL, PRIMARY KEY (id, grp))"
                    + " ENGINE=InnoDB");
            statement.execute("DELETE FROM probe_membership");
            statement.execute("INSERT INTO probe_membership VALUES ('p', 'C', 1), ('q', 'C', 1)");
        }

        CountDownLatch bothReady = new CountDownLatch(2);
        ExecutorService racers = Executors.newFixedThreadPool(
                2, Thread.ofPlatform().name("snapshot-order-probe-", 0).factory());
        List<Boolean> deleted;
        try {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (String id : List.of("p", "q")) {
                futures.add(racers.submit(() -> deleteOwnerRowIfAnotherRemains(id, bothReady)));
            }
            bothReady.await(10, TimeUnit.SECONDS);
            deleted = List.of(
                    futures.getFirst().get(30, TimeUnit.SECONDS), futures.get(1).get(30, TimeUnit.SECONDS));
        } finally {
            racers.shutdownNow();
        }

        int ownersLeft;
        try (Connection connection = pool.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(
                        "SELECT COUNT(*) FROM probe_membership WHERE grp = 'C' AND is_owner = 1")) {
            assertTrue(rs.next());
            ownersLeft = rs.getInt(1);
        }

        System.out.println("[conditional-delete] bothDeleted=" + deleted + " ownerRowsLeft=" + ownersLeft);

        assertTrue(
                ownersLeft >= 1,
                "the conditional DELETE let both racers remove their own owner row — the subquery would be"
                        + " reading this transaction's snapshot, and a guard written into a DELETE's WHERE"
                        + " would be no protection at all");
        assertTrue(
                deleted.stream().anyMatch(deletedOne -> !deletedOne),
                "both statements reported a deleted row while only one row could have been deleted: the row"
                        + " counts are lying, or the contention went somewhere the harness did not look");
        assertEquals(1, ownersLeft, "exactly one owner row survived, which is what the tenant needs");
    }

    /**
     * The delivery's own guarded delete, one-to-one with
     * {@code JdbcUserStore.DELETE_MEMBERSHIP_WITH_OWNER_GUARD}: refuse while this person owns this group and the
     * group has no <em>other</em> owner left. Deadlock (1213) and lock-wait timeout (1205) mean the engine
     * refused to let two writers decide from stale views at once, so they are reported as "deleted nothing" —
     * which is exactly the zero-rows answer the use case turns into a refusal.
     */
    private static boolean deleteOwnerRowIfAnotherRemains(String id, CountDownLatch bothReady) throws Exception {
        try (Connection connection = pool.getConnection()) {
            connection.setAutoCommit(false);
            bothReady.countDown();
            try (PreparedStatement statement =
                    connection.prepareStatement("DELETE FROM probe_membership WHERE id = ? AND grp = ? AND is_owner = 1"
                            + " AND NOT EXISTS (SELECT 1 FROM (SELECT mine.id AS stranded_owner"
                            + " FROM probe_membership mine WHERE mine.id = ? AND mine.grp = ? AND mine.is_owner = 1"
                            + " AND NOT EXISTS (SELECT 1 FROM probe_membership holder"
                            + " WHERE holder.grp = mine.grp AND holder.is_owner = 1 AND holder.id <> ?)"
                            + ") AS strand_check WHERE strand_check.stranded_owner IS NOT NULL)")) {
                statement.setString(1, id);
                statement.setString(2, "C");
                statement.setString(3, id);
                statement.setString(4, "C");
                statement.setString(5, id);
                boolean wrote = statement.executeUpdate() == 1;
                connection.commit();
                return wrote;
            } catch (SQLException contention) {
                connection.rollback();
                if (contention.getErrorCode() == 1213 || contention.getErrorCode() == 1205) {
                    System.out.println("[conditional-delete] racer " + id + " hit engine contention: "
                            + contention.getErrorCode() + " " + contention.getSQLState());
                    return false;
                }
                throw contention;
            } catch (RuntimeException failure) {
                connection.rollback();
                throw failure;
            }
        }
    }

    /**
     * Retires one owner only if another live owner remains, which is the shape
     * {@code SetAccountStatusUseCase} would need: the invariant inside the write's own {@code WHERE}, so the
     * affected-row count is the answer rather than a separate read.
     *
     * <p>The obvious statement of it — {@code UPDATE probe_owner … WHERE EXISTS (SELECT 1 FROM probe_owner …)}
     * — <b>is rejected outright by MySQL</b> with "You can't specify target table 'probe_owner' for update in
     * FROM clause", which is why the subquery here is wrapped in derived tables: the materialised inner query is
     * a different relation to the optimiser, and both engines accept it. That wrapping is not a detail; it is
     * the difference between one statement on both engines and a fork, and it is why this method exists before
     * any of it reaches a use case.
     *
     * <p>A deadlock here is <em>the mechanism working</em>: it means the statement took locking reads on the
     * table it also writes, so two racers cannot both retire the pair. {@code RetryingUnitOfWork} already
     * retries exactly this class of failure, so the harness reports a deadlocked racer as "did not apply" —
     * which is what the use case would see after its retry finds no other live owner.
     */
    private static boolean retireIfSomeoneElseLives(String id, CountDownLatch bothReady) throws Exception {
        try (Connection connection = pool.getConnection()) {
            connection.setAutoCommit(false);
            bothReady.countDown();
            try (PreparedStatement statement =
                    connection.prepareStatement("UPDATE probe_owner SET live = 0 WHERE id = ? AND grp = 'C'"
                            + " AND EXISTS (SELECT 1 FROM (SELECT other_id AS id FROM ("
                            + "SELECT o.id AS other_id FROM probe_owner o WHERE o.grp = 'C' AND o.live = 1"
                            + " AND o.id <> ?) inner_owner"
                            + ") AS materialised WHERE materialised.id IS NOT NULL)")) {
                statement.setString(1, id);
                statement.setString(2, id);
                boolean wrote = statement.executeUpdate() == 1;
                connection.commit();
                return wrote;
            } catch (SQLException contention) {
                connection.rollback();
                // 1213 = deadlock, 1205 = lock wait timeout. Both mean the engine refused to let two writers
                // both decide from a stale view, which is the whole point being measured.
                if (contention.getErrorCode() == 1213 || contention.getErrorCode() == 1205) {
                    System.out.println("[conditional-update] racer " + id + " hit engine contention: "
                            + contention.getErrorCode() + " " + contention.getSQLState());
                    return false;
                }
                throw contention;
            } catch (RuntimeException failure) {
                connection.rollback();
                throw failure;
            }
        }
    }

    private Outcome waitOn(String ownTenant, CountDownLatch holderHasTheHead) throws Exception {
        try (Connection connection = pool.getConnection()) {
            connection.setAutoCommit(false);
            Outcome outcome = new Outcome();
            try {
                upsertHead(connection, ownTenant);
                outcome.ownHeadSeq = readHead(connection, ownTenant);
                // Taken while the holder still has C, so this transaction's snapshot is fixed before the
                // commit it is about to wait for — which is the entire point of the experiment.
                outcome.countSeen = readState(connection);

                assertTrue(holderHasTheHead.await(10, TimeUnit.SECONDS), "the holder never reached C");

                long started = System.nanoTime();
                upsertHead(connection, "C");
                outcome.cHeadUpsertMillis =
                        Duration.ofNanos(System.nanoTime() - started).toMillis();
                outcome.countAfterBlocking = readState(connection);
                connection.commit();
            } catch (RuntimeException failure) {
                connection.rollback();
                throw failure;
            }
            return outcome;
        }
    }

    private static void upsertHead(Connection connection, String key) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO probe_head (k, seq) VALUES (?, 1) ON DUPLICATE KEY UPDATE seq = seq + 1")) {
            statement.setString(1, key);
            statement.executeUpdate();
        }
    }

    private static int readHead(Connection connection, String key) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("SELECT seq FROM probe_head WHERE k = ?")) {
            statement.setString(1, key);
            try (ResultSet rs = statement.executeQuery()) {
                assertTrue(rs.next(), "no head row for " + key);
                return rs.getInt(1);
            }
        }
    }

    private static int readState(Connection connection) throws Exception {
        try (ResultSet rs = connection.createStatement().executeQuery("SELECT v FROM probe_state WHERE s = 'C'")) {
            assertTrue(rs.next(), "no state row");
            return rs.getInt(1);
        }
    }

    private static final class Outcome {
        private int ownHeadSeq;
        private int countSeen;
        private long cHeadUpsertMillis;
        private int countAfterBlocking;
    }
}

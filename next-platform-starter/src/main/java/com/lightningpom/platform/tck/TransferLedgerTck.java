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
package com.lightningpom.platform.tck;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.TransferLedger.State;
import com.lightningpom.core.port.TransferLedger.Transfer;
import com.lightningpom.core.port.TransferLedger.Verified;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileDirection;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * Conformance suite every {@link TransferLedger} implementation has to pass, memory and database alike.
 *
 * <p>The point is that the two deliveries answer the same questions the same way: what is in flight, how did
 * it end, and when does a row stop being evidence. An operator who switches delivery, or who reads a row
 * written by another instance, should not be looking at a different set of rules about what
 * {@code IN_FLIGHT} means.
 */
public abstract class TransferLedgerTck {

    protected static final Instant BASE = Instant.parse("2026-11-02T00:00:00Z");
    protected static final Duration KEEP = Duration.ofHours(4);

    protected static final TenantId TENANT = TenantId.STANDALONE;
    protected static final AgentId AGENT = AgentId.random();
    protected static final String SHA = "a".repeat(64);

    /**
     * {@code transfer_id} is the table's primary key on its own, so one id names one row for the whole fleet,
     * and the resume path only ever reaches {@code opened} behind a tenant-scoped lookup - which is why no
     * caller can name another tenant's row today. This case is the difference between "unreachable" and "not
     * permitted", and the two adapters used to answer it in two different wrong ways: the database one rewrote
     * the first tenant's row with the second tenant's numbers while keeping the first tenant's ownership, and
     * the memory one simply replaced the row, so the first tenant lost it. Both are the same class of failure
     * this suite exists to prevent - the deliveries agreeing on the rules rather than each keeping its own.
     */
    @Test
    void oneTransferIdBelongsToTheTenantThatOpenedIt() {
        TransferLedger ledger = freshLedger();
        String id = UUID.randomUUID().toString();
        ledger.opened(
                Transfer.beginning(id, TENANT, AGENT, FileDirection.PUSH, "apps", "theirs.jar", 1_024L, SHA, BASE));

        TenantId stranger = new TenantId(UUID.randomUUID());
        FileTransferRejectedException refused = assertThrows(
                FileTransferRejectedException.class,
                () -> ledger.opened(Transfer.beginning(
                        id, stranger, AGENT, FileDirection.PULL, "apps", "mine.jar", 2_048L, "b".repeat(64), BASE)),
                "an id that already names another tenant's transfer is a collision, not a resume: writing it"
                        + " would let one tenant retarget a row it does not own");
        assertEquals(
                ErrorCode.CONFLICT,
                refused.code(),
                "the refusal is the one the caller can act on - the"
                        + " id is taken, not the tenant's own state wrong");

        Transfer held = ledger.find(TENANT, id).orElseThrow();
        assertEquals(1_024L, held.sizeBytes(), "the first tenant's row still describes the first tenant's file");
        assertEquals(SHA, held.sha256(), "and its digest was not overwritten");
        assertEquals(FileDirection.PUSH, held.direction(), "nor was its direction");
        assertTrue(ledger.find(stranger, id).isEmpty(), "and the stranger gained no row either way");
    }

    @Test
    void anOverLongRowTextIsStoredWithinTheColumnWidthOnEveryAdapter() {
        TransferLedger ledger = freshLedger();
        String longText = "x".repeat(TransferLedger.MAX_ROW_TEXT_CHARS + 96);
        String id = UUID.randomUUID().toString();
        ledger.opened(Transfer.beginning(id, TENANT, AGENT, FileDirection.PUSH, "apps", "big.jar", 1_024L, SHA, BASE));
        assertTrue(
                ledger.requestCancel(TENANT, id, longText, BASE),
                "the instruction was addressed to a row"
                        + " that is in flight, so the width of the text must not be the reason it is refused");
        assertEquals(
                String.valueOf(TransferLedger.MAX_ROW_TEXT_CHARS),
                String.valueOf(ledger.cancelRequested(TENANT, id).orElseThrow().length()),
                "the instruction arrived at the driver longer than the column can hold, which is what makes"
                        + " MySQL fail where SQLite succeeds");

        String second = UUID.randomUUID().toString();
        ledger.opened(
                Transfer.beginning(second, TENANT, AGENT, FileDirection.PUSH, "apps", "other.jar", 1_024L, SHA, BASE));
        assertTrue(ledger.finished(TENANT, second, State.FAILED, 0L, null, longText, BASE));
        assertEquals(
                TransferLedger.MAX_ROW_TEXT_CHARS,
                ledger.find(TENANT, second).orElseThrow().detail().length(),
                "a refusal by the far end is free-form text too, and the row has one width in two engines");
    }
    /**
     * A ledger with no history in it.
     */
    protected abstract TransferLedger freshLedger();

    @Test
    void aTransferNobodyOpenedIsNotThere() {
        assertFalse(freshLedger().find(TENANT, UUID.randomUUID().toString()).isPresent());
    }

    @Test
    void anOpenedTransferCarriesTheNumbersItWasDeclaredWith() {
        TransferLedger ledger = freshLedger();
        String id = open(ledger, "apps", "deploy/app.jar", 4_096);

        Transfer row = ledger.find(TENANT, id).orElseThrow();
        assertEquals(State.IN_FLIGHT, row.state());
        assertEquals(4_096, row.sizeBytes());
        assertEquals(0, row.bytesTransferred(), "nothing has arrived yet, and the row must not pretend");
        assertEquals(AGENT, row.agent());
        assertEquals(FileDirection.PUSH, row.direction());
        assertEquals(SHA, row.sha256());
    }

    @Test
    void aTerminalRewritesTheRowItBelongsTo() {
        TransferLedger ledger = freshLedger();
        String id = open(ledger, "apps", "deploy/app.jar", 4_096);

        assertTrue(ledger.finished(
                TENANT, id, State.COMPLETED, 4_096, new Verified(4_096, SHA), "ok", BASE.plusSeconds(30)));

        Transfer row = ledger.find(TENANT, id).orElseThrow();
        assertEquals(State.COMPLETED, row.state());
        assertEquals(4_096, row.bytesTransferred());
        assertEquals("ok", row.detail());
        assertEquals(BASE.plusSeconds(30), row.updatedAt());
        assertEquals(BASE, row.openedAt(), "closing a transfer does not move when it began");
    }

    /**
     * The one pair of numbers a pull cannot state up front: the bytes are on another machine when its row
     * opens, so size and digest do not exist yet. A ledger that could only ever write what was declared at
     * the open would then close a pull with "0 bytes, no digest" next to a bytes_transferred that says
     * otherwise — one row, two disagreeing answers about the same file. The mirror case matters just as
     * much: a close that learned nothing must not erase the declared numbers, because a refused push whose
     * row lost its size would read as "nothing was ever meant to move".
     */
    @Test
    void aPullClosesWithTheNumbersTheReceiverMeasuredAndAQuietCloseErasesNothing() {
        TransferLedger ledger = freshLedger();
        String pulled = UUID.randomUUID().toString();
        ledger.opened(
                Transfer.beginning(pulled, TENANT, AGENT, FileDirection.PULL, "apps", "logs/app.log", 0L, "", BASE));

        assertTrue(ledger.finished(
                TENANT, pulled, State.COMPLETED, 4_096, new Verified(4_096, SHA), "ok", BASE.plusSeconds(30)));

        Transfer row = ledger.find(TENANT, pulled).orElseThrow();
        assertEquals(4_096, row.sizeBytes(), "the size the receiver held, not the zero it began with");
        assertEquals(SHA, row.sha256());
        assertEquals(State.COMPLETED, row.state());

        String refused = open(ledger, "apps", "deploy/app.jar", 4_096);
        ledger.finished(TENANT, refused, State.FAILED, 0, null, "the agent said no", BASE.plusSeconds(40));

        Transfer kept = ledger.find(TENANT, refused).orElseThrow();
        assertEquals(4_096, kept.sizeBytes(), "a close that learned nothing keeps what was declared");
        assertEquals(SHA, kept.sha256());
    }

    /**
     * A terminal for something nobody opened is not "nothing happened twice": it is a frame about a transfer
     * this ledger never saw, and silently filing it would invent a row with no agent, no size and no start.
     */
    @Test
    void aTerminalForATransferNobodyOpenedChangesNothing() {
        TransferLedger ledger = freshLedger();

        assertFalse(ledger.finished(TENANT, "never-opened", State.FAILED, 0, null, "refused", BASE));
        assertFalse(ledger.find(TENANT, "never-opened").isPresent());
    }

    /**
     * The read a reconciler needs: an id with no tenant attached. The control plane's spool holds a
     * published download whose row is the only place that says whose chain the terminal belongs to.
     */
    @Test
    void aRowIsReadableByItsIdAloneAndTheReadCarriesItsTenant() {
        TransferLedger ledger = freshLedger();
        String id = open(ledger, "apps", "deploy/app.jar", 4_096);

        Transfer row = ledger.findById(id).orElseThrow();
        assertEquals(TENANT, row.tenant());
        assertFalse(ledger.findById(UUID.randomUUID().toString()).isPresent());
    }

    /**
     * A terminal is written once, and the first close wins. That is exactly the race between a driver and a
     * reconciler taking over after it died: the late close must change nothing rather than overwrite the
     * driver's answer with a second one.
     */
    @Test
    void aSecondCloseChangesNothingAndTheFirstOneWins() {
        TransferLedger ledger = freshLedger();
        String id = open(ledger, "apps", "deploy/app.jar", 4_096);

        assertTrue(ledger.finished(
                TENANT, id, State.COMPLETED, 4_096, new Verified(4_096, SHA), "the driver", BASE.plusSeconds(30)));
        assertFalse(
                ledger.finished(TENANT, id, State.FAILED, 0, null, "the reconciler, too late", BASE.plusSeconds(31)));

        Transfer row = ledger.find(TENANT, id).orElseThrow();
        assertEquals(State.COMPLETED, row.state());
        assertEquals("the driver", row.detail(), "the late close changed nothing");
        assertEquals(BASE.plusSeconds(30), row.updatedAt());
    }

    /**
     * The same rule under contention. A driver and a reconciler do not queue politely: both read an
     * IN_FLIGHT row and both write a terminal. The check has to live in the write itself, which the
     * database spells as {@code AND state = 'IN_FLIGHT'} and the memory adapter as one {@code compute}.
     * The round count is small on purpose - this is the cross-adapter contract check; the standalone
     * adapter also carries a high-round stress test of its own.
     */
    @Test
    void concurrentClosesHaveExactlyOneWinner() throws InterruptedException {
        TransferLedger ledger = freshLedger();
        int threads = 8;
        int rounds = 200;
        ExecutorService pool = Executors.newFixedThreadPool(
                threads, Thread.ofPlatform().name("transfer-ledger-tck-", 0).factory());
        try {
            for (int round = 0; round < rounds; round++) {
                String id = open(ledger, "apps", "deploy/race-" + round + ".jar", 4_096);
                CyclicBarrier barrier = new CyclicBarrier(threads);
                CountDownLatch done = new CountDownLatch(threads);
                AtomicInteger winners = new AtomicInteger();
                AtomicReference<Throwable> failure = new AtomicReference<>();
                for (int thread = 0; thread < threads; thread++) {
                    pool.submit(() -> {
                        try {
                            barrier.await();
                            if (ledger.finished(
                                    TENANT,
                                    id,
                                    State.COMPLETED,
                                    4_096,
                                    new Verified(4_096, SHA),
                                    "winner",
                                    BASE.plusSeconds(30))) {
                                winners.incrementAndGet();
                            }
                        } catch (Throwable thrown) {
                            failure.compareAndSet(null, thrown);
                        } finally {
                            done.countDown();
                        }
                    });
                }
                assertTrue(done.await(30, TimeUnit.SECONDS), "a concurrent close did not return");
                if (failure.get() != null) {
                    throw new AssertionError("a concurrent close failed", failure.get());
                }
                assertEquals(
                        1,
                        winners.get(),
                        "round " + round + ": " + winners.get()
                                + " closes returned true; the first terminal has to win alone");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aSecondOpenOfTheSameIdIsAResumeNotAnotherTransfer() {
        TransferLedger ledger = freshLedger();
        String id = open(ledger, "apps", "deploy/app.jar", 4_096);
        ledger.opened(Transfer.beginning(
                id, TENANT, AGENT, FileDirection.PUSH, "apps", "deploy/app.jar", 8_192, SHA, BASE.plusSeconds(60)));

        List<Transfer> rows = ledger.recent(TENANT, AGENT, 10);
        assertEquals(1, rows.size(), "a resume is the same transfer, not a second one");
        assertEquals(8_192, rows.getFirst().sizeBytes());
        assertEquals(State.IN_FLIGHT, rows.getFirst().state());
    }

    @Test
    void anotherTenantCannotReadItOrCloseIt() {
        TransferLedger ledger = freshLedger();
        String id = open(ledger, "apps", "deploy/app.jar", 4_096);
        TenantId elsewhere = new TenantId(UUID.randomUUID());

        assertFalse(ledger.find(elsewhere, id).isPresent(), "the row belongs to the tenant that began it");
        assertFalse(
                ledger.finished(elsewhere, id, State.CANCELLED, 0, null, "nope", BASE),
                "a terminal from another tenant must not close it");
        assertEquals(State.IN_FLIGHT, ledger.find(TENANT, id).orElseThrow().state());
    }

    @Test
    void recentAnswersNewestFirstAndOnlyAsManyAsWereAskedFor() {
        TransferLedger ledger = freshLedger();
        String first = openAt(ledger, BASE, "deploy/a.jar");
        String second = openAt(ledger, BASE.plusSeconds(10), "deploy/b.jar");
        String third = openAt(ledger, BASE.plusSeconds(20), "deploy/c.jar");

        List<Transfer> rows = ledger.recent(TENANT, AGENT, 2);

        assertEquals(2, rows.size(), "the cap is the caller's, and a list endpoint depends on it");
        assertEquals(third, rows.getFirst().transferId());
        assertEquals(second, rows.get(1).transferId());
        assertTrue(ledger.find(TENANT, first).isPresent(), "capping the answer does not drop the row");
    }

    @Test
    void recentIsScopedToOneAgent() {
        TransferLedger ledger = freshLedger();
        String mine = open(ledger, "apps", "deploy/app.jar", 4_096);
        ledger.opened(Transfer.beginning(
                UUID.randomUUID().toString(),
                TENANT,
                AgentId.random(),
                FileDirection.PULL,
                "apps",
                "logs/app.log",
                1,
                SHA,
                BASE));

        List<Transfer> rows = ledger.recent(TENANT, AGENT, 10);

        assertEquals(1, rows.size());
        assertEquals(mine, rows.getFirst().transferId());
    }

    /**
     * The fleet read the ops page stands on: one window per named machine, each capped on its own, newest
     * first — and every machine in the answer even when it has moved nothing, because a caller counting the
     * windows is counting the fleet.
     */
    @Test
    void aFleetWindowIsAnsweredPerMachineAndCappedPerMachine() {
        TransferLedger ledger = freshLedger();
        String first = openAt(ledger, BASE, "deploy/first.jar");
        String second = openAt(ledger, BASE.plusSeconds(10), "deploy/second.jar");
        String third = openAt(ledger, BASE.plusSeconds(20), "deploy/third.jar");
        AgentId other = AgentId.random();
        String theirs = UUID.randomUUID().toString();
        ledger.opened(Transfer.beginning(
                theirs, TENANT, other, FileDirection.PULL, "apps", "logs/theirs.log", 1L, SHA, BASE));

        List<TransferLedger.AgentWindow> windows =
                ledger.recentForAgents(TENANT, List.of(AGENT, other, AgentId.random()), 2);

        assertEquals(3, windows.size(), "one window per machine named, in the order they were named");
        assertEquals(AGENT, windows.getFirst().agent());
        assertEquals(
                List.of(third, second),
                windows.getFirst().rows().stream()
                        .map(row -> row.transfer().transferId())
                        .toList(),
                "newest first, and the cap is this machine's own two rows while a third one exists");
        assertEquals(1, windows.get(1).rows().size(), "the other machine's own rows, not a slice of a shared cap");
        assertEquals(theirs, windows.get(1).rows().getFirst().transfer().transferId());
        assertTrue(windows.get(2).rows().isEmpty(), "a machine with no rows is an empty window, not a missing one");
        assertTrue(ledger.find(TENANT, first).isPresent(), "capping the window drops no row");
    }

    /**
     * The instruction a fleet report reads per row, carried by the same statement as the row: an in-flight
     * transfer somebody asked to stop says so, a quiet one does not, and a row that ended - even one closed
     * with an instruction on it - never reads as still being asked to stop.
     */
    @Test
    void aFleetWindowCarriesEachRowsCancelInstructionAndOnlyThisTenantsRows() {
        TransferLedger ledger = freshLedger();
        String asked = open(ledger, "apps", "deploy/asked.jar", 4_096);
        String quiet = open(ledger, "apps", "deploy/quiet.jar", 4_096);
        String ended = open(ledger, "apps", "deploy/ended.jar", 4_096);
        assertTrue(ledger.requestCancel(TENANT, asked, "stop", BASE.plusSeconds(5)));
        assertTrue(ledger.requestCancel(TENANT, ended, "too late", BASE.plusSeconds(5)));
        assertTrue(ledger.finished(TENANT, ended, State.CANCELLED, 0, null, "cancelled", BASE.plusSeconds(6)));

        TenantId stranger = new TenantId(UUID.randomUUID());
        ledger.opened(Transfer.beginning(
                UUID.randomUUID().toString(),
                stranger,
                AGENT,
                FileDirection.PUSH,
                "apps",
                "theirs.jar",
                1L,
                SHA,
                BASE));

        List<TransferLedger.AgentWindow> windows = ledger.recentForAgents(TENANT, List.of(AGENT), 10);

        List<TransferLedger.RecentTransfer> rows = windows.getFirst().rows();
        assertEquals(3, rows.size(), "another tenant's row for the same machine is not this tenant's window");
        assertEquals(
                List.of(asked),
                rows.stream()
                        .filter(TransferLedger.RecentTransfer::cancelRequested)
                        .map(row -> row.transfer().transferId())
                        .toList(),
                "only the in-flight transfer somebody asked to stop carries the instruction");
        assertTrue(
                rows.stream()
                        .filter(row -> row.transfer().state() != State.IN_FLIGHT)
                        .noneMatch(TransferLedger.RecentTransfer::cancelRequested),
                "a terminal row is never still being asked to stop");
        assertTrue(
                rows.stream().anyMatch(row -> row.transfer().transferId().equals(quiet)),
                "the quiet row is in the window and simply carries no instruction");
    }

    @Test
    void aFleetWindowRefusesANonPositiveCapAndAnswersAnEmptyFleet() {
        TransferLedger ledger = freshLedger();

        assertTrue(
                ledger.recentForAgents(TENANT, List.of(), 5).isEmpty(),
                "no machines named is an empty answer, not a query for every machine");
        IllegalArgumentException zero =
                assertThrows(IllegalArgumentException.class, () -> ledger.recentForAgents(TENANT, List.of(AGENT), 0));
        assertTrue(zero.getMessage().contains("perAgentLimit"), zero.getMessage());
        assertThrows(IllegalArgumentException.class, () -> ledger.recentForAgents(TENANT, List.of(AGENT), -1));
    }

    /**
     * Collection is one knob for every state, and that deliberately includes {@code IN_FLIGHT}: a driver that
     * died without writing a terminal would otherwise leave a row claiming a transfer is running forever.
     * The audit chain keeps the real story (a start with no finish), so dropping a row this old drops no
     * evidence, only a stale claim.
     */
    @Test
    void collectionDropsWhatIsOldAndLeavesWhatIsNot() {
        TransferLedger ledger = freshLedger();
        Instant now = BASE.plus(KEEP).plusSeconds(1);
        String staleFinished = open(ledger, "apps", "deploy/old.jar", 1);
        ledger.finished(TENANT, staleFinished, State.COMPLETED, 1, new Verified(1, SHA), "done", BASE);
        String staleInFlight = open(ledger, "apps", "deploy/abandoned.jar", 2);
        String fresh = openAt(ledger, now.minusSeconds(60), "deploy/now.jar");

        int collected = ledger.collect(now, KEEP);

        assertEquals(2, collected, "both rows touched before the keep window go, the in-flight one included");
        assertFalse(ledger.find(TENANT, staleFinished).isPresent());
        assertFalse(ledger.find(TENANT, staleInFlight).isPresent());
        assertTrue(ledger.find(TENANT, fresh).isPresent(), "a transfer opened just now is not garbage");
    }

    @Test
    void thePathDigestCarriesNeitherTheRootNorThePath() {
        String digest = TransferLedger.pathDigest("apps", "deploy/app.jar");

        assertFalse(digest.contains("apps"));
        assertFalse(digest.contains("app.jar"));
        assertTrue(digest.matches("[0-9a-f]{64}"), digest);
        assertEquals(
                digest,
                TransferLedger.pathDigest("apps", "deploy/app.jar"),
                "the same path has to digest the same way every time, or lookups quietly stop finding rows");
    }

    @Test
    void anInstructionLeftOnAnInFlightRowIsTheReasonTheDriverWillRead() {
        TransferLedger ledger = freshLedger();
        String id = open(ledger, "apps", "deploy/app.jar", 4_096);

        assertFalse(ledger.cancelRequested(TENANT, id).isPresent(), "an untouched transfer is not being asked to stop");
        assertTrue(ledger.requestCancel(TENANT, id, "the operator changed their mind", BASE.plusSeconds(30)));
        assertEquals(
                "the operator changed their mind",
                ledger.cancelRequested(TENANT, id).orElseThrow(),
                "the reason has to come back as it was written: it is what the agent will be told");
    }

    @Test
    void anInstructionOnATransferThatAlreadyEndedIsRefusedAndLeavesNoClaimBehind() {
        TransferLedger ledger = freshLedger();
        String id = open(ledger, "apps", "deploy/app.jar", 4_096);
        ledger.finished(TENANT, id, State.COMPLETED, 4_096, new Verified(4_096, SHA), "done", BASE.plusSeconds(5));

        assertFalse(
                ledger.requestCancel(TENANT, id, "too late", BASE.plusSeconds(10)),
                "a terminal row is a record of what happened, not something still being asked to stop");
        assertFalse(ledger.cancelRequested(TENANT, id).isPresent());

        // The other direction is the one a driver races: closing must clear the instruction it acted on.
        String second = open(ledger, "apps", "deploy/twice.jar", 1);
        ledger.requestCancel(TENANT, second, "stop", BASE.plusSeconds(20));
        ledger.finished(TENANT, second, State.CANCELLED, 0, null, "cancelled", BASE.plusSeconds(21));
        assertFalse(
                ledger.cancelRequested(TENANT, second).isPresent(),
                "an instruction nobody can act on any more must not stay readable on a finished row");
    }

    @Test
    void anotherTenantCanNeitherReadNorLeaveAnInstructionOnIt() {
        TransferLedger ledger = freshLedger();
        String id = open(ledger, "apps", "deploy/app.jar", 4_096);
        TenantId other = TenantId.parse("00000000-0000-0000-0000-000000000007");

        assertFalse(
                ledger.requestCancel(other, id, "not mine to stop", BASE.plusSeconds(5)),
                "a transfer id is not an invitation: the row belongs to the tenant that opened it");
        assertFalse(ledger.cancelRequested(other, id).isPresent());
        assertTrue(ledger.cancelRequested(TENANT, id).isEmpty(), "and none of that touched the owning tenant's row");
    }

    @Test
    void anInstructionKeepsTheRowAliveForTheDriverThatHasNotPolledYet() {
        TransferLedger ledger = freshLedger();
        String id = open(ledger, "apps", "deploy/app.jar", 4_096);
        Instant justInsideTheWindow = BASE.plus(KEEP).minusSeconds(60);

        assertTrue(ledger.requestCancel(TENANT, id, "stop", justInsideTheWindow));
        int collected = ledger.collect(BASE.plus(KEEP).plusSeconds(1), KEEP);

        assertEquals(
                0,
                collected,
                "the row was touched by the instruction, so it is not the stale thing a collector would drop"
                        + " before the driver ever got to read it");
        assertTrue(ledger.cancelRequested(TENANT, id).isPresent());
    }

    /**
     * The fact a report exists to carry: bytes reached the peer, and they did so at this moment. Both stamps
     * move, because a transfer that is moving is also a row somebody is tending — the collector must not drop
     * it for looking old while it is plainly not.
     */
    @Test
    void aProgressReportMovesTheBytesAndTheStampThatSayWhetherTheTransferIsMoving() {
        TransferLedger ledger = freshLedger();
        String id = open(ledger, "apps", "deploy/big.jar", 16L << 20);
        Instant moved = BASE.plusSeconds(30);

        assertTrue(ledger.progress(TENANT, id, 1L << 20, moved));

        Transfer row = ledger.find(TENANT, id).orElseThrow();
        assertEquals(1L << 20, row.bytesTransferred(), "the row now says how far the bytes got");
        assertEquals(State.IN_FLIGHT, row.state(), "reporting progress is not closing anything");
        assertEquals(moved, row.progressAt());
        assertEquals(moved, row.updatedAt(), "and tending a transfer is also a touch on the row");
    }

    /**
     * A report that arrives after the transfer ended cannot rewrite it. This is the same rule the terminal
     * writes obey, and it lives in the write's condition rather than in a read before it.
     */
    @Test
    void aProgressReportForATransferThatAlreadyEndedIsRefusedAndChangesNothing() {
        TransferLedger ledger = freshLedger();
        String id = open(ledger, "apps", "deploy/late.jar", 4_096);
        ledger.finished(TENANT, id, State.COMPLETED, 4_096, new Verified(4_096, SHA), "ok", BASE.plusSeconds(10));
        Transfer before = ledger.find(TENANT, id).orElseThrow();

        assertFalse(
                ledger.progress(TENANT, id, 4_096, BASE.plusSeconds(20)),
                "a late acknowledgement is not allowed to reopen a closed transfer");

        Transfer after = ledger.find(TENANT, id).orElseThrow();
        assertEquals(before.state(), after.state());
        assertEquals(before.bytesTransferred(), after.bytesTransferred());
        assertEquals(before.progressAt(), after.progressAt());
    }

    @Test
    void anotherTenantCannotReportProgressOnSomebodyElsesTransfer() {
        TransferLedger ledger = freshLedger();
        String id = open(ledger, "apps", "deploy/other.jar", 4_096);
        TenantId elsewhere = new TenantId(UUID.randomUUID());

        assertFalse(ledger.progress(elsewhere, id, 4_096, BASE.plusSeconds(5)));
        assertEquals(
                0,
                ledger.find(TENANT, id).orElseThrow().bytesTransferred(),
                "the row still reports what its own tenant's driver said");
    }

    /**
     * The whole reason the row carries two stamps, and the shape that was measured on two real JVMs rather
     * than reasoned out: an operator files a cancel on a transfer whose bytes stopped moving long ago. The
     * instruction has to keep the row alive for the driver that still owes it a terminal, and it must not do
     * that by making the abandoned transfer look like it is moving.
     */
    @Test
    void anInstructionKeepsTheRowAliveWithoutMakingItLookLikeItIsMoving() {
        TransferLedger ledger = freshLedger();
        String id = open(ledger, "apps", "deploy/stuck.jar", 8L << 20);
        Instant lastBlock = BASE.plusSeconds(60);
        ledger.progress(TENANT, id, 1L << 20, lastBlock);

        Instant operatorActed = BASE.plusSeconds(3_000);
        assertTrue(ledger.requestCancel(TENANT, id, "please stop", operatorActed));

        Transfer row = ledger.find(TENANT, id).orElseThrow();
        assertEquals(operatorActed, row.updatedAt(), "the touch is recorded, and the collector honours it");
        assertEquals(
                lastBlock,
                row.progressAt(),
                "but nothing moved, and a page that reads the touch as movement would call this healthy");
        assertEquals(1L << 20, row.bytesTransferred(), "the bytes the driver reported stay as reported");
    }

    protected String open(TransferLedger ledger, String rootId, String relativePath, long sizeBytes) {
        return openAt(ledger, rootId, relativePath, sizeBytes, BASE);
    }

    private String openAt(TransferLedger ledger, Instant at, String relativePath) {
        return openAt(ledger, "apps", relativePath, 1L, at);
    }

    private String openAt(TransferLedger ledger, String rootId, String relativePath, long sizeBytes, Instant at) {
        String id = UUID.randomUUID().toString();
        ledger.opened(
                Transfer.beginning(id, TENANT, AGENT, FileDirection.PUSH, rootId, relativePath, sizeBytes, SHA, at));
        return id;
    }
}

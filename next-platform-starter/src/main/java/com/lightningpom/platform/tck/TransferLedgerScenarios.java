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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.TransferLedger.State;
import com.lightningpom.core.port.TransferLedger.Transfer;
import com.lightningpom.core.port.TransferLedger.Verified;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileDirection;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The row-lifecycle half of the shared {@link TransferLedger} suite: identity collisions, terminals, resumes and
 * the single-winner close race.
 *
 * <p>Extracted from {@link TransferLedgerTck} so the suite class stays under the source-size ceiling while keeping
 * every {@code @Test} method and every {@code State} literal in its own bytecode - the ledger-state inventory
 * reads the states off that class. Each scenario receives the states it exercises as parameters, and the fixture
 * constants travel in {@link LedgerFixture}.
 */
final class TransferLedgerScenarios {

    private TransferLedgerScenarios() {}

    static void oneTransferIdBelongsToTheTenantThatOpenedIt(TransferLedger ledger, LedgerFixture fx) {
        String id = UUID.randomUUID().toString();
        ledger.opened(Transfer.beginning(
                id, fx.tenant(), fx.agent(), FileDirection.PUSH, "apps", "theirs.jar", 1_024L, fx.sha(), fx.base()));

        TenantId stranger = new TenantId(UUID.randomUUID());
        FileTransferRejectedException refused = assertThrows(
                FileTransferRejectedException.class,
                () -> ledger.opened(Transfer.beginning(
                        id,
                        stranger,
                        fx.agent(),
                        FileDirection.PULL,
                        "apps",
                        "mine.jar",
                        2_048L,
                        "b".repeat(64),
                        fx.base())),
                "an id that already names another tenant's transfer is a collision, not a resume: writing it"
                        + " would let one tenant retarget a row it does not own");
        assertEquals(
                ErrorCode.CONFLICT,
                refused.code(),
                "the refusal is the one the caller can act on - the"
                        + " id is taken, not the tenant's own state wrong");

        Transfer held = ledger.find(fx.tenant(), id).orElseThrow();
        assertEquals(1_024L, held.sizeBytes(), "the first tenant's row still describes the first tenant's file");
        assertEquals(fx.sha(), held.sha256(), "and its digest was not overwritten");
        assertEquals(FileDirection.PUSH, held.direction(), "nor was its direction");
        assertTrue(ledger.find(stranger, id).isEmpty(), "and the stranger gained no row either way");
    }

    static void anOverLongRowTextIsStoredWithinTheColumnWidthOnEveryAdapter(
            TransferLedger ledger, LedgerFixture fx, State failed) {
        String longText = "x".repeat(TransferLedger.MAX_ROW_TEXT_CHARS + 96);
        String id = UUID.randomUUID().toString();
        ledger.opened(Transfer.beginning(
                id, fx.tenant(), fx.agent(), FileDirection.PUSH, "apps", "big.jar", 1_024L, fx.sha(), fx.base()));
        assertTrue(
                ledger.requestCancel(fx.tenant(), id, longText, fx.base()),
                "the instruction was addressed to a row"
                        + " that is in flight, so the width of the text must not be the reason it is refused");
        assertEquals(
                String.valueOf(TransferLedger.MAX_ROW_TEXT_CHARS),
                String.valueOf(
                        ledger.cancelRequested(fx.tenant(), id).orElseThrow().length()),
                "the instruction arrived at the driver longer than the column can hold, which is what makes"
                        + " MySQL fail where SQLite succeeds");

        String second = UUID.randomUUID().toString();
        ledger.opened(Transfer.beginning(
                second, fx.tenant(), fx.agent(), FileDirection.PUSH, "apps", "other.jar", 1_024L, fx.sha(), fx.base()));
        assertTrue(ledger.finished(fx.tenant(), second, failed, 0L, null, longText, fx.base()));
        assertEquals(
                TransferLedger.MAX_ROW_TEXT_CHARS,
                ledger.find(fx.tenant(), second).orElseThrow().detail().length(),
                "a refusal by the far end is free-form text too, and the row has one width in two engines");
    }

    static void aTransferNobodyOpenedIsNotThere(TransferLedger ledger, LedgerFixture fx) {
        assertFalse(ledger.find(fx.tenant(), UUID.randomUUID().toString()).isPresent());
    }

    static void anOpenedTransferCarriesTheNumbersItWasDeclaredWith(
            TransferLedger ledger, LedgerFixture fx, String id, State inFlight) {
        Transfer row = ledger.find(fx.tenant(), id).orElseThrow();
        assertEquals(inFlight, row.state());
        assertEquals(4_096, row.sizeBytes());
        assertEquals(0, row.bytesTransferred(), "nothing has arrived yet, and the row must not pretend");
        assertEquals(fx.agent(), row.agent());
        assertEquals(FileDirection.PUSH, row.direction());
        assertEquals(fx.sha(), row.sha256());
    }

    static void aTerminalRewritesTheRowItBelongsTo(
            TransferLedger ledger, LedgerFixture fx, String id, State completed) {
        assertTrue(ledger.finished(
                fx.tenant(),
                id,
                completed,
                4_096,
                new Verified(4_096, fx.sha()),
                "ok",
                fx.base().plusSeconds(30)));

        Transfer row = ledger.find(fx.tenant(), id).orElseThrow();
        assertEquals(completed, row.state());
        assertEquals(4_096, row.bytesTransferred());
        assertEquals("ok", row.detail());
        assertEquals(fx.base().plusSeconds(30), row.updatedAt());
        assertEquals(fx.base(), row.openedAt(), "closing a transfer does not move when it began");
    }

    static void aPullClosesWithTheNumbersTheReceiverMeasuredAndAQuietCloseErasesNothing(
            TransferLedger ledger, LedgerFixture fx, State completed, State failed) {
        String pulled = UUID.randomUUID().toString();
        ledger.opened(Transfer.beginning(
                pulled, fx.tenant(), fx.agent(), FileDirection.PULL, "apps", "logs/app.log", 0L, "", fx.base()));

        assertTrue(ledger.finished(
                fx.tenant(),
                pulled,
                completed,
                4_096,
                new Verified(4_096, fx.sha()),
                "ok",
                fx.base().plusSeconds(30)));

        Transfer row = ledger.find(fx.tenant(), pulled).orElseThrow();
        assertEquals(4_096, row.sizeBytes(), "the size the receiver held, not the zero it began with");
        assertEquals(fx.sha(), row.sha256());
        assertEquals(completed, row.state());

        String refused = UUID.randomUUID().toString();
        ledger.opened(Transfer.beginning(
                refused,
                fx.tenant(),
                fx.agent(),
                FileDirection.PUSH,
                "apps",
                "deploy/app.jar",
                4_096,
                fx.sha(),
                fx.base()));
        ledger.finished(
                fx.tenant(),
                refused,
                failed,
                0,
                null,
                "the agent said no",
                fx.base().plusSeconds(40));

        Transfer kept = ledger.find(fx.tenant(), refused).orElseThrow();
        assertEquals(4_096, kept.sizeBytes(), "a close that learned nothing keeps what was declared");
        assertEquals(fx.sha(), kept.sha256());
    }

    static void aTerminalForATransferNobodyOpenedChangesNothing(TransferLedger ledger, LedgerFixture fx, State failed) {
        assertFalse(ledger.finished(fx.tenant(), "never-opened", failed, 0, null, "refused", fx.base()));
        assertFalse(ledger.find(fx.tenant(), "never-opened").isPresent());
    }

    static void aRowIsReadableByItsIdAloneAndTheReadCarriesItsTenant(
            TransferLedger ledger, LedgerFixture fx, String id) {
        Transfer row = ledger.findById(id).orElseThrow();
        assertEquals(fx.tenant(), row.tenant());
        assertFalse(ledger.findById(UUID.randomUUID().toString()).isPresent());
    }

    static void aSecondCloseChangesNothingAndTheFirstOneWins(
            TransferLedger ledger, LedgerFixture fx, String id, State completed, State failed) {
        assertTrue(ledger.finished(
                fx.tenant(),
                id,
                completed,
                4_096,
                new Verified(4_096, fx.sha()),
                "the driver",
                fx.base().plusSeconds(30)));
        assertFalse(ledger.finished(
                fx.tenant(),
                id,
                failed,
                0,
                null,
                "the reconciler, too late",
                fx.base().plusSeconds(31)));

        Transfer row = ledger.find(fx.tenant(), id).orElseThrow();
        assertEquals(completed, row.state());
        assertEquals("the driver", row.detail(), "the late close changed nothing");
        assertEquals(fx.base().plusSeconds(30), row.updatedAt());
    }

    /**
     * The contention probe behind the shared suite's single-winner check: eight threads close one in-flight row and
     * exactly one may report success. The round count is small on purpose - this is the cross-adapter contract
     * check; the standalone adapter also carries a high-round stress test of its own.
     */
    static void concurrentClosesHaveExactlyOneWinner(TransferLedger ledger, LedgerFixture fx, State completed)
            throws InterruptedException {
        int threads = 8;
        int rounds = 200;
        ExecutorService pool = Executors.newFixedThreadPool(
                threads, Thread.ofPlatform().name("transfer-ledger-tck-", 0).factory());
        try {
            for (int round = 0; round < rounds; round++) {
                String id = UUID.randomUUID().toString();
                ledger.opened(Transfer.beginning(
                        id,
                        fx.tenant(),
                        fx.agent(),
                        FileDirection.PUSH,
                        "apps",
                        "deploy/race-" + round + ".jar",
                        4_096,
                        fx.sha(),
                        fx.base()));
                CyclicBarrier barrier = new CyclicBarrier(threads);
                CountDownLatch done = new CountDownLatch(threads);
                AtomicInteger winners = new AtomicInteger();
                AtomicReference<Throwable> failure = new AtomicReference<>();
                for (int thread = 0; thread < threads; thread++) {
                    pool.execute(() -> {
                        try {
                            barrier.await();
                            if (ledger.finished(
                                    fx.tenant(),
                                    id,
                                    completed,
                                    4_096,
                                    new Verified(4_096, fx.sha()),
                                    "winner",
                                    fx.base().plusSeconds(30))) {
                                winners.incrementAndGet();
                            }
                        } catch (Exception | Error thrown) {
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

    static void aSecondOpenOfTheSameIdIsAResumeNotAnotherTransfer(
            TransferLedger ledger, LedgerFixture fx, String id, State inFlight) {
        ledger.opened(Transfer.beginning(
                id,
                fx.tenant(),
                fx.agent(),
                FileDirection.PUSH,
                "apps",
                "deploy/app.jar",
                8_192,
                fx.sha(),
                fx.base().plusSeconds(60)));

        var rows = ledger.recent(fx.tenant(), fx.agent(), 10);
        assertEquals(1, rows.size(), "a resume is the same transfer, not a second one");
        assertEquals(8_192, rows.getFirst().sizeBytes());
        assertEquals(inFlight, rows.getFirst().state());
    }

    static void anotherTenantCannotReadItOrCloseIt(
            TransferLedger ledger, LedgerFixture fx, String id, State cancelled, State inFlight) {
        TenantId elsewhere = new TenantId(UUID.randomUUID());

        assertFalse(ledger.find(elsewhere, id).isPresent(), "the row belongs to the tenant that began it");
        assertFalse(
                ledger.finished(elsewhere, id, cancelled, 0, null, "nope", fx.base()),
                "a terminal from another tenant must not close it");
        assertEquals(inFlight, ledger.find(fx.tenant(), id).orElseThrow().state());
    }
}

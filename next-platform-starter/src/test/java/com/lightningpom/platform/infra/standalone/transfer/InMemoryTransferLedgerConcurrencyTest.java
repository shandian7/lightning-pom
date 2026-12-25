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
package com.lightningpom.platform.infra.standalone.transfer;

import static com.lightningpom.core.port.TransferLedger.State;
import static com.lightningpom.core.port.TransferLedger.Transfer;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.protocol.FileDirection;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * The races the database adapter answers in its SQL {@code WHERE} are answered here in one
 * {@code compute}. These are high-round stress tests rather than the TCK's contract check: the
 * get-then-put shape they replace lost a terminal in roughly four of every thousand rounds, so a
 * short barrier run could pass while the defect was present.
 */
class InMemoryTransferLedgerConcurrencyTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId AGENT = AgentId.random();
    private static final String SHA = "a".repeat(64);

    @Test
    void concurrentClosesHaveExactlyOneWinner() throws InterruptedException {
        int threads = 8;
        int rounds = 10_000;
        ExecutorService pool = Executors.newFixedThreadPool(
                threads, Thread.ofPlatform().name("transfer-close-race-", 0).factory());
        try {
            for (int round = 0; round < rounds; round++) {
                String id = "race-" + round;
                InMemoryTransferLedger ledger = opened(id);
                CyclicBarrier barrier = new CyclicBarrier(threads);
                CountDownLatch done = new CountDownLatch(threads);
                AtomicInteger winners = new AtomicInteger();
                AtomicReference<Throwable> failure = new AtomicReference<>();
                for (int thread = 0; thread < threads; thread++) {
                    pool.submit(() -> {
                        try {
                            barrier.await();
                            if (ledger.finished(TENANT, id, State.COMPLETED, 4_096, null, "winner", Instant.now())) {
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
    void aLateProgressReportCannotReopenAClosedRow() throws InterruptedException {
        int rounds = 30_000;
        ExecutorService pool = Executors.newFixedThreadPool(
                2, Thread.ofPlatform().name("transfer-progress-race-", 0).factory());
        try {
            for (int round = 0; round < rounds; round++) {
                String id = "progress-" + round;
                InMemoryTransferLedger ledger = opened(id);
                runAgainstClose(pool, ledger, id, () -> ledger.progress(TENANT, id, 42L, Instant.now()));
                assertEquals(
                        State.COMPLETED,
                        ledger.find(TENANT, id).orElseThrow().state(),
                        "round " + round + ": a late progress report put the closed row back in flight");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aLateCancelCannotReopenAClosedRow() throws InterruptedException {
        int rounds = 30_000;
        ExecutorService pool = Executors.newFixedThreadPool(
                2, Thread.ofPlatform().name("transfer-cancel-race-", 0).factory());
        try {
            for (int round = 0; round < rounds; round++) {
                String id = "cancel-" + round;
                InMemoryTransferLedger ledger = opened(id);
                runAgainstClose(pool, ledger, id, () -> ledger.requestCancel(TENANT, id, "stop", Instant.now()));
                assertEquals(
                        State.COMPLETED,
                        ledger.find(TENANT, id).orElseThrow().state(),
                        "round " + round + ": a late cancel instruction put the closed row back in flight");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static void runAgainstClose(
            ExecutorService pool, InMemoryTransferLedger ledger, String id, Runnable lateWrite)
            throws InterruptedException {
        CyclicBarrier barrier = new CyclicBarrier(2);
        CountDownLatch done = new CountDownLatch(2);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        pool.submit(() -> {
            try {
                barrier.await();
                lateWrite.run();
            } catch (Throwable thrown) {
                failure.compareAndSet(null, thrown);
            } finally {
                done.countDown();
            }
        });
        pool.submit(() -> {
            try {
                barrier.await();
                ledger.finished(TENANT, id, State.COMPLETED, 1L, null, "done", Instant.now());
            } catch (Throwable thrown) {
                failure.compareAndSet(null, thrown);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS), "a racing write did not return");
        if (failure.get() != null) {
            throw new AssertionError("a racing write failed", failure.get());
        }
    }

    private static InMemoryTransferLedger opened(String id) {
        InMemoryTransferLedger ledger = new InMemoryTransferLedger();
        ledger.opened(
                Transfer.beginning(id, TENANT, AGENT, FileDirection.PULL, "apps", "race.bin", 0L, "", Instant.now()));
        return ledger;
    }
}

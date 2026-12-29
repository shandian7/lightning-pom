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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.CommandAbortStore.Instruction;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * Conformance suite every {@link CommandAbortStore} implementation has to pass, memory and database alike.
 *
 * <p>What the two deliveries have to agree on is narrower than the transfer ledger's: this store holds
 * decisions, not lifecycle. So the rules are about whose decision a row is, which request wins, when a row
 * stops being evidence, and what one tenant may not do to another's instruction.
 */
public abstract class CommandAbortStoreTck {

    protected static final Instant BASE_INSTANT = Instant.parse("2026-11-07T00:00:00Z");
    protected static final Duration KEEP = Duration.ofHours(4);
    protected static final TenantId TENANT = TenantId.STANDALONE;
    protected static final AgentId AGENT = AgentId.random();

    protected abstract CommandAbortStore freshStore();

    @Test
    void anInstructionIsReadBackByTheTenantThatFiledIt() {
        CommandAbortStore store = freshStore();
        String id = command();

        assertTrue(store.request(TENANT, AGENT, id, "operator asked", BASE_INSTANT));

        Instruction filed = store.find(TENANT, id).orElseThrow();
        assertEquals(AGENT, filed.agent());
        assertEquals(id, filed.commandId());
        assertEquals("operator asked", filed.reason());
        assertEquals(BASE_INSTANT, filed.requestedAt());
    }

    /**
     * One id names one row for the whole deployment, so a second tenant filing the same id is a collision.
     * The transfer ledger's suite caught both adapters answering this in two different wrong ways; the rule
     * here is the same one, and the original decision has to survive the attempt.
     */
    @Test
    void anIdAlreadyFiledByAnotherTenantIsRefusedRatherThanRewritten() {
        CommandAbortStore store = freshStore();
        String id = command();
        TenantId other = new TenantId(UUID.randomUUID());
        store.request(TENANT, AGENT, id, "first", BASE_INSTANT);

        assertFalse(
                store.request(other, AgentId.random(), id, "second", BASE_INSTANT.plusSeconds(1)),
                "a collision was answered as if it had been filed");

        Instruction still = store.find(TENANT, id).orElseThrow();
        assertEquals(AGENT, still.agent(), "the row was retargeted to the tenant that collided");
        assertEquals("first", still.reason());
        assertEquals(BASE_INSTANT, still.requestedAt());
        assertFalse(store.find(other, id).isPresent(), "the colliding tenant can read a row it does not own");
    }

    @Test
    void aSecondRequestFromTheSameTenantReplacesTheReasonAndTheTime() {
        CommandAbortStore store = freshStore();
        String id = command();
        store.request(TENANT, AGENT, id, "first", BASE_INSTANT);

        assertTrue(store.request(TENANT, AGENT, id, "better reason", BASE_INSTANT.plusSeconds(60)));

        Instruction filed = store.find(TENANT, id).orElseThrow();
        assertEquals("better reason", filed.reason(), "newest wins: the operator meant the second request");
        assertEquals(
                BASE_INSTANT.plusSeconds(60),
                filed.requestedAt(),
                "the age moves with the request, so a collector cannot sweep a row a driver still has to read");
    }

    @Test
    void markingDeliveredReportsWhetherThereWasAPendingInstructionAndKeepsTheEvidence() {
        CommandAbortStore store = freshStore();
        String id = command();
        store.request(TENANT, AGENT, id, "stop", BASE_INSTANT);
        Instant deliveredAt = BASE_INSTANT.plusSeconds(30);

        assertTrue(store.markDelivered(TENANT, id, deliveredAt));
        assertFalse(
                store.markDelivered(TENANT, id, deliveredAt.plusSeconds(1)),
                "a second mark reports a delivery that did not happen");

        Instruction row = store.find(TENANT, id).orElseThrow();
        assertEquals(
                CommandAbortStore.InstructionState.DELIVERED,
                row.state(),
                "the row stays as evidence: deleting it here is what made a delivered stop look like an expired one");
        assertEquals(deliveredAt, row.stateAt(), "stateAt is the delivery time, not the filing time");
        assertEquals(BASE_INSTANT, row.requestedAt(), "the filing time is still the filing time");
    }

    /** A new request is a new decision, so it goes back to waiting even if an earlier one was delivered. */
    @Test
    void aSecondFilingAfterDeliveryIsPendingAgain() {
        CommandAbortStore store = freshStore();
        String id = command();
        store.request(TENANT, AGENT, id, "stop", BASE_INSTANT);
        store.markDelivered(TENANT, id, BASE_INSTANT.plusSeconds(30));

        Instant again = BASE_INSTANT.plusSeconds(60);
        assertTrue(store.request(TENANT, AGENT, id, "stop again", again));

        Instruction row = store.find(TENANT, id).orElseThrow();
        assertEquals(CommandAbortStore.InstructionState.PENDING, row.state());
        assertEquals(again, row.stateAt());
        assertEquals("stop again", row.reason());
    }

    /** A terminal row is evidence for one window, then the collector takes it like any other row. */
    @Test
    void aTerminalRowIsCollectedAfterTheSameWindow() {
        CommandAbortStore store = freshStore();
        String id = command();
        store.request(TENANT, AGENT, id, "stop", BASE_INSTANT);
        store.markDelivered(TENANT, id, BASE_INSTANT.plusSeconds(30));

        assertEquals(
                0,
                store.collect(BASE_INSTANT.plusSeconds(30 + KEEP.toSeconds()), KEEP),
                "a row delivered exactly at the cutoff is still inside the window, so the cut is strict");
        assertTrue(store.find(TENANT, id).isPresent());

        store.collect(BASE_INSTANT.plusSeconds(31 + KEEP.toSeconds()), KEEP);
        assertFalse(
                store.find(TENANT, id).isPresent(), "a terminal row kept forever would grow the table without bound");
    }

    @Test
    void anotherTenantCannotReadTheInstruction() {
        CommandAbortStore store = freshStore();
        String id = command();
        TenantId other = new TenantId(UUID.randomUUID());
        store.request(TENANT, AGENT, id, "stop", BASE_INSTANT);

        assertFalse(
                store.find(other, id).isPresent(), "a tenant read an instruction filed for somebody else's command");
    }

    @Test
    void anotherTenantCannotMarkTheInstructionDelivered() {
        CommandAbortStore store = freshStore();
        String id = command();
        TenantId other = new TenantId(UUID.randomUUID());
        store.request(TENANT, AGENT, id, "stop", BASE_INSTANT);

        assertFalse(
                store.markDelivered(other, id, BASE_INSTANT.plusSeconds(5)),
                "another tenant's mark reported a delivery it cannot make");
        assertEquals(
                CommandAbortStore.InstructionState.PENDING,
                store.find(TENANT, id).orElseThrow().state(),
                "another tenant's mark changed the owner's instruction");
    }

    /**
     * Both engines hold the same width rule at the storage boundary: MySQL runs STRICT_TRANS_TABLES and
     * refuses an over-long value where SQLite accepts it, and an operator's reason is free-form text.
     */
    @Test
    void anOverlongReasonIsClippedAtTheStorageBoundary() {
        CommandAbortStore store = freshStore();
        String id = command();
        String tooLong = "x".repeat(CommandAbortStore.MAX_ROW_TEXT_CHARS + 100);

        store.request(TENANT, AGENT, id, tooLong, BASE_INSTANT);

        assertEquals(
                CommandAbortStore.MAX_ROW_TEXT_CHARS,
                store.find(TENANT, id).orElseThrow().reason().length(),
                "the row carries what a row can hold, on both engines");
    }

    @Test
    void theCollectorExpiresOnlyInstructionsOlderThanTheWindowAndKeepsThemReadable() {
        CommandAbortStore store = freshStore();
        String stale = command();
        String fresh = command();
        String boundary = command();
        Instant now = BASE_INSTANT.plusSeconds(KEEP.toSeconds() + 1);
        Instant cutoff = now.minus(KEEP);
        store.request(TENANT, AGENT, stale, "old", BASE_INSTANT);
        store.request(TENANT, AGENT, fresh, "new", BASE_INSTANT.plusSeconds(60));
        // The row sitting exactly on the cut is what makes the comparison's direction load-bearing: without
        // it, "strictly older than the cutoff" and "not newer than it" differ on no data this suite has.
        store.request(TENANT, AGENT, boundary, "on the cut", cutoff);

        assertEquals(1, store.collect(now, KEEP));

        assertEquals(
                CommandAbortStore.InstructionState.EXPIRED,
                store.find(TENANT, stale).orElseThrow().state(),
                "an instruction nobody consumed is expired, not vanished: the operator has to be able to read that");
        assertEquals(now, store.find(TENANT, stale).orElseThrow().stateAt());
        assertEquals(
                CommandAbortStore.InstructionState.PENDING,
                store.find(TENANT, fresh).orElseThrow().state(),
                "the collector expired a row still inside the window");
        assertEquals(
                CommandAbortStore.InstructionState.PENDING,
                store.find(TENANT, boundary).orElseThrow().state(),
                "a row filed exactly at the cutoff is still inside the window, so the cut is strict");
        assertEquals(0, store.collect(BASE_INSTANT.plusSeconds(KEEP.toSeconds()), KEEP));
    }

    @Test
    void aCommandNobodyAskedAboutHasNoInstruction() {
        CommandAbortStore store = freshStore();
        String id = command();

        assertFalse(store.find(TENANT, id).isPresent());
        assertFalse(store.markDelivered(TENANT, id, BASE_INSTANT));
    }

    /**
     * Ownership is decided by the write, not by a read before it. A tenant refreshing its own instruction must
     * not overwrite a row that was cleared and re-filed by somebody else in the window between its read and its
     * write: the database asks that in its UPDATE's WHERE clause, and the memory adapter has to ask it too.
     *
     * <p>The interleaving is not ours to choose, so this is a storm rather than a scripted race. The invariant
     * is checked after every filing that returned true — the filer must still be able to read its own row. A
     * stolen id shows up as a filing that succeeded and then read back empty.
     */
    @Test
    void aRefreshCannotStealAnIdAnotherTenantJustFiled()
            throws InterruptedException, ExecutionException, TimeoutException {
        CommandAbortStore store = freshStore();
        TenantId other = new TenantId(UUID.randomUUID());
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(
                2, Thread.ofPlatform().name("command-abort-tck-", 0).factory())) {
            for (int round = 0; round < 25 && failure.get() == null; round++) {
                String id = command();
                assertTrue(store.request(TENANT, AGENT, id, "first owner", BASE_INSTANT));
                CyclicBarrier barrier = new CyclicBarrier(2);
                Future<?> refresher = pool.submit(() -> refreshOwnInstruction(store, id, barrier, failure));
                Future<?> reclaimer = pool.submit(() -> reclaimAndWatchSecondOwner(store, other, id, barrier, failure));
                refresher.get(30, TimeUnit.SECONDS);
                reclaimer.get(30, TimeUnit.SECONDS);
            }
        }
        if (failure.get() != null) {
            throw new AssertionError("concurrent ownership of one command id", failure.get());
        }
    }

    private static void refreshOwnInstruction(
            CommandAbortStore store, String id, CyclicBarrier barrier, AtomicReference<Throwable> failure) {
        try {
            barrier.await();
            for (int i = 0; i < 40; i++) {
                store.request(TENANT, AGENT, id, "refresh", BASE_INSTANT);
            }
        } catch (Exception | Error t) {
            failure.compareAndSet(null, t);
        }
    }

    private static void reclaimAndWatchSecondOwner(
            CommandAbortStore store,
            TenantId other,
            String id,
            CyclicBarrier barrier,
            AtomicReference<Throwable> failure) {
        try {
            barrier.await();
            for (int i = 0; i < 40; i++) {
                // Rows are no longer deleted on delivery, so the only way an id becomes free
                // again is the collector: one pass expires it, the next takes the terminal row.
                Instant far = BASE_INSTANT.plusSeconds(KEEP.toSeconds() * 4);
                store.collect(far, KEEP);
                store.collect(far.plus(KEEP).plusSeconds(1), KEEP);
                if (store.request(other, AGENT, id, "second owner", BASE_INSTANT)) {
                    watchSecondOwner(store, other, id, failure);
                }
            }
        } catch (Exception | Error t) {
            failure.compareAndSet(null, t);
        }
    }

    private static void watchSecondOwner(
            CommandAbortStore store, TenantId other, String id, AtomicReference<Throwable> failure) {
        // Keep watching for a moment rather than reading once: a refresh that read
        // the row before this filing lands its write a few microseconds later, and a
        // single read would step over the very window this is asking about.
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2);
        while (System.nanoTime() < deadline && failure.get() == null) {
            if (store.find(other, id).isEmpty()) {
                failure.compareAndSet(
                        null, new AssertionError("a filing that returned true read back empty: the id was stolen"));
            }
        }
    }

    protected static String command() {
        return "c-" + UUID.randomUUID();
    }
}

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
package com.lightningpom.platform.infra.standalone.abort;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.RunningCommandStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * The report is a snapshot, not add-and-remove calls, so concurrent reports for one agent have to land as
 * exactly one row per command and never throw. The single-{@code compute} form answers that without a
 * read-then-put window; the assertion here pins the snapshot invariant rather than a particular interleaving,
 * which is the part a future rewrite could break.
 */
class InMemoryRunningCommandStoreConcurrencyTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId AGENT = AgentId.random();

    @Test
    void concurrentReportsKeepOneRowPerCommand() throws Exception {
        InMemoryRunningCommandStore store = new InMemoryRunningCommandStore();
        List<String> commands = List.of("c-1", "c-2", "c-3");
        int threads = 8;
        Instant base = Instant.parse("2026-11-10T10:00:00Z");
        Set<Instant> timestamps =
                IntStream.range(0, threads).mapToObj(i -> base.plusSeconds(i)).collect(Collectors.toSet());

        ExecutorService pool = Executors.newFixedThreadPool(
                threads, Thread.ofPlatform().name("running-command-report-", 0).factory());
        CyclicBarrier barrier = new CyclicBarrier(threads);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try {
            for (int i = 0; i < threads; i++) {
                final Instant at = base.plusSeconds(i);
                pool.submit(() -> {
                    try {
                        barrier.await();
                        store.report(TENANT, AGENT, commands, at);
                    } catch (Throwable t) {
                        failure.compareAndSet(null, t);
                    }
                });
            }
        } finally {
            pool.shutdown();
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS), "a concurrent report did not return");
        }
        if (failure.get() != null) {
            throw new AssertionError("a concurrent report threw", failure.get());
        }

        List<RunningCommandStore.Running> rows = store.list(TENANT, AGENT, 100);
        assertEquals(
                commands.size(),
                rows.size(),
                "concurrent reports of the same set must land as one row per command, got " + rows);
        for (RunningCommandStore.Running row : rows) {
            assertTrue(commands.contains(row.commandId()), "an unexpected command appeared: " + row.commandId());
            assertTrue(
                    timestamps.contains(row.firstReportedAt()),
                    "firstReportedAt must be one of the reported instants: " + row.firstReportedAt());
            assertTrue(
                    timestamps.contains(row.reportedAt()),
                    "reportedAt must be one of the reported instants: " + row.reportedAt());
        }
    }

    /**
     * Different lists per thread, so the removal half of a report actually runs: with one shared list every row
     * is in every report and nothing is ever a candidate for removal, which is why the sibling test cannot see
     * that half at all. The interleaving is not ours to choose, so the judgement is the invariants that hold
     * under any of them, plus a final single-threaded report that must leave exactly its own list — that last
     * one pins removal still happening, so "fixing" the race by deleting the removal loop reds here.
     */
    @Test
    void concurrentReportsOfDifferentListsStillRemoveWhatNobodyReportsAnymore() throws Exception {
        InMemoryRunningCommandStore store = new InMemoryRunningCommandStore();
        int threads = 8;
        int rounds = 60;
        Instant base = Instant.parse("2026-11-10T11:00:00Z");
        Set<String> union = new HashSet<>();
        union.add("c-shared");
        for (int i = 0; i < threads; i++) {
            union.add("c-" + i);
        }

        ExecutorService pool = Executors.newFixedThreadPool(
                threads,
                Thread.ofPlatform().name("running-command-diff-report-", 0).factory());
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try {
            for (int round = 0; round < rounds; round++) {
                CyclicBarrier barrier = new CyclicBarrier(threads);
                List<Future<?>> done = new ArrayList<>();
                for (int i = 0; i < threads; i++) {
                    final List<String> mine = List.of("c-shared", "c-" + i);
                    final Instant at = base.plusMillis(round * 10L + i);
                    done.add(pool.submit(() -> {
                        try {
                            barrier.await();
                            store.report(TENANT, AGENT, mine, at);
                        } catch (Throwable t) {
                            failure.compareAndSet(null, t);
                        }
                    }));
                }
                for (Future<?> f : done) {
                    f.get(30, TimeUnit.SECONDS);
                }
            }
        } finally {
            pool.shutdown();
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS), "a concurrent report did not return");
        }
        if (failure.get() != null) {
            throw new AssertionError("a concurrent report of differing lists threw", failure.get());
        }
        for (RunningCommandStore.Running row : store.list(TENANT, AGENT, 100)) {
            assertTrue(union.contains(row.commandId()), "a row nobody reported: " + row.commandId());
        }

        store.report(TENANT, AGENT, List.of("c-final"), base.plusSeconds(60));
        List<RunningCommandStore.Running> after = store.list(TENANT, AGENT, 100);
        assertEquals(1, after.size(), "a report removes what it no longer names, got " + after);
        assertEquals("c-final", after.getFirst().commandId());
    }
}

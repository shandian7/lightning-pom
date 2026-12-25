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
package com.lightningpom.core.concurrency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class BoundedContextExecutorTest {

    @Test
    void mdcIsCapturedAtSubmitTimeAndCrossesToTheWorker() throws Exception {
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
                BoundedContextExecutor executor = new BoundedContextExecutor(workers, 4)) {
            MDC.put("X-Request-Id", "req-1");
            try {
                AtomicReference<String> first = new AtomicReference<>();
                CountDownLatch firstDone = new CountDownLatch(1);
                executor.execute(() -> {
                    first.set(MDC.get("X-Request-Id"));
                    firstDone.countDown();
                });
                assertTrue(firstDone.await(5, TimeUnit.SECONDS));
                assertEquals("req-1", first.get());

                // the snapshot travels with the submission, so clearing the caller's map changes the next one
                MDC.clear();
                AtomicReference<String> second = new AtomicReference<>("unset");
                CountDownLatch secondDone = new CountDownLatch(1);
                executor.execute(() -> {
                    second.set(MDC.get("X-Request-Id"));
                    secondDone.countDown();
                });
                assertTrue(secondDone.await(5, TimeUnit.SECONDS));
                assertNull(second.get(), "a later submission must not inherit an earlier request's MDC");
            } finally {
                MDC.clear();
            }
        }
    }

    @Test
    void aTaskMdCDoesNotLeakOntoAReusedThread() throws Exception {
        // one platform thread is reused across tasks, which is where a missing finally-clear would show up
        try (ExecutorService workers = Executors.newFixedThreadPool(1);
                BoundedContextExecutor executor = new BoundedContextExecutor(workers, 4)) {
            CountDownLatch done = new CountDownLatch(1);
            executor.execute(() -> {
                MDC.put("leaked-by-task", "yes");
                done.countDown();
            });
            assertTrue(done.await(5, TimeUnit.SECONDS));

            AtomicReference<String> leftover = new AtomicReference<>("unset");
            CountDownLatch secondDone = new CountDownLatch(1);
            executor.execute(() -> {
                leftover.set(MDC.get("leaked-by-task"));
                secondDone.countDown();
            });
            assertTrue(secondDone.await(5, TimeUnit.SECONDS));
            assertNull(leftover.get(), "the wrapper must clear the worker's MDC before the thread is reused");
        }
    }

    @Test
    void permissionContextCrossesToTheWorker() throws Exception {
        PermissionSnapshot snapshot = new PermissionSnapshot(Set.of(), Set.of(), Set.of(), Map.of(), false, List.of());
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
                BoundedContextExecutor executor = new BoundedContextExecutor(workers, 4)) {
            AtomicReference<PermissionContext.ContextState> state = new AtomicReference<>();
            CountDownLatch done = new CountDownLatch(1);
            PermissionContext.callWith(snapshot, () -> {
                executor.execute(() -> {
                    state.set(PermissionContext.currentContext().state());
                    done.countDown();
                });
                return null;
            });
            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertEquals(PermissionContext.ContextState.BOUND, state.get());
        }
    }

    @Test
    void submitCarriesContextAndReturnsTheResult() throws Exception {
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
                BoundedContextExecutor executor = new BoundedContextExecutor(workers, 4)) {
            MDC.put("X-Request-Id", "req-submit");
            try {
                var future = executor.submit(() -> MDC.get("X-Request-Id"));
                assertEquals("req-submit", future.get(5, TimeUnit.SECONDS));
            } finally {
                MDC.clear();
            }
        }
    }

    @Test
    void boundsConcurrentExecutionToThePermitCap() throws Exception {
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
                BoundedContextExecutor executor = new BoundedContextExecutor(workers, 2)) {
            int tasks = 6;
            AtomicInteger active = new AtomicInteger();
            AtomicInteger peak = new AtomicInteger();
            CountDownLatch done = new CountDownLatch(tasks);
            for (int index = 0; index < tasks; index++) {
                executor.execute(() -> {
                    int now = active.incrementAndGet();
                    peak.accumulateAndGet(now, Math::max);
                    try {
                        Thread.sleep(10);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                    active.decrementAndGet();
                    done.countDown();
                });
            }
            assertTrue(done.await(10, TimeUnit.SECONDS));
            assertEquals(2, peak.get(), "no more than maxRunning tasks may execute at once");
        }
    }

    @Test
    void refusesWorkAfterClose() {
        ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
        BoundedContextExecutor executor = new BoundedContextExecutor(workers, 1);
        executor.close();
        assertTrue(executor.isClosed());
        assertThrows(RejectedExecutionException.class, () -> executor.execute(() -> {}));
    }

    @Test
    void shutdownNowInterruptsRunningWorkAndRefusesNewSubmissions() throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(1);
        BoundedContextExecutor executor = new BoundedContextExecutor(workers, 1);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        AtomicReference<Boolean> interrupted = new AtomicReference<>(false);
        executor.execute(() -> {
            started.countDown();
            try {
                Thread.sleep(30_000);
            } catch (InterruptedException _) {
                interrupted.set(true);
            }
            finished.countDown();
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        executor.shutdownNow();
        assertTrue(finished.await(5, TimeUnit.SECONDS), "the running task must be released by the interrupt");
        assertEquals(Boolean.TRUE, interrupted.get());
        assertThrows(RejectedExecutionException.class, () -> executor.execute(() -> {}));
    }

    @Test
    void workQueuedBeforeCloseStillRuns() throws Exception {
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
                BoundedContextExecutor executor = new BoundedContextExecutor(workers, 1)) {
            CountDownLatch done = new CountDownLatch(1);
            executor.execute(done::countDown);
            executor.close();
            assertTrue(done.await(5, TimeUnit.SECONDS), "close waits for work that was already submitted");
        }
    }

    @Test
    void rejectsAZeroPermitCap() {
        ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
        try (workers) {
            assertThrows(IllegalArgumentException.class, () -> new BoundedContextExecutor(workers, 0));
        }
    }
}

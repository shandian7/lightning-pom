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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class ContextSnapshotTest {

    @Test
    void carriesTheSubmittersPermissionAndMdcToTheWorker() throws Exception {
        PermissionSnapshot snapshot = new PermissionSnapshot(Set.of(), Set.of(), Set.of(), Map.of(), false, List.of());
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            MDC.put("X-Request-Id", "req-snapshot");
            try {
                AtomicReference<PermissionContext.ContextState> state = new AtomicReference<>();
                AtomicReference<String> seen = new AtomicReference<>();
                CountDownLatch done = new CountDownLatch(1);
                PermissionContext.callWith(snapshot, () -> {
                    pool.execute(ContextSnapshot.capture().wrap(() -> {
                        state.set(PermissionContext.currentContext().state());
                        seen.set(MDC.get("X-Request-Id"));
                        done.countDown();
                    }));
                    return null;
                });
                assertTrue(done.await(5, TimeUnit.SECONDS));
                assertEquals(PermissionContext.ContextState.BOUND, state.get());
                assertEquals("req-snapshot", seen.get());
            } finally {
                MDC.clear();
            }
        }
    }

    @Test
    void aWrappedTaskDoesNotLeaveItsMdcOnAReusedThread() throws Exception {
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            CountDownLatch firstDone = new CountDownLatch(1);
            pool.execute(ContextSnapshot.capture().wrap(() -> {
                MDC.put("task-local", "leftover");
                firstDone.countDown();
            }));
            assertTrue(firstDone.await(5, TimeUnit.SECONDS));

            AtomicReference<String> seen = new AtomicReference<>("unset");
            CountDownLatch secondDone = new CountDownLatch(1);
            pool.execute(ContextSnapshot.capture().wrap(() -> {
                seen.set(MDC.get("task-local"));
                secondDone.countDown();
            }));
            assertTrue(secondDone.await(5, TimeUnit.SECONDS));
            assertNull(seen.get(), "the wrapper must clear the worker's MDC once its task ends");
        }
    }
}

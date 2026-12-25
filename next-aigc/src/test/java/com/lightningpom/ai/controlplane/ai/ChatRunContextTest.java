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
package com.lightningpom.ai.controlplane.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ChatRunContextTest {

    @Test
    void cancellationIsIdempotentAndClosesHandlesRegisteredAfterCancellation() {
        ChatRunContext run = new ChatRunContext("run-1");
        AtomicInteger closes = new AtomicInteger();
        AutoCloseable handle = closes::incrementAndGet;
        run.registerCancellation(handle);
        run.cancel();
        run.cancel();
        run.registerCancellation(handle);
        assertTrue(run.cancelled());
        assertEquals(2, closes.get());
    }

    @Test
    void finishClosesResourcesWithoutMarkingCancelled() {
        ChatRunContext run = new ChatRunContext("run-2");
        AtomicInteger closes = new AtomicInteger();
        run.registerCancellation(closes::incrementAndGet);
        run.finish();
        run.finish();
        assertEquals(1, closes.get());
        assertTrue(!run.cancelled());
        assertTrue(run.finished());
    }
}

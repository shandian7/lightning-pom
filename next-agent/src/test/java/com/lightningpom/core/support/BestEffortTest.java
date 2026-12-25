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
package com.lightningpom.core.support;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class BestEffortTest {

    @Test
    void closeIgnoresNullAndLogsFailuresInsteadOfThrowing() {
        assertDoesNotThrow(() -> BestEffort.close(null, "absent resource"));
        AutoCloseable broken = () -> {
            throw new IOException("already closed");
        };
        assertDoesNotThrow(() -> BestEffort.close(broken, "broken resource"));
    }

    @Test
    void closeStillClosesAHealthyResource() {
        AtomicBoolean closed = new AtomicBoolean();
        BestEffort.close(() -> closed.set(true), "healthy resource");
        assertTrue(closed.get());
    }

    @Test
    void runExecutesTheActionAndSwallowsBothCheckedAndRuntimeFailures() {
        AtomicBoolean ran = new AtomicBoolean();
        BestEffort.run("record something", () -> ran.set(true));
        assertTrue(ran.get());

        assertDoesNotThrow(() -> BestEffort.run("checked failure", () -> {
            throw new IOException("gone");
        }));
        assertDoesNotThrow(() -> BestEffort.run("runtime failure", () -> {
            throw new IllegalStateException("broken");
        }));
    }
}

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
package com.lightningpom.core.process;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * The promise behind the descendant walk, against real processes.
 *
 * <p>The backlog's Windows item is about exactly this: a service-style command leaves children behind, and
 * killing only the direct child strands them on the customer's machine. {@link ProcessTermination} walks
 * descendants and sweeps twice, so the cases plant a tree - a shell with two sleeping grandchildren - prove
 * the tree exists before the kill, then that nothing in it survives the bounded TERM/KILL ladder. What this
 * cannot speak to is the part that only exists on Windows: a Job Object would be the complete answer there,
 * and no JVM call here can substitute for one. That gap is recorded rather than claimed.
 */
class ProcessTerminationTreeTest {

    private static final Duration GRACE = Duration.ofSeconds(2);

    @Test
    void terminateTakesEveryDescendantNotJustTheDirectChild() throws Exception {
        Process shell = new ProcessBuilder("/bin/sh", "-c", "sleep 40 & sleep 40 & wait").start();
        try {
            List<ProcessHandle> tree = awaitDescendants(shell, 2);
            assertEquals(2, tree.size(), "the fixture really planted two grandchildren");

            assertTrue(ProcessTermination.terminate(shell, GRACE));
            assertFalse(shell.isAlive());
            assertEquals(
                    0,
                    aliveDescendants(shell),
                    "a survivor would keep running with the pipes this side is about to close");
        } finally {
            if (shell.isAlive()) {
                shell.destroyForcibly();
            }
        }
    }

    @Test
    void aSingleChildWithNoChildrenIsTakenToo() throws Exception {
        Process sleeper = new ProcessBuilder("sleep", "40").start();
        try {
            assertTrue(ProcessTermination.terminate(sleeper, GRACE));
            assertFalse(sleeper.isAlive());
        } finally {
            if (sleeper.isAlive()) {
                sleeper.destroyForcibly();
            }
        }
    }

    /** Waits until the shell has actually forked its children, so the count is the tree, not a race. */
    private static List<ProcessHandle> awaitDescendants(Process process, int expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            List<ProcessHandle> descendants =
                    new ArrayList<>(process.toHandle().descendants().toList());
            if (descendants.size() >= expected) {
                return descendants;
            }
            Thread.sleep(25);
        }
        throw new IllegalStateException("the fixture never showed " + expected + " descendants; saw "
                + process.toHandle().descendants().count());
    }

    private static long aliveDescendants(Process process) {
        return process.toHandle().descendants().filter(ProcessHandle::isAlive).count();
    }
}

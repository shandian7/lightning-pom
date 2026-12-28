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
package com.lightningpom.runner;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** The wait shape every build child shares: poll against the deadline and the cancel flag, then reap the pipes. */
final class BuildWait {

    private BuildWait() {}

    /**
     * Waits out one child. A cancellation is answered with {@code CANCELLED} and a missed deadline with
     * {@code TIMED_OUT}; both kill the child's whole tree first, so neither leaves descendants behind.
     */
    static void untilExit(
            Process process, Instant deadline, BooleanSupplier cancelled, String cancelMessage, String timeoutMessage)
            throws InterruptedException {
        while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
            if (cancelled != null && cancelled.getAsBoolean()) {
                throw BuildProcesses.cancelled(process, cancelMessage);
            }
            if (Instant.now().isAfter(deadline)) {
                throw BuildProcesses.timedOut(process, timeoutMessage);
            }
        }
    }

    /**
     * One short command whose whole answer is the point: it is waited for against the build's deadline and the
     * cancel flag, its merged output is returned, and its pipes are closed on every exit path.
     */
    static CommandOutput runCommand(ProcessBuilder builder, Instant deadline, BooleanSupplier cancelled)
            throws IOException, InterruptedException {
        Process process = builder.start();
        try {
            untilExit(
                    process,
                    deadline,
                    cancelled,
                    "the control plane cancelled the build",
                    "the deadline killed the build");
            return new CommandOutput(
                    process.exitValue(),
                    new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim());
        } finally {
            BuildProcesses.closePipes(process);
        }
    }
}

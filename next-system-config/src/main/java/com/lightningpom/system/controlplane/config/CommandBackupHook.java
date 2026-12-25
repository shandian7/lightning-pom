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
package com.lightningpom.system.controlplane.config;

import com.lightningpom.core.system.BackupHook;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The deployment's own backup command, run bounded and reported.
 *
 * <p>The shared kernel keeps the same hook for the control plane's own configuration; it is not visible across
 * a module boundary, so this service carries the copy its upgrade centre needs.
 */
final class CommandBackupHook implements BackupHook {
    private static final Logger log = LoggerFactory.getLogger(CommandBackupHook.class);
    private static final int MAX_OUTPUT_BYTES = 64 * 1024;

    private final List<String> command;
    private final Duration timeout;

    CommandBackupHook(List<String> command, Duration timeout) {
        this.command = List.copyOf(command);
        this.timeout = timeout;
    }

    @Override
    public Optional<String> backup(String reason) {
        Process process;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
        } catch (IOException refused) {
            throw new IllegalStateException("the backup command could not start: " + refused.getMessage(), refused);
        }

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Thread drain = Thread.ofVirtual().name("backup-command-output").start(() -> drain(process, output));
        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                destroyTree(process);
                awaitDrain(drain);
                throw new IllegalStateException(
                        "the backup command did not finish within " + timeout.toSeconds() + " seconds");
            }
        } catch (InterruptedException interrupted) {
            destroyTree(process);
            awaitDrain(drain);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("the backup command was interrupted", interrupted);
        }
        awaitDrain(drain);

        int code = process.exitValue();
        String printed = output.toString(StandardCharsets.UTF_8).trim();
        if (code != 0) {
            throw new IllegalStateException("the backup command exited " + code + ": " + printed);
        }
        log.info("backup command completed for {}{}", reason, printed.isEmpty() ? "" : ": " + printed);
        return printed.isEmpty() ? Optional.of("the backup command reported success") : Optional.of(printed);
    }

    private static void drain(Process process, ByteArrayOutputStream output) {
        try (InputStream in = process.getInputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                int kept = Math.min(read, MAX_OUTPUT_BYTES - output.size());
                if (kept > 0) {
                    output.write(buffer, 0, kept);
                }
            }
        } catch (IOException bestEffortFailure) {
            // The exit code or timeout is the answer when the pipe closes early.

            System.getLogger(CommandBackupHook.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    private static void destroyTree(Process process) {
        try {
            process.toHandle().descendants().forEach(ProcessHandle::destroyForcibly);
        } catch (UnsupportedOperationException | SecurityException refused) {
            // The platform refused the walk; the direct destroy below is still the baseline. Catch the
            // concrete types rather than RuntimeException: the architecture ledger counts those clauses.

            System.getLogger(CommandBackupHook.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", refused);
        }
        process.destroyForcibly();
    }

    private static void awaitDrain(Thread drain) {
        try {
            drain.join(1500);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        } finally {
            drain.interrupt();
        }
    }
}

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

import com.lightningpom.core.system.RestartHook;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The deployment-side {@link RestartHook} that really asks a service manager to restart the control plane
 * A configured command is the deployment's own answer - {@code systemctl
 * restart lightningpom-control-plane}, a WinSW {@code restart}, or the delivery's {@code bin/restart.sh} - and
 * this class only runs it honestly: bounded, with its output and exit code reported, never claiming a restart
 * that was refused or timed out.
 *
 * <p>The command is split on whitespace rather than through a shell: a restart command is deployment
 * configuration, not request input, and running it without a shell keeps a space in a path from becoming an
 * argv boundary the operator did not intend. A deployment that needs a shell runs its own script - which is
 * exactly what the delivery's {@code bin/restart.sh} is for.
 *
 * <p>Returning {@code true} means only "the command ran and exited zero", i.e. the restart was requested. The
 * executor still waits for the new process to declare the outcome through {@code UpgradeOutcomeReporter}; a
 * zero exit here is not a claim that the process came back.
 */
final class CommandRestartHook implements RestartHook {

    private static final Logger log = LoggerFactory.getLogger(CommandRestartHook.class);

    private final List<String> command;
    private final Duration timeout;

    CommandRestartHook(List<String> command, Duration timeout) {
        this.command = List.copyOf(command);
        this.timeout = timeout;
    }

    /** Splits a configured command line into argv on whitespace; empty lines yield no command. */
    static List<String> parse(String commandLine) {
        if (commandLine == null || commandLine.isBlank()) {
            return List.of();
        }
        List<String> parts = new ArrayList<>();
        for (String part : commandLine.trim().split("\\s+")) {
            if (!part.isEmpty()) {
                parts.add(part);
            }
        }
        return List.copyOf(parts);
    }

    @Override
    public boolean restart(String reason) {
        Process process;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
        } catch (IOException refused) {
            log.error("the restart command could not start for {}: {}", reason, refused.getMessage());
            return false;
        }
        // Wait BEFORE draining the stream: a command that keeps stdout open (a service-manager restart that
        // tails a log, say) would block readAllBytes until it exited, making the timeout meaningless. Bound the
        // wait first, and only read the output of a process that actually finished inside the window.
        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                log.error(
                        "the restart command did not finish within {} for {}; the restart is not confirmed",
                        timeout,
                        reason);
                return false;
            }
        } catch (InterruptedException _) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            log.error("the restart command was interrupted for {}", reason);
            return false;
        }
        String output;
        try {
            output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        } catch (IOException unreadable) {
            log.warn("the restart command's output could not be read for {}: {}", reason, unreadable.getMessage());
            output = "";
        }
        int code = process.exitValue();
        if (code != 0) {
            log.error(
                    "the restart command exited {} for {}: {}",
                    code,
                    reason,
                    output.isEmpty() ? "(no output)" : output);
            return false;
        }
        log.info(
                "restart requested for {} via {}{}", reason, command.getFirst(), output.isEmpty() ? "" : ": " + output);
        return true;
    }
}

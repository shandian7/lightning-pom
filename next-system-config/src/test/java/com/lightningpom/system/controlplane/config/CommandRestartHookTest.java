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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The deployment-side restart seam. A hook that reports success for a command that did not run would
 * make the executor claim an upgrade that never came back, so each way this can fail has its own case.
 */
class CommandRestartHookTest {

    @Test
    void parseSplitsOnWhitespaceAndDropsBlankInput() {
        assertEquals(
                List.of("systemctl", "restart", "lightningpom-control-plane"),
                CommandRestartHook.parse("  systemctl   restart lightningpom-control-plane "));
        assertEquals(List.of(), CommandRestartHook.parse(""));
        assertEquals(List.of(), CommandRestartHook.parse("   "));
        assertEquals(List.of(), CommandRestartHook.parse(null));
    }

    @Test
    void aZeroExitRequestsTheRestart(@TempDir Path dir) throws IOException {
        Path script = script(dir, "exit-0.sh", "echo restarting now\nexit 0\n");
        CommandRestartHook hook = new CommandRestartHook(List.of("/bin/sh", script.toString()), Duration.ofSeconds(5));
        assertTrue(hook.restart("upgrade 1.2.3"));
    }

    @Test
    void aNonZeroExitRefusesTheRestart(@TempDir Path dir) throws IOException {
        Path script = script(dir, "exit-3.sh", "echo systemctl failed\nexit 3\n");
        CommandRestartHook hook = new CommandRestartHook(List.of("/bin/sh", script.toString()), Duration.ofSeconds(5));
        assertFalse(hook.restart("upgrade 1.2.3"));
    }

    @Test
    void aCommandThatOverrunsTheTimeoutIsForciblyStoppedAndRefused(@TempDir Path dir) throws IOException {
        Path script = script(dir, "slow.sh", "sleep 30\n");
        CommandRestartHook hook = new CommandRestartHook(List.of("/bin/sh", script.toString()), Duration.ofMillis(400));
        assertFalse(hook.restart("upgrade 1.2.3"));
    }

    @Test
    void aCommandThatCannotStartIsRefused() {
        CommandRestartHook hook = new CommandRestartHook(List.of("/no/such/restart/binary"), Duration.ofSeconds(5));
        assertFalse(hook.restart("upgrade 1.2.3"));
    }

    private static Path script(Path dir, String name, String body) throws IOException {
        Path file = dir.resolve(name);
        Files.writeString(file, body, StandardCharsets.UTF_8);
        return file;
    }
}

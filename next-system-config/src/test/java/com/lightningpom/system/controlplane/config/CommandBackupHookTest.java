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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CommandBackupHookTest {

    @Test
    void aZeroExitReturnsTheArtifactDescription(@TempDir Path dir) throws IOException {
        Path script = script(dir, "backup.sh", "echo /var/backups/lightningpom.sql\nexit 0\n");
        CommandBackupHook hook = new CommandBackupHook(List.of("/bin/sh", script.toString()), Duration.ofSeconds(5));

        assertEquals(
                "/var/backups/lightningpom.sql", hook.backup("upgrade 1.2.3").orElseThrow());
    }

    @Test
    void aNonZeroExitReportsItsBoundedOutput(@TempDir Path dir) throws IOException {
        Path script = script(dir, "backup.sh", "echo mysqldump failed\nexit 3\n");
        CommandBackupHook hook = new CommandBackupHook(List.of("/bin/sh", script.toString()), Duration.ofSeconds(5));

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> hook.backup("upgrade 1.2.3"));

        assertTrue(refused.getMessage().contains("exited 3"));
        assertTrue(refused.getMessage().contains("mysqldump failed"));
    }

    @Test
    void aCommandThatKeepsStdoutOpenStillHonorsItsTimeout(@TempDir Path dir) throws IOException {
        Path script = script(dir, "slow.sh", "printf 'backup started\\n'\nsleep 3\nprintf 'backup done\\n'\n");
        CommandBackupHook hook = new CommandBackupHook(List.of("/bin/sh", script.toString()), Duration.ofSeconds(1));

        long started = System.nanoTime();
        assertThrows(IllegalStateException.class, () -> hook.backup("timeout verification"));
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;

        assertTrue(elapsedMillis < 2_500, "the one-second backup timeout was bypassed: " + elapsedMillis + "ms");
    }

    @Test
    void outputIsDrainedWithoutGrowingPastItsCap(@TempDir Path dir) throws IOException {
        Path script = script(dir, "noisy.sh", "yes x | head -c 100000\n");
        CommandBackupHook hook = new CommandBackupHook(List.of("/bin/sh", script.toString()), Duration.ofSeconds(5));

        String output = hook.backup("noisy backup").orElseThrow();

        assertTrue(output.length() <= 64 * 1024, "bounded output grew to " + output.length() + " characters");
    }

    @Test
    void aCommandThatCannotStartIsRefused() {
        CommandBackupHook hook = new CommandBackupHook(List.of("/no/such/backup/binary"), Duration.ofSeconds(5));

        assertThrows(IllegalStateException.class, () -> hook.backup("upgrade 1.2.3"));
    }

    private static Path script(Path dir, String name, String body) throws IOException {
        Path file = dir.resolve(name);
        Files.writeString(file, body, StandardCharsets.UTF_8);
        return file;
    }
}

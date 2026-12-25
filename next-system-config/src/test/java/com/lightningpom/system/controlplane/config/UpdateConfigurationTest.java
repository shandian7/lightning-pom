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

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.system.BackupHook;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UpdateConfigurationTest {

    @Test
    void aBackupCommandThatKeepsStdoutOpenStillHonorsItsTimeout(@TempDir Path dir) throws IOException {
        Path script = dir.resolve("slow-backup.sh");
        Files.writeString(
                script,
                "#!/bin/sh\nprintf 'backup started\\n'\nsleep 3\nprintf 'backup done\\n'\n",
                StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"));
        BackupHook hook = new UpdateConfiguration().backupHook(script.toString(), 1);

        long started = System.nanoTime();
        assertThrows(IllegalStateException.class, () -> hook.backup("timeout verification"));
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;

        assertTrue(elapsedMillis < 2_500, "the one-second backup timeout was bypassed: " + elapsedMillis + "ms");
    }
}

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

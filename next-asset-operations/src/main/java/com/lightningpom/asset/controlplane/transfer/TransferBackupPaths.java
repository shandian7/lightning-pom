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
package com.lightningpom.asset.controlplane.transfer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;

/** Backup-ground paths and cleanup for {@link TransferSpool}. */
final class TransferBackupPaths {

    private static final String BACKUP_DIR = "backups";

    private TransferBackupPaths() {}

    static Path allocateBackup(Path directory, UUID releaseId, UUID targetId, String relativePath) {
        Path file = backupGround(directory, releaseId, targetId, relativePath);
        Path parent = file.getParent();
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException e) {
            throw new IllegalStateException("cannot prepare the backup ground at " + file.getParent(), e);
        }
        return file;
    }

    static Path resolveBackup(Path directory, String reference) {
        if (reference == null || reference.isBlank()) {
            throw new IllegalArgumentException("a backup reference is required");
        }
        Path root = directory.resolve(BACKUP_DIR);
        Path file = root.resolve(reference).normalize();
        if (!file.startsWith(root)) {
            throw new IllegalArgumentException("a backup reference leaves the ground: " + reference);
        }
        return file;
    }

    static void discardBackups(Path directory, UUID releaseId) {
        Path release = directory.resolve(BACKUP_DIR).resolve(releaseId.toString());
        deleteTree(release);
    }

    private static Path backupGround(Path directory, UUID releaseId, UUID targetId, String relativePath) {
        Path release = directory.resolve(BACKUP_DIR).resolve(releaseId.toString());
        Path file = release.resolve(targetId.toString()).resolve(relativePath).normalize();
        if (!file.startsWith(release)) {
            throw new IllegalArgumentException("a backup path leaves its release's ground: " + relativePath);
        }
        return file;
    }

    private static void deleteTree(Path root) {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (var tree = Files.walk(root)) {
            for (Path path : tree.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException bestEffortFailure) {
            // The collector and the retention sweep will find it again; failing here would replace the
            // reason the sweep was running with a second one.
            System.getLogger(TransferSpool.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }
}

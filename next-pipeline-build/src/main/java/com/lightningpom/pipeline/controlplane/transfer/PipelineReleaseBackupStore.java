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
package com.lightningpom.pipeline.controlplane.transfer;

import com.lightningpom.core.port.ReleaseBackupStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;

/**
 * The rollback backups on this service's own ground.
 *
 * <p>The port is shared word for word with the asset service - the contract exists twice because the ground does:
 * each process keeps its releases' old content where it can reach it, and a {@code Path} cannot cross an HTTP
 * boundary anyway. This instance answers from a directory of its own, so a release runs and rolls back on the
 * same ground it read.
 *
 * <p>A backup is named by a reference rather than a path, exactly as the contract requires: relative, release- and
 * target-scoped, and checked so a stored reference cannot climb out of the ground when it is resolved again.
 */
public final class PipelineReleaseBackupStore implements ReleaseBackupStore {

    private static final String BACKUP_DIR = "backups";

    private final Path directory;
    private final long maxTotalBytes;

    public PipelineReleaseBackupStore(Path directory, long maxTotalBytes) {
        if (maxTotalBytes <= 0) {
            throw new IllegalArgumentException("the backup ground needs a positive byte budget");
        }
        this.directory = directory;
        this.maxTotalBytes = maxTotalBytes;
    }

    @Override
    public Path groundFor(UUID releaseId, UUID targetId, String relativePath) {
        Path release = releaseGround(releaseId);
        Path file = release.resolve(targetId.toString()).resolve(relativePath).normalize();
        if (!file.startsWith(release)) {
            throw new IllegalArgumentException("a backup path leaves its release's ground: " + relativePath);
        }
        Path parent = file.getParent();
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException cannotPrepare) {
            throw new IllegalStateException("cannot prepare the backup ground at " + file.getParent(), cannotPrepare);
        }
        return file;
    }

    /** Relative, because the row travels between instances and an absolute path names one machine's disk. */
    @Override
    public String referenceFor(UUID releaseId, UUID targetId, String relativePath) {
        return releaseId + "/" + targetId + "/" + relativePath;
    }

    @Override
    public Path resolve(String reference) {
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

    @Override
    public boolean hasRoomFor(long bytes) {
        if (bytes < 0) {
            throw new IllegalArgumentException("a room check cannot ask about a negative size");
        }
        return usedBytes() + bytes <= maxTotalBytes;
    }

    @Override
    public void discardRelease(UUID releaseId) {
        deleteTree(releaseGround(releaseId));
    }

    /** Measured rather than counted: the ground holds whatever the releases left there. */
    private long usedBytes() {
        Path root = directory.resolve(BACKUP_DIR);
        if (!Files.isDirectory(root)) {
            return 0L;
        }
        long total = 0L;
        try (var tree = Files.walk(root)) {
            for (Path path : tree.toList()) {
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    total += Files.size(path);
                }
            }
        } catch (IOException unreadable) {
            // The sweep and the retention window re-measure later; refusing here would replace the reason
            // they run with a second one.
            System.getLogger(PipelineReleaseBackupStore.class.getName())
                    .log(System.Logger.Level.WARNING, "could not measure the backup ground", unreadable);
        }
        return total;
    }

    private Path releaseGround(UUID releaseId) {
        return directory.resolve(BACKUP_DIR).resolve(releaseId.toString());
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
            System.getLogger(PipelineReleaseBackupStore.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort cleanup failed", bestEffortFailure);
        }
    }
}

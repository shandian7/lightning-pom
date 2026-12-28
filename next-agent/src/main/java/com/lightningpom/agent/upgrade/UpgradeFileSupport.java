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
package com.lightningpom.agent.upgrade;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Real-path comparisons, release pruning, tree deletion and digesting for {@link AgentUpgradeWorker}. */
final class UpgradeFileSupport {

    private UpgradeFileSupport() {}

    /**
     * Whether two paths name the same directory. The comparison is by real path on both sides, because
     * the pointer resolves to a real path while the listing hands out the path it was asked for - and
     * those differ whenever one of them crosses a symbolic link (a temporary directory on macOS, a
     * junction on Windows).
     */
    static boolean isSameDirectory(Path one, Path other) {
        if (other == null) {
            return false;
        }
        if (one.equals(other)) {
            return true;
        }
        try {
            return one.toRealPath().equals(other.toRealPath());
        } catch (IOException | RuntimeException _) {
            return false;
        }
    }

    /**
     * The release directory the current pointer names.
     *
     * <p>On POSIX the pointer is a symlink and its target is the release. On Windows it is a junction, which
     * is not a symbolic link - so asking the filesystem whether the path is a symlink answers "no" on
     * every Windows machine, and the cleanup that this method does never ran there. The pointer is therefore
     * resolved by reading what it points at rather than by asking what kind of link it is.
     *
     * <p>The comparison is by real path, so a pointer that names the release directly and one that reaches
     * it through another link are the same release.
     */
    static Path releaseNamedBy(Path current) {
        try {
            Path target = Files.readSymbolicLink(current);
            Path parent = current.getParent();
            Path resolved = parent == null ? target : parent.resolve(target);
            return resolved.toRealPath();
        } catch (IOException | RuntimeException _) {
            try {
                return current.toRealPath();
            } catch (IOException | RuntimeException _) {
                return null;
            }
        }
    }

    static long modified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException _) {
            return 0L;
        }
    }

    static void deleteTree(Path root) throws IOException {
        try (var walk = Files.walk(root)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    static String sha256(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
        byte[] buffer = new byte[64 * 1024];
        try (var in = Files.newInputStream(file)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * Keeps the current release and the newest previous one under {@code releases/}; only runs when the stable
     * {@code current} link exists, so a flat layout is never pruned by guesswork.
     */
    static void cleanupReleases(Path appHome, System.Logger LOG) {
        Path releases = appHome.resolve("releases");
        Path current = appHome.resolve("current");
        if (!Files.isDirectory(releases) || !Files.exists(current)) {
            return;
        }
        // The release the pointer names is the one running, and the one a rollback would go back to.
        // Deleting it is how a failed upgrade left a machine pointing at a directory that was gone - the
        // rollback then "succeeded" and the machine stayed on the bad version with no way back.
        Path running = releaseNamedBy(current);
        try (var entries = Files.list(releases)) {
            List<Path> dirs = entries.filter(Files::isDirectory)
                    .sorted(Comparator.comparingLong(UpgradeFileSupport::modified)
                            .reversed())
                    .toList();
            // The budget is two releases: the newest one and the one before it, so a rollback always has
            // somewhere to go. The running release is kept whatever its age - it is not history, and
            // deleting it strands a machine that would have to roll back to it.
            Set<Path> keep = new LinkedHashSet<>(dirs.subList(0, Math.min(2, dirs.size())));
            for (Path dir : dirs) {
                if (keep.contains(dir) || isSameDirectory(dir, running)) {
                    continue;
                }
                deleteTree(dir);
            }
        } catch (IOException e) {
            LOG.log(System.Logger.Level.WARNING, "cannot prune old releases", e);
        }
    }
}

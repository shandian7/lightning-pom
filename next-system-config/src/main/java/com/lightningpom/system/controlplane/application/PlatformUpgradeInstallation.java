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
package com.lightningpom.system.controlplane.application;

import com.lightningpom.system.controlplane.application.UpgradeJobService.JobView;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.util.Comparator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Paths, the {@code current} pointer and the post-restart result document of an installation tree. */
final class PlatformUpgradeInstallation {

    private static final String STAGING = "run/upgrade-staging";
    private static final String RESULT = "run/upgrade-result.json";
    private static final String CURRENT = "current";

    private final Path installRoot;
    private final Clock clock;

    PlatformUpgradeInstallation(Path installRoot, Clock clock) {
        this.installRoot = installRoot;
        this.clock = clock;
    }

    Path staging(String jobId) {
        return contained(installRoot.resolve(STAGING).resolve(jobId));
    }

    Path archive(Path staging, String packageName) {
        return contained(staging.resolve(packageName));
    }

    Path target(String version) {
        return contained(installRoot.resolve("releases").resolve(version));
    }

    Path signature(Path staging, String packageName) {
        return contained(staging.resolve(packageName + ".sig"));
    }

    Path sidecar(Path staging, String packageName) {
        return contained(staging.resolve(packageName + ".sha256"));
    }

    /**
     * Confines a path built out of release metadata to the installation. The version and the package name
     * arrive from the release source, and the version grammar accepts an arbitrary qualifier, so neither is a
     * safe path component on its own - {@code 1.0.0-../../../../x} parses as a version and climbs out of
     * {@code releases/}. {@link ReleaseFetcher}'s unpack already refuses an entry that escapes its
     * destination; this is the same guard on the destination itself.
     */
    Path contained(Path candidate) {
        Path root = installRoot.toAbsolutePath().normalize();
        Path resolved = candidate.toAbsolutePath().normalize();
        if (!resolved.startsWith(root)) {
            throw new IllegalStateException("the release source named a path outside the installation");
        }
        return resolved;
    }

    String readCurrent() {
        try {
            Path pointer = installRoot.resolve(CURRENT);
            return Files.isRegularFile(pointer) ? Files.readString(pointer).trim() : "";
        } catch (IOException _) {
            return "";
        }
    }

    void writeCurrent(String version) throws IOException {
        Path pointer = installRoot.resolve(CURRENT);
        Path parent = pointer.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = pointer.resolveSibling(CURRENT + ".tmp");
        Files.writeString(temp, version + "\n");
        Files.move(temp, pointer, StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * Writes what the process that comes back needs: which job this was, what the pointer said before, and which
     * backup the upgrade was taken against. The backup travels with the result because the finished job is where
     * an operator looks when something goes wrong later - "the new process is up" alone does not tell them which
     * dump to restore.
     */
    void writeResult(JobView job, String previous, String backupNote) throws IOException {
        Path file = installRoot.resolve(RESULT);
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(
                file,
                "{\"id\":\"" + job.id() + "\",\"from\":\"" + job.fromVersion() + "\",\"to\":\"" + job.toVersion()
                        + "\",\"previous\":\"" + previous + "\",\"backup\":\"" + escape(backupNote)
                        + "\",\"at\":\"" + clock.instant() + "\"}");
    }

    /** The backup note is deployment text (a path a command printed), so it cannot break the result document. */
    private static String escape(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    String readResultPreviousPointer() {
        try {
            String body = Files.readString(installRoot.resolve(RESULT));
            Matcher matcher =
                    Pattern.compile("\"previous\"\\s*:\\s*\"([^\"]*)\"").matcher(body);
            return matcher.find() ? matcher.group(1) : null;
        } catch (IOException _) {
            return null;
        }
    }

    /** Removes an unpacked release. A directory is not deleted by {@code deleteIfExists}, which is why this walks. */
    static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> tree = Files.walk(root)) {
            for (Path path : tree.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}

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
package com.lightningpom.runner;

import com.lightningpom.core.build.BuildArtifact;
import com.lightningpom.core.build.BuildArtifacts;
import com.lightningpom.core.build.BuildFailedException;
import com.lightningpom.core.port.BuildDaemon.Output;
import com.lightningpom.protocol.BuildLogStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/**
 * The build's own ground: the workspace a run starts from, the artifact layout a release ships, and the
 * retention sweep that takes back what outlived its window.
 *
 * <p>Separate from the daemon because none of it talks to a repository or an engine - it is the filesystem
 * half of a build, and the two roots it needs are the whole of its configuration.
 */
final class BuildWorkspace {

    private final Path buildRoot;
    private final Path artifactRoot;

    BuildWorkspace(Path buildRoot, Path artifactRoot) {
        this.buildRoot = buildRoot;
        this.artifactRoot = artifactRoot;
    }

    /** Clears the last build's source and recreates it: a build starts from what the repository says. */
    static void prepareWorkspace(Path buildDir, Path source) throws IOException {
        Files.createDirectories(buildDir);
        if (Files.exists(source)) {
            try (Stream<Path> tree = Files.walk(source)) {
                for (Path path : tree.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
        Files.createDirectories(source);
    }

    /**
     * Removes this configuration's older workspaces and artifacts before a new run starts. The window comes
     * from the configuration, and it is applied here rather than by a timer because a runner has no schedule
     * of its own: every run is also the moment somebody is paying for the disk.
     *
     * <p>Only numeric directories under this configuration's own two trees are candidates. Anything else is
     * left alone - a name this code did not write is not evidence of an expired build. Zero means the
     * configuration predates the window and nothing is pruned.
     */
    void pruneOldRuns(String configId, long buildNo, int retentionDays, Instant now) throws IOException {
        if (retentionDays <= 0) {
            return;
        }
        Instant cutoff = now.minus(Duration.ofDays(retentionDays));
        pruneTree(buildRoot.resolve(configId), buildNo, cutoff);
        pruneTree(artifactRoot.resolve(configId), buildNo, cutoff);
    }

    private static void pruneTree(Path configDir, long currentBuildNo, Instant cutoff) throws IOException {
        if (!Files.isDirectory(configDir)) {
            return;
        }
        try (Stream<Path> children = Files.list(configDir)) {
            for (Path child : children.toList()) {
                if (!Files.isDirectory(child)) {
                    continue;
                }
                Path fileName = child.getFileName();
                if (fileName == null) {
                    continue;
                }
                String name = fileName.toString();
                if (!name.matches("[0-9]+")) {
                    continue;
                }
                long number;
                try {
                    number = Long.parseLong(name);
                } catch (NumberFormatException _) {
                    continue;
                }
                if (number == currentBuildNo) {
                    continue;
                }
                if (Files.getLastModifiedTime(child).toInstant().isBefore(cutoff)) {
                    deleteTree(child);
                }
            }
        }
    }

    static void deleteTree(Path root) throws IOException {
        try (Stream<Path> tree = Files.walk(root)) {
            for (Path path : tree.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    /**
     * Turns the configured paths into the artifact root's layout: files copied, directories packed, and the
     * manifest written last so a manifest that names a file is a promise the file is already there.
     *
     * <p>A missing path, a symbolic link or any other special entry fails the run with its own reason. It is
     * deliberately not a warning: the configuration promised a release, and a release that silently ships
     * less than it declared is what the old product's operators had to discover by hand.
     */
    void collectArtifacts(
            String configId,
            long buildNo,
            List<String> artifactPaths,
            Path source,
            Output output,
            Instant deadline,
            BooleanSupplier cancelled)
            throws IOException, InterruptedException {
        if (artifactPaths.isEmpty()) {
            return;
        }
        Path runDir = artifactRoot.resolve(configId).resolve(Long.toString(buildNo));
        clearDirectory(runDir);
        List<BuildArtifact> collected = new ArrayList<>();
        for (int index = 0; index < artifactPaths.size(); index++) {
            String declared = artifactPaths.get(index);
            Path target = source.resolve(declared).normalize();
            if (!target.startsWith(source)) {
                throw new BuildFailedException("ARTIFACT_FAILED", declared + " leaves the build workspace");
            }
            if (Files.isSymbolicLink(target)) {
                throw new BuildFailedException("ARTIFACT_FAILED", declared + " is a symbolic link");
            }
            if (Files.isRegularFile(target)) {
                String name = BuildArtifacts.artifactName(index, declared, false);
                Path copied = runDir.resolve(name);
                Files.copy(target, copied, StandardCopyOption.REPLACE_EXISTING);
                // The size is measured on the copy, not on the source: the copy is what a release ships, and
                // the manifest has to describe the bytes that will actually move.
                collected.add(new BuildArtifact(name, false, Files.size(copied)));
            } else if (Files.isDirectory(target)) {
                String name = BuildArtifacts.artifactName(index, declared, true);
                Path archive = runDir.resolve(name);
                packDirectory(source, declared, archive, deadline, cancelled);
                collected.add(new BuildArtifact(name, true, Files.size(archive)));
            } else {
                throw new BuildFailedException("ARTIFACT_MISSING", "the clone contains no " + declared);
            }
            BuildProcesses.checkCancelled(cancelled);
        }
        Files.writeString(
                runDir.resolve(BuildArtifacts.MANIFEST_NAME), BuildArtifacts.render(collected), StandardCharsets.UTF_8);
        output.line(BuildLogStream.STDOUT, "Collected " + collected.size() + " artifact(s) for release\n");
    }

    /** Creates an empty directory, removing whatever an interrupted run left there. */
    private static void clearDirectory(Path directory) throws IOException {
        if (Files.exists(directory)) {
            deleteTree(directory);
        }
        Files.createDirectories(directory);
    }

    /** Packs one directory with the system tar; the archive keeps the configured path's own name inside it. */
    private static void packDirectory(
            Path source, String relativePath, Path archive, Instant deadline, BooleanSupplier cancelled)
            throws IOException, InterruptedException {
        Process process = startTar(source, relativePath, archive);
        StringBuilder refusal = new StringBuilder();
        Thread drain = drainOutput(process, refusal);
        try {
            int exit = awaitExit(process, deadline, cancelled);
            requirePackResult(exit, archive, refusal, relativePath);
        } finally {
            drain.interrupt();
            BuildProcesses.closePipes(process);
        }
    }

    private static Process startTar(Path source, String relativePath, Path archive) {
        ProcessBuilder builder =
                new ProcessBuilder("tar", "-czf", archive.toString(), "-C", source.toString(), relativePath);
        builder.redirectErrorStream(true);
        try {
            return builder.start();
        } catch (IOException e) {
            throw new BuildFailedException("ARTIFACT_FAILED", "this runner machine has no tar to pack a directory", e);
        }
    }

    private static Thread drainOutput(Process process, StringBuilder refusal) {
        return Thread.ofVirtual().name("build-tar-output").start(() -> {
            try (InputStreamReader reader = new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)) {
                char[] buffer = new char[2_048];
                int read;
                while ((read = reader.read(buffer)) >= 0) {
                    if (read > 0 && refusal.length() < 4_096) {
                        refusal.append(buffer, 0, read);
                    }
                }
            } catch (IOException bestEffortFailure) {
                // The process is gone; its exit code is the answer.
                System.getLogger(BuildWorkspace.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
            }
        });
    }

    /** Waits out the bounded poll, killing the process on cancellation or deadline; returns its exit code. */
    private static int awaitExit(Process process, Instant deadline, BooleanSupplier cancelled)
            throws InterruptedException {
        while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
            if (cancelled.getAsBoolean()) {
                BuildProcesses.killTree(process);
                throw new BuildFailedException("CANCELLED", "the control plane cancelled the build");
            }
            if (Instant.now().isAfter(deadline)) {
                BuildProcesses.killTree(process);
                throw new BuildFailedException("TIMED_OUT", "the deadline killed the build");
            }
        }
        return process.exitValue();
    }

    private static void requirePackResult(int exit, Path archive, StringBuilder refusal, String relativePath)
            throws IOException {
        if (exit != 0) {
            throw new BuildFailedException(
                    "ARTIFACT_FAILED",
                    "tar exited " + exit + ": " + refusal.toString().trim());
        }
        if (!Files.isRegularFile(archive)) {
            throw new BuildFailedException("ARTIFACT_FAILED", "tar produced no archive for " + relativePath);
        }
    }
}

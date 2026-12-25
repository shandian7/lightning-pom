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

import static com.lightningpom.core.port.BuildDaemon.Output;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.build.BuildFailedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The filesystem half of a build: the workspace a run starts from, the artifact layout a release ships,
 * and the retention sweep that takes back what outlived its window.
 */
class BuildWorkspaceTest {

    @TempDir
    Path temp;

    @Test
    void aWorkspaceStartsEmptyWhateverTheLastBuildLeft() throws Exception {
        Path buildDir = temp.resolve("build");
        Path source = buildDir.resolve("source");
        Files.createDirectories(source.resolve("nested"));
        Files.writeString(source.resolve("nested/leftover.txt"), "old");

        BuildWorkspace.prepareWorkspace(buildDir, source);

        assertTrue(Files.isDirectory(source), "the source directory is there");
        try (Stream<Path> tree = Files.walk(source)) {
            assertEquals(
                    List.of(source),
                    tree.toList(),
                    "the last build's files are gone: a build starts from what the repository says, not from"
                            + " what the previous run left");
        }
    }

    @Test
    void onlyExpiredRunsOfThisConfigurationArePruned() throws Exception {
        Path buildRoot = temp.resolve("build");
        Path artifactRoot = temp.resolve("artifacts");
        BuildWorkspace workspace = new BuildWorkspace(buildRoot, artifactRoot);

        Path expired = Files.createDirectories(buildRoot.resolve("config-1/1"));
        Path current = Files.createDirectories(buildRoot.resolve("config-1/2"));
        Path foreign = Files.createDirectories(buildRoot.resolve("config-1/keep"));
        Path otherConfig = Files.createDirectories(buildRoot.resolve("config-2/1"));
        FileTime old = FileTime.from(Instant.parse("2025-01-01T00:00:00Z"));
        for (Path path : List.of(expired, current, foreign, otherConfig)) {
            Files.setLastModifiedTime(path, old);
        }

        workspace.pruneOldRuns("config-1", 2, 7, Instant.parse("2026-01-05T00:00:00Z"));

        assertFalse(Files.exists(expired), "an expired run of this configuration is gone");
        assertTrue(Files.exists(current), "the run in progress is not");
        assertTrue(
                Files.exists(foreign), "a directory this code did not name is not evidence of an expired" + " build");
        assertTrue(Files.exists(otherConfig), "another configuration's runs are not this configuration's business");
    }

    @Test
    void aConfigurationWithoutAWindowPrunesNothing() throws Exception {
        Path buildRoot = temp.resolve("build");
        Path run = Files.createDirectories(buildRoot.resolve("config-1/1"));
        Files.setLastModifiedTime(run, FileTime.from(Instant.parse("2020-01-01T00:00:00Z")));

        new BuildWorkspace(buildRoot, temp.resolve("artifacts"))
                .pruneOldRuns("config-1", 2, 0, Instant.parse("2026-01-05T00:00:00Z"));

        assertTrue(Files.exists(run), "zero means the configuration predates the window and nothing is pruned");
    }

    @Test
    void theArtifactsAreCollectedWithAManifestThatNamesThem() throws Exception {
        Path source = Files.createDirectories(temp.resolve("source"));
        Files.writeString(source.resolve("app.jar"), "jar-bytes");
        Files.createDirectories(source.resolve("dist"));
        Files.writeString(source.resolve("dist/inner.txt"), "inner");

        List<String> log = new ArrayList<>();
        Output output = (stream, text) -> log.add(text);

        new BuildWorkspace(temp.resolve("build"), temp.resolve("artifacts"))
                .collectArtifacts(
                        "config-1",
                        7,
                        List.of("app.jar", "dist"),
                        source,
                        output,
                        Instant.now().plusSeconds(60),
                        () -> false);

        Path runDir = temp.resolve("artifacts/config-1/7");
        assertTrue(Files.exists(runDir.resolve("artifact-0-app.jar")), "a file artifact is copied as it is");
        assertTrue(Files.exists(runDir.resolve("artifact-1-dist.tar.gz")), "a directory artifact is packed");
        assertEquals("jar-bytes", Files.readString(runDir.resolve("artifact-0-app.jar")));

        String manifest = Files.readString(runDir.resolve("manifest.txt"));
        assertTrue(manifest.startsWith("v2\n"), "the manifest carries the size-bearing header: " + manifest);
        assertTrue(manifest.contains("file artifact-0-app.jar "), manifest);
        assertTrue(manifest.contains("dir artifact-1-dist.tar.gz "), manifest);
        assertTrue(
                log.stream().anyMatch(line -> line.contains("Collected 2 artifact(s)")),
                "the run says what it collected: " + log);
    }

    @Test
    void aPathThatLeavesTheWorkspaceIsRefused() throws Exception {
        Path source = Files.createDirectories(temp.resolve("source"));
        BuildFailedException refused = assertThrows(
                BuildFailedException.class,
                () -> new BuildWorkspace(temp.resolve("build"), temp.resolve("artifacts"))
                        .collectArtifacts(
                                "config-1",
                                7,
                                List.of("../outside.jar"),
                                source,
                                (stream, text) -> {},
                                Instant.now().plusSeconds(60),
                                () -> false));
        assertEquals("ARTIFACT_FAILED", refused.reason());
    }

    @Test
    void aPathTheCloneDoesNotContainIsRefused() throws Exception {
        Path source = Files.createDirectories(temp.resolve("source"));
        BuildFailedException refused = assertThrows(
                BuildFailedException.class,
                () -> new BuildWorkspace(temp.resolve("build"), temp.resolve("artifacts"))
                        .collectArtifacts(
                                "config-1",
                                7,
                                List.of("missing.jar"),
                                source,
                                (stream, text) -> {},
                                Instant.now().plusSeconds(60),
                                () -> false));
        assertEquals(
                "ARTIFACT_MISSING",
                refused.reason(),
                "a release that silently ships less than it declared is what operators had to discover by hand");
    }
}

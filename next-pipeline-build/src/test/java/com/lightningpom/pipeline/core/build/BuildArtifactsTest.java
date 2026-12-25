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
package com.lightningpom.pipeline.core.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.build.BuildArtifact;
import com.lightningpom.core.build.BuildArtifacts;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * The artifact manifest as a contract between the runner that writes it and the release that reads it.
 *
 * <p>The names are generated, never copied from a configured path: two paths whose basenames collide still
 * produce two artifacts, and a directory keeps its archive suffix even when a long basename is shortened. The
 * parser refuses a half-written or hand-edited file rather than guessing, because a release that moves the
 * wrong bytes is worse than one that refuses.
 */
class BuildArtifactsTest {

    @Test
    void anArtifactNameKeepsItsIndexSoTwoBasenamesCanCoexist() {
        assertEquals("artifact-0-app.jar", BuildArtifacts.artifactName(0, "target/app.jar", false));
        assertEquals("artifact-1-app.jar", BuildArtifacts.artifactName(1, "dist/app.jar", false));
        assertEquals("artifact-2-dist.tar.gz", BuildArtifacts.artifactName(2, "dist", true));
    }

    @Test
    void aLongBasenameIsShortenedWithoutLosingTheArchiveSuffix() {
        String name = BuildArtifacts.artifactName(0, "very/" + "a".repeat(300), true);

        assertEquals(BuildArtifacts.MAX_NAME_CHARS, name.length());
        assertTrue(name.endsWith(".tar.gz"), "the target side reads the suffix to know it is an archive: " + name);
        assertTrue(name.matches(BuildArtifact.NAME_SHAPE));
    }

    @Test
    void theManifestRoundTripsBothKinds() {
        List<BuildArtifact> artifacts = List.of(
                new BuildArtifact("artifact-0-app.jar", false, 10L),
                new BuildArtifact("artifact-1-dist.tar.gz", true, 20L));

        List<BuildArtifact> parsed = BuildArtifacts.parse(BuildArtifacts.render(artifacts));

        assertEquals(artifacts, parsed);
        assertFalse(parsed.getFirst().directory());
        assertTrue(parsed.get(1).directory());
    }

    @Test
    void aManifestThatWasNotWrittenByTheRunnerIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> BuildArtifacts.parse(null));
        assertThrows(IllegalArgumentException.class, () -> BuildArtifacts.parse(""));
        assertThrows(IllegalArgumentException.class, () -> BuildArtifacts.parse("file artifact-0-app.jar\n"));
        assertThrows(IllegalArgumentException.class, () -> BuildArtifacts.parse("v1\n"));
        assertThrows(IllegalArgumentException.class, () -> BuildArtifacts.parse("v1\ntar artifact-0-app.jar\n"));
        assertThrows(
                IllegalArgumentException.class,
                () -> BuildArtifacts.parse("v1\nfile artifact-0-app.jar\nfile artifact-0-app.jar\n"),
                "a name that appears twice would make the target side choose");
        assertThrows(
                IllegalArgumentException.class,
                () -> BuildArtifacts.parse("v1\nfile ../etc/passwd\n"),
                "a manifest is not a way to write outside the target directory");
    }

    @Test
    void theManifestCeilingIsTheConfigurationsOwn() {
        assertThrows(
                IllegalArgumentException.class,
                () -> BuildArtifacts.render(IntStream.rangeClosed(0, BuildArtifacts.MAX_ARTIFACTS)
                        .mapToObj(i -> new BuildArtifact("artifact-" + i + "-x.jar", false, 1L))
                        .toList()));
    }

    @Test
    void aManifestWrittenBeforeTheByteCountExistedIsStillRead() {
        List<BuildArtifact> parsed = BuildArtifacts.parse("v1\nfile artifact-0-app.jar\n");

        assertEquals(1, parsed.size());
        assertEquals(BuildArtifact.UNKNOWN_SIZE, parsed.getFirst().sizeBytes());
        assertFalse(parsed.getFirst().sizeKnown(), "an older manifest cannot say how big the artifact is");
    }

    @Test
    void aManifestThatNamesNoByteCountIsRefused() {
        assertThrows(
                IllegalArgumentException.class,
                () -> BuildArtifacts.parse("v2\nfile artifact-0-app.jar\n"),
                "the version that promises sizes has to deliver them");
        assertThrows(
                IllegalArgumentException.class,
                () -> BuildArtifacts.parse("v2\nfile artifact-0-app.jar many\n"),
                "a byte count that is not a number is not a byte count");
    }

    @Test
    void thePathHelpersNameOneRunInsideTheArtifactRoot() {
        assertEquals("c1/7", BuildArtifacts.runDirectory("c1", 7));
        assertEquals("c1/7/manifest.txt", BuildArtifacts.manifestPath("c1", 7));
        assertEquals("artifacts", BuildArtifacts.ROOT_ID);
    }
}

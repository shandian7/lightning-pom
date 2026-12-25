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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the agent calls itself.
 *
 * <p>The version is the hinge the whole upgrade turns on: the precheck refuses a package that is not
 * newer than the running agent, and the success verdict compares the offered version with the announced
 * one for equality. A hard-coded version therefore made both ends unsatisfiable - and this repository's
 * delivery version at the time, {@code 0.0.1-SNAPSHOT}, was refused as "not newer than 1.0.0".
 */
class AgentVersionTest {

    @Test
    void theReleaseDirectoryNamesTheVersion(@TempDir Path dir) throws IOException {
        Path jar = dir.resolve("releases/9.9.9/app/next-agent.jar");
        Files.createDirectories(jar.getParent());

        assertEquals("9.9.9", AgentVersion.of(jar), "the release's own name is the version");
    }

    /**
     * The agent is started through the {@code current} pointer, so the path it was given names the pointer
     * rather than the release behind it. Reading the pointer instead of its target is how the version came
     * out as {@code current} - a string that is not a version at all.
     */
    @Test
    void thePointerIsResolvedToTheReleaseBehindIt(@TempDir Path dir) throws IOException {
        Path release = dir.resolve("releases/2.3.4/app/next-agent.jar");
        Files.createDirectories(release.getParent());
        Files.writeString(release, "not a real jar, but a file the pointer can resolve");
        Path current = dir.resolve("current");
        try {
            Files.createSymbolicLink(current, release.getParent().getParent());
        } catch (UnsupportedOperationException | IOException noSymlinks) {
            return; // a filesystem without symlinks cannot show this shape
        }

        assertEquals("2.3.4", AgentVersion.of(current.resolve("app/next-agent.jar")), "the pointer resolves");
    }

    @Test
    void theVersionFileIsTheFallbackWhenTheDirectoryNameIsNotAVersion(@TempDir Path dir) throws IOException {
        Path release = dir.resolve("install");
        Files.createDirectories(release);
        Files.writeString(release.resolve("VERSION"), """
                lightningpom distribution
                ------------------
                  version        4.5.6
                  written by     next-dist
                """);
        Path jar = release.resolve("app/next-agent.jar");
        Files.createDirectories(jar.getParent());

        assertEquals("4.5.6", AgentVersion.of(jar), "the VERSION file names the version");
    }

    @Test
    void aFlatInstallTakesTheVersionFromTheJarsOwnName(@TempDir Path dir) throws IOException {
        Path jar = dir.resolve("install/app/next-agent-7.8.9.jar");
        Files.createDirectories(jar.getParent());

        assertEquals("7.8.9", AgentVersion.of(jar), "a flat install carries the version in the jar name");
    }

    @Test
    void anInstallationThatSaysNothingFallsBackToTheConstant(@TempDir Path dir) throws IOException {
        Path jar = dir.resolve("install/app/next-agent.jar");
        Files.createDirectories(jar.getParent());

        assertEquals(AgentVersion.FALLBACK, AgentVersion.of(jar), "nothing readable means the constant");
        assertEquals(AgentVersion.FALLBACK, AgentVersion.of(null), "no jar at all means the constant");
    }
}

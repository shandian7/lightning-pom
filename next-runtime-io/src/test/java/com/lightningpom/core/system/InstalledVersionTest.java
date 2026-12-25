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
package com.lightningpom.core.system;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Where an installation keeps its version - the resolver both the control plane and the agent share.
 *
 * <p>The platform used to answer {@code "dev"} in production because the Spring Boot repackage rewrites the
 * MANIFEST; the agent answered reliably from its release directory. One resolver means the two sides stop
 * disagreeing, and these cases are the shapes the delivery actually ships.
 */
class InstalledVersionTest {

    private static final Pattern VERSIONED_JAR = Pattern.compile("next-agent-(.+)\\.jar");
    private static final String FALLBACK = "dev";

    @Test
    void theReleaseDirectoryNameIsTheVersion(@TempDir Path dir) throws IOException {
        Path jar = dir.resolve("releases/9.9.9/app/next-agent.jar");
        Files.createDirectories(jar.getParent());

        assertEquals("9.9.9", InstalledVersion.of(jar, VERSIONED_JAR, FALLBACK));
    }

    @Test
    void theCurrentPointerIsResolvedToTheReleaseBehindIt(@TempDir Path dir) throws IOException {
        Path release = dir.resolve("releases/2.3.4/app/next-agent.jar");
        Files.createDirectories(release.getParent());
        Files.writeString(release, "not a real jar, but a file the pointer can resolve");
        Path current = dir.resolve("current");
        try {
            Files.createSymbolicLink(current, release.getParent().getParent());
        } catch (UnsupportedOperationException | IOException _) {
            return; // a filesystem without symlinks cannot show this shape
        }

        assertEquals("2.3.4", InstalledVersion.of(current.resolve("app/next-agent.jar"), VERSIONED_JAR, FALLBACK));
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

        assertEquals("4.5.6", InstalledVersion.of(jar, VERSIONED_JAR, FALLBACK));
    }

    @Test
    void aFlatInstallTakesTheVersionFromTheJarsOwnName(@TempDir Path dir) throws IOException {
        Path jar = dir.resolve("install/app/next-agent-7.8.9.jar");
        Files.createDirectories(jar.getParent());

        assertEquals("7.8.9", InstalledVersion.of(jar, VERSIONED_JAR, FALLBACK));
    }

    /** The platform's packaged jar name carries a repackage suffix; the version is the segment before it. */
    @Test
    void thePlatformRepackageSuffixIsNotPartOfTheVersion(@TempDir Path dir) throws IOException {
        Path jar = dir.resolve("install/app/next-control-plane-1.2.3-exec.jar");
        Files.createDirectories(jar.getParent());

        assertEquals(
                "1.2.3", InstalledVersion.of(jar, Pattern.compile("next-control-plane-(.+?)(?:-exec)?\\.jar"), "dev"));
    }

    @Test
    void anInstallationThatSaysNothingFallsBack(@TempDir Path dir) throws IOException {
        Path jar = dir.resolve("install/app/next-agent.jar");
        Files.createDirectories(jar.getParent());

        assertEquals(FALLBACK, InstalledVersion.of(jar, VERSIONED_JAR, FALLBACK));
        assertEquals(FALLBACK, InstalledVersion.of(null, VERSIONED_JAR, FALLBACK));
    }
}

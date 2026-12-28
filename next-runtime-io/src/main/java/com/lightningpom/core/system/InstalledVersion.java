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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a running component calls itself - one resolver shared by the control plane and the agent.
 *
 * <p>Both sides used to answer this differently. The agent read the release directory it actually runs from
 * ({@code releases/<version>/}) and fell back to that release's {@code VERSION} file, then to the jar's own
 * name. The control plane read the jar MANIFEST's {@code Implementation-Version}, which the Spring Boot
 * repackage rewrites away, so in production it answered {@code "dev"} forever - and the version-span check it
 * guarded never ran. One resolver means one answer about where an installation keeps its version, and the
 * platform can finally say something other than {@code dev} in development too.
 *
 * <p>The resolution order is deliberate: the release directory name is what an operator sees through the
 * {@code current/} pointer and what a rollback points back at, so it wins; the {@code VERSION} file is the
 * fallback for a package unpacked somewhere else; the jar name covers a flat install. A component whose
 * installation says nothing gets its own fallback - the agent treats that as an old version so an upgrade
 * remains possible, the platform as {@code "dev"} so the span check stays out of the way.
 *
 * <p>Nothing here reads a path from a peer; the only input is the process's own code source.
 */
public final class InstalledVersion {

    /** The VERSION file's own shape: an indented {@code version} line followed by the value. */
    private static final Pattern VERSION_LINE = Pattern.compile("^\\s*version\\s+(\\S+)\\s*$");

    private InstalledVersion() {}

    /**
     * The version this process should announce, resolved once per call from the anchor's own code source.
     *
     * @param anchor a class inside the component's jar; its code source is the installation
     * @param versionedJar the pattern matching this component's versioned jar name, with the version in
     *     group 1 (for example {@code next-agent-(.+)\.jar})
     * @param fallback what to answer when the installation says nothing
     */
    public static String current(Class<?> anchor, Pattern versionedJar, String fallback) {
        return resolve(locate(anchor), versionedJar, fallback);
    }

    /**
     * The version a given jar implies, separated from {@link #current} so the derivation can be tested
     * against a real layout without starting a process.
     */
    public static String of(Path jar, Pattern versionedJar, String fallback) {
        return resolve(jar, versionedJar, fallback);
    }

    /** The jar this process runs from, or null when the code source cannot be read. */
    private static Path locate(Class<?> anchor) {
        try {
            return Path.of(
                    anchor.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (Exception unreadable) {
            return null;
        }
    }

    private static String resolve(Path jar, Pattern versionedJar, String fallback) {
        if (jar == null) {
            return fallback;
        }
        // Both sides are started through the `current` pointer, so the path names the pointer rather than
        // the release it points at. Resolving it is what makes the release's own name available.
        Path resolved = resolveLinks(jar);
        Path release = releaseDirectoryOf(resolved);
        if (release != null) {
            Path parent = release.getParent();
            Path parentName = parent == null ? null : parent.getFileName();
            if (parentName != null && "releases".equals(parentName.toString())) {
                Path releaseName = release.getFileName();
                String name = releaseName == null ? "" : releaseName.toString();
                if (!name.isBlank()) {
                    return name;
                }
            }
            String fromFile = versionInFile(release.resolve("VERSION"));
            if (fromFile != null) {
                return fromFile;
            }
        }
        // A flat install: the version is in the jar's own name.
        Path resolvedName = resolved.getFileName();
        String fileName = resolvedName == null ? null : resolvedName.toString();
        if (fileName != null) {
            Matcher matcher = versionedJar.matcher(fileName);
            if (matcher.matches()) {
                return matcher.group(1);
            }
        }
        // A flat install keeps its VERSION beside app/, so look there too.
        if (release != null) {
            String fromFile = versionInFile(release.resolve("VERSION"));
            if (fromFile != null) {
                return fromFile;
            }
        }
        return fallback;
    }

    /**
     * The real path behind the {@code current} pointer, when it can be read. A path that does not resolve -
     * a component started from a directory rather than a jar, a layout being moved underneath it - is
     * returned unchanged, which is what the fallbacks below are written against.
     */
    private static Path resolveLinks(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException | RuntimeException unresolved) {
            return path;
        }
    }

    /**
     * The directory that holds the running jar's release: the parent of {@code app/} when the jar sits in
     * one, and otherwise the install root itself.
     */
    private static Path releaseDirectoryOf(Path jar) {
        Path app = jar.getParent();
        if (app == null) {
            return null;
        }
        Path parent = app.getParent();
        return parent == null ? app : parent;
    }

    /** The version line of a VERSION file, or null when the file is absent or says nothing usable. */
    private static String versionInFile(Path file) {
        try {
            if (!Files.isRegularFile(file)) {
                return null;
            }
            for (String line :
                    Files.readString(file, StandardCharsets.UTF_8).lines().toList()) {
                Matcher matcher = VERSION_LINE.matcher(line);
                if (matcher.matches()) {
                    return matcher.group(1);
                }
            }
        } catch (IOException unreadable) {
            return null;
        }
        return null;
    }
}

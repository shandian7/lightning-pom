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
package com.lightningpom.core.build;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The runner's artifact root: how a successful run's declared paths become files a release can fetch.
 *
 * <p>The layout is fixed on both ends by this class: {@code <configId>/<buildNo>/<artifact name>} under one
 * root id, plus a {@value #MANIFEST_NAME} written last. The runner writes the manifest after every artifact
 * is on disk, so a manifest that names a file is a promise the file is there; a half-collected run leaves no
 * manifest and a release refuses before moving bytes.
 *
 * <p>The name is generated from the configured path and its index rather than taking the path's shape, so two
 * configured paths whose basenames collide ({@code target/app.jar} and {@code dist/app.jar}) still produce two
 * distinct artifacts. A directory is packed as a {@code .tar.gz}; the flag in the manifest is what tells the
 * target side it is receiving an archive rather than a file the build itself wrote.
 *
 * <p>The manifest is plain text and deliberately tiny - a version line, then one {@code file|dir <name>
 * <bytes>} line per artifact. It is written by the runner above and parsed below; both ends are in this
 * repository, and the format is strict enough that a hand-edited or half-written file is refused rather than
 * guessed at.
 *
 * <p>The byte count arrived with the size. A manifest written before it carries the older header and
 * no sizes, and a release that reads one says so rather than pretending the artifacts are empty: the
 * rollback budget of such a release is measured as it goes instead of being computed up front.
 */
public final class BuildArtifacts {

    /** The file root id a runner exposes; the control plane names the same id when it pulls. */
    public static final String ROOT_ID = "artifacts";

    public static final String MANIFEST_NAME = "manifest.txt";

    /** The names a manifest line may carry, and the ceiling one generated name stays under. */
    public static final int MAX_NAME_CHARS = 200;

    public static final int MAX_ARTIFACTS = BuildContract.MAX_ARTIFACT_PATHS;

    /** The header a manifest without byte counts carries. */
    public static final String HEADER_V1 = "v1";

    /** The header a manifest with byte counts carries; what this platform writes. */
    public static final String HEADER_V2 = "v2";

    private BuildArtifacts() {}

    /** Where one run's manifest lives, relative to the artifact root. */
    public static String manifestPath(String configId, long buildNo) {
        return configId + "/" + buildNo + "/" + MANIFEST_NAME;
    }

    /** Where one run's artifacts live, relative to the artifact root. */
    public static String runDirectory(String configId, long buildNo) {
        return configId + "/" + buildNo;
    }

    /**
     * The name one configured path is stored under. A directory keeps the {@code .tar.gz} suffix even when the
     * basename has to be shortened: the suffix is what the target side reads to know it is an archive.
     */
    public static String artifactName(int index, String path, boolean directory) {
        String base = path.substring(path.lastIndexOf('/') + 1);
        String suffix = directory ? ".tar.gz" : "";
        String prefix = "artifact-" + index + "-";
        int room = MAX_NAME_CHARS - prefix.length() - suffix.length();
        if (base.length() > room) {
            base = base.substring(0, room);
        }
        return prefix + base + suffix;
    }

    /**
     * The manifest text for an already collected run; the runner writes it after every artifact exists.
     *
     * <p>An artifact whose size nobody measured is refused here rather than written as a zero: the byte
     * count is what the release budget is computed from, and a manifest that guessed it would move the
     * refusal from the runner to the moment a release is refused for a reason nobody can check.
     */
    public static String render(List<BuildArtifact> artifacts) {
        if (artifacts == null || artifacts.isEmpty() || artifacts.size() > MAX_ARTIFACTS) {
            throw new IllegalArgumentException("a manifest names 1 to " + MAX_ARTIFACTS + " artifacts");
        }
        StringBuilder out = new StringBuilder(HEADER_V2).append('\n');
        for (BuildArtifact artifact : artifacts) {
            if (!artifact.sizeKnown()) {
                throw new IllegalArgumentException(
                        "the manifest cannot name '" + artifact.name() + "' without its size");
            }
            out.append(artifact.directory() ? "dir " : "file ")
                    .append(artifact.name())
                    .append(' ')
                    .append(artifact.sizeBytes())
                    .append('\n');
        }
        return out.toString();
    }

    /**
     * Parses what {@link #render} wrote, and the older format that predates the byte count.
     *
     * <p>Anything else - a truncated file, an unknown kind, a duplicate name - is refused: a release that
     * guessed at a half-written manifest would move the wrong bytes. The older header is read rather than
     * refused, because a run that succeeded before the size column existed still has a manifest on disk and
     * its artifacts are still shippable; what such a manifest cannot say is how big they are, and the
     * artifacts carry {@link BuildArtifact#UNKNOWN_SIZE} to say exactly that.
     */
    /**
     * Whether the header says each entry carries a byte count; refuses anything that is not a version line.
     *
     * <p>Streaming callers read the header once and then parse entry lines through {@link #parseEntry}, so the
     * shape check lives here rather than in each of them.
     */
    public static boolean isSizedHeader(String header) {
        String trimmed = header == null ? "" : header.trim();
        if (HEADER_V2.equals(trimmed)) {
            return true;
        }
        if (HEADER_V1.equals(trimmed)) {
            return false;
        }
        throw new IllegalArgumentException(
                "the artifact manifest does not start with '" + HEADER_V2 + "' or the older '" + HEADER_V1 + "'");
    }

    /** One entry line, for a caller that streams a manifest rather than loading it whole. */
    public static BuildArtifact parseEntry(String line, boolean sized) {
        return parseEntry(line, sized, 0, new HashSet<>());
    }

    private static BuildArtifact parseEntry(String line, boolean sized, int index, Set<String> names) {
        int space = line.indexOf(' ');
        if (space < 1) {
            throw new IllegalArgumentException("artifact manifest line " + index + " names no kind: " + line);
        }
        String kind = line.substring(0, space);
        String rest = line.substring(space + 1).trim();
        boolean directory = parseKind(kind, index);
        String name;
        long size = BuildArtifact.UNKNOWN_SIZE;
        if (sized) {
            int cut = rest.lastIndexOf(' ');
            if (cut < 1) {
                throw new IllegalArgumentException("artifact manifest line " + index + " names no byte count: " + line);
            }
            name = rest.substring(0, cut).trim();
            size = parseSize(rest.substring(cut + 1).trim(), index);
        } else {
            name = rest;
        }
        if (name.length() > MAX_NAME_CHARS || name.indexOf(' ') >= 0) {
            throw new IllegalArgumentException("artifact manifest line " + index + " names no plain file: " + name);
        }
        BuildArtifact artifact = new BuildArtifact(name, directory, size);
        if (names != null && !names.add(artifact.name())) {
            throw new IllegalArgumentException("the artifact manifest names '" + artifact.name() + "' twice");
        }
        return artifact;
    }

    private static boolean parseKind(String kind, int index) {
        return switch (kind) {
            case "file" -> false;
            case "dir" -> true;
            default ->
                throw new IllegalArgumentException("artifact manifest line " + index + " has an unknown kind: " + kind);
        };
    }

    private static long parseSize(String bytes, int index) {
        try {
            long size = Long.parseLong(bytes);
            if (size < 0) {
                throw new IllegalArgumentException(
                        "artifact manifest line " + index + " has a negative byte count: " + size);
            }
            return size;
        } catch (NumberFormatException notANumber) {
            throw new IllegalArgumentException(
                    "artifact manifest line " + index + " has a byte count that is not a number: " + bytes);
        }
    }

    public static List<BuildArtifact> parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("the artifact manifest is missing");
        }
        String[] lines = text.split("\n", -1);
        if (lines.length < 2) {
            throw new IllegalArgumentException("the artifact manifest does not start with a version line");
        }
        boolean sized = isSizedHeader(lines[0]);
        List<BuildArtifact> artifacts = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            artifacts.add(parseEntry(line, sized, i, names));
        }
        if (artifacts.isEmpty() || artifacts.size() > MAX_ARTIFACTS) {
            throw new IllegalArgumentException("the artifact manifest names " + artifacts.size() + " artifacts; 1 to "
                    + MAX_ARTIFACTS + " are accepted");
        }
        return List.copyOf(artifacts);
    }
}

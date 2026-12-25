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

import java.util.ArrayList;
import java.util.List;

/** Validation helpers for {@link BuildConfig}; extracted to keep the record within the source-size ceiling. */
final class BuildConfigValidation {

    private static final String REF_CHARS = "[A-Za-z0-9][A-Za-z0-9._/-]*";
    private static final String PATH_CHARS = "[A-Za-z0-9][A-Za-z0-9._/-]*";

    /**
     * A Docker reference in lower case with an optional tag: the runner tags exactly this and a later push
     * names it. Digests are refused for the same reason the frame refuses them - the runner cannot mint one.
     */
    private static final String IMAGE_TAG_SHAPE =
            "[a-z0-9]+([._-][a-z0-9]+)*(/[a-z0-9]+([._-][a-z0-9]+)*)*(:[A-Za-z0-9_][A-Za-z0-9._-]{0,127})?";

    private BuildConfigValidation() {}

    static String requireText(String value, String field, int max) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("a " + field + " is required");
        }
        String trimmed = value.trim();
        if (trimmed.length() > max) {
            throw new IllegalArgumentException(
                    "a " + field + " is at most " + max + " characters, got " + value.length());
        }
        return trimmed;
    }

    static String requireRef(String value, String field, int max) {
        String trimmed = requireText(value, field, max);
        if (!trimmed.matches(REF_CHARS)) {
            throw new IllegalArgumentException("a " + field + " is letters, digits, dots, slashes and"
                    + " underscores starting with an alphanumeric, got '" + trimmed + "'");
        }
        return trimmed;
    }

    /**
     * One path per line, stored as the newline-joined list. Each is relative to the build's workspace, and
     * both traversals are refused: the packaging step ships exactly what these name, so a path that leaves
     * the workspace is not a quirk, it is the wrong row.
     */
    static List<String> requireArtifactPaths(List<String> paths) {
        if (paths == null || paths.isEmpty()) {
            throw new IllegalArgumentException("at least one artifact path is required");
        }
        if (paths.size() > BuildConfig.MAX_ARTIFACT_PATHS) {
            throw new IllegalArgumentException(
                    "at most " + BuildConfig.MAX_ARTIFACT_PATHS + " artifact paths, got " + paths.size());
        }
        List<String> cleaned = new ArrayList<>();
        for (String path : paths) {
            String trimmed = requireText(path, "artifact path", BuildConfig.MAX_ARTIFACT_PATH_CHARS);
            if (trimmed.startsWith("/")
                    || trimmed.contains("..")
                    || !trimmed.matches(PATH_CHARS + "(/" + PATH_CHARS + ")*")) {
                throw new IllegalArgumentException("an artifact path is relative, traversal-free and made of"
                        + " letters, digits, dots, slashes and underscores, got '" + trimmed + "'");
            }
            cleaned.add(trimmed);
        }
        return List.copyOf(cleaned);
    }

    /** Relative, traversal-free, and never empty: blank means the conventional name, not "any file". */
    static String requireDockerfile(String value) {
        if (value == null || value.isBlank()) {
            return BuildConfig.DEFAULT_DOCKERFILE;
        }
        String trimmed = value.trim();
        if (trimmed.length() > BuildConfig.MAX_DOCKERFILE_CHARS
                || trimmed.startsWith("/")
                || trimmed.contains("..")
                || !trimmed.matches(PATH_CHARS + "(/" + PATH_CHARS + ")*")) {
            throw new IllegalArgumentException(
                    "a dockerfile is a relative, traversal-free path within the workspace, got '" + trimmed + "'");
        }
        return trimmed;
    }

    static String requireImageTag(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("a container build needs an image tag");
        }
        String trimmed = value.trim();
        if (trimmed.length() > BuildConfig.MAX_IMAGE_TAG_CHARS || !trimmed.matches(IMAGE_TAG_SHAPE)) {
            throw new IllegalArgumentException(
                    "an image tag is a lower-case Docker reference with an optional tag, got '" + trimmed + "'");
        }
        return trimmed;
    }
}

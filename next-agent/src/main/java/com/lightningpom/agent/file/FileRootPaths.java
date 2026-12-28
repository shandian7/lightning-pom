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
package com.lightningpom.agent.file;

import com.lightningpom.session.transfer.FileRejectedException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Segment syntax and root-relative path assembly for {@link FileRoots}; touches no filesystem. */
final class FileRootPaths {

    private FileRootPaths() {}

    /**
     * Rejects everything that could be reinterpreted later: an absolute path in any of the three shapes the
     * old code accepted, NUL (which {@code argv} already bans for the same reason), control characters, and
     * {@code ..} as a literal segment — the check that a resolved path still sits inside its root would also
     * catch it, and both are kept because one of them stops working the day someone normalises early.
     */
    static List<String> segments(String relativePath) {
        requireNonEmptyPath(relativePath);
        String text = relativePath.replace('\\', '/');
        requireRelativeText(relativePath, text);
        return splitSegments(text);
    }

    static Path candidate(Path root, List<String> segments) {
        Path candidate = root.resolve(segments.getFirst());
        for (String segment : segments.subList(1, segments.size())) {
            candidate = candidate.resolve(segment);
        }
        candidate = candidate.normalize();
        if (!candidate.startsWith(root)) {
            throw new FileRejectedException("path leaves the root even after normalisation");
        }
        return candidate;
    }

    private static void requireNonEmptyPath(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new FileRejectedException("path is required");
        }
        if (relativePath.indexOf('\0') >= 0) {
            throw new FileRejectedException("path must not contain NUL");
        }
        if (hasControlCharacter(relativePath)) {
            throw new FileRejectedException("path must not contain control characters");
        }
    }

    private static boolean hasControlCharacter(String relativePath) {
        for (int index = 0; index < relativePath.length(); index++) {
            if (relativePath.charAt(index) < 0x20) {
                return true;
            }
        }
        return false;
    }

    private static void requireRelativeText(String relativePath, String text) {
        if (text.startsWith("/") || relativePath.matches("^[A-Za-z]:.*")) {
            throw new FileRejectedException("an absolute path is not accepted; address files relative to a root");
        }
        if (text.endsWith("/")) {
            // String.split would have dropped this silently, and a trailing slash means a directory, which
            // is not what a file transfer addresses.
            throw new FileRejectedException("path must not end in a slash");
        }
    }

    private static List<String> splitSegments(String text) {
        List<String> segments = new ArrayList<>();
        for (String segment : text.split("/")) {
            addSegment(segments, segment);
        }
        if (segments.isEmpty()) {
            throw new FileRejectedException("path addresses the root itself, which is not a file");
        }
        return segments;
    }

    private static void addSegment(List<String> segments, String segment) {
        if (segment.isEmpty()) {
            throw new FileRejectedException("path must not have empty segments (double slash or trailing slash)");
        }
        if ("..".equals(segment)) {
            throw new FileRejectedException("path must not climb out of its root with ..");
        }
        if (!".".equals(segment)) {
            segments.add(segment);
        }
    }
}

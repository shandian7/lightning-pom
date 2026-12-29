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
package com.lightningpom.asset.core.asset;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * The one place a remote path becomes a value the platform is willing to send over SFTP.
 *
 * <p>The root is {@code /} - the SSH account is the boundary, the same decision the terminal rests on. An
 * absolute POSIX path is therefore the only accepted shape: a relative path would be resolved against whatever
 * working directory the SFTP subsystem chose, and two requests that looked identical could name two files.
 *
 * <p>Normalisation is done here rather than by {@link Path} because that type follows the
 * platform's own separator: on Windows {@code /etc/hosts} would come back with a backslash and be refused by a
 * rule written for POSIX. Empty segments and {@code .} disappear; {@code ..} climbs but cannot climb above
 * {@code /}, because there is nothing above the root for it to reach.
 *
 * <p>NUL and line breaks are refused rather than stripped: both are the characters that make a path mean one
 * thing to the platform and another to whoever reads a log line.
 */
public final class AssetPath {

    private AssetPath() {}

    /** @throws IllegalArgumentException when the value is not an absolute path or carries NUL / a line break */
    public static String normalize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "/";
        }
        requireSafeCharacters(raw);
        if (!raw.startsWith("/")) {
            throw new IllegalArgumentException("a remote path must be absolute and start with /; got: " + raw);
        }
        Deque<String> segments = normalizedSegments(raw);
        return segments.isEmpty() ? "/" : "/" + String.join("/", segments);
    }

    private static void requireSafeCharacters(String raw) {
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\0' || c == '\n' || c == '\r') {
                throw new IllegalArgumentException("a remote path must not contain NUL or a line break");
            }
        }
    }

    private static Deque<String> normalizedSegments(String raw) {
        Deque<String> segments = new ArrayDeque<>();
        for (String segment : raw.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                if (!segments.isEmpty()) {
                    segments.removeLast();
                }
                continue;
            }
            segments.addLast(segment);
        }
        return segments;
    }

    /** The parent of a normalised absolute path, or {@code null} for the root itself. */
    public static String parentOf(String normalized) {
        if ("/".equals(normalized)) {
            return null;
        }
        int slash = normalized.lastIndexOf('/');
        return slash <= 0 ? "/" : normalized.substring(0, slash);
    }
}

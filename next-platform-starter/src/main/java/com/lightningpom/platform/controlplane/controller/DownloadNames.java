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
package com.lightningpom.platform.controlplane.controller;

import java.util.regex.Pattern;

/**
 * Reduces a peer-supplied path to a filename safe for a {@code Content-Disposition} header: the only part of
 * the path a browser sees is its last segment, and every character that could close the quoted value is
 * replaced. A last segment that is not a name at all answers the literal {@code file}.
 */
public final class DownloadNames {

    private static final Pattern UNSAFE_NAME = Pattern.compile("[^A-Za-z0-9._-]");
    private static final int MAX_FILENAME_CHARS = 128;

    private DownloadNames() {}

    /** A remote POSIX path, where only {@code /} separates segments. */
    public static String posix(String remotePath) {
        return clean(remotePath.substring(remotePath.lastIndexOf('/') + 1));
    }

    /** An agent-reported path, where either separator may separate segments. */
    public static String relative(String relativePath) {
        int lastSlash = Math.max(relativePath.lastIndexOf('/'), relativePath.lastIndexOf('\\'));
        return clean(relativePath.substring(lastSlash + 1));
    }

    private static String clean(String segment) {
        String name = UNSAFE_NAME.matcher(segment).replaceAll("_");
        if (name.isBlank() || name.chars().allMatch(c -> c == '.')) {
            return "file";
        }
        return name.length() <= MAX_FILENAME_CHARS ? name : name.substring(0, MAX_FILENAME_CHARS);
    }
}

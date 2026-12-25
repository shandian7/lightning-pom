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
package com.lightningpom.protocol;

/**
 * One entry in a directory listing or one exposed root. {@code path} is relative to the selected root;
 * a root entry uses its id as both {@code name} and {@code path}, and carries no size or timestamp.
 */
public record FileEntry(String name, String path, boolean directory, long sizeBytes, long modifiedAtEpochMillis) {

    public static final int MAX_NAME_CHARS = 255;
    public static final int MAX_PATH_CHARS = 1_024;

    public FileEntry {
        if (name == null || name.isBlank() || name.length() > MAX_NAME_CHARS) {
            throw new IllegalArgumentException("a file entry needs a name of 1 to " + MAX_NAME_CHARS + " characters");
        }
        WireText.requireNoControl(name, "file entry name");
        if (path == null || path.length() > MAX_PATH_CHARS) {
            throw new IllegalArgumentException("a file entry path is required and bounded");
        }
        WireText.requireNoControl(path, "file entry path");
        if (sizeBytes < 0) {
            throw new IllegalArgumentException("file entry size cannot be negative");
        }
        if (modifiedAtEpochMillis < 0) {
            throw new IllegalArgumentException("file entry timestamp cannot be negative");
        }
    }

    public static FileEntry root(String id) {
        return new FileEntry(id, id, true, 0, 0);
    }
}

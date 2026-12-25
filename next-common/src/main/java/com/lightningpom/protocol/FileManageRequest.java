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

import java.util.Objects;

/**
 * Frame 78: one bounded read of the agent's exposed roots or files. The request names no absolute
 * path: {@code rootId} is an id the agent mapped to a directory, and {@code relativePath} is relative to it.
 * The agent is the only side that decides whether a path is inside its roots.
 */
public record FileManageRequest(
        String requestId, FileManageAction action, String rootId, String relativePath, long offset, int limit) {

    public static final int MAX_REQUEST_ID_CHARS = 64;
    public static final int MAX_ROOT_ID_CHARS = 64;
    public static final int MAX_PATH_CHARS = 1_024;
    public static final int MAX_LIST_ENTRIES = 1_000;
    public static final int MAX_TEXT_BYTES = 262_144;

    public FileManageRequest {
        if (requestId == null || requestId.isBlank() || requestId.length() > MAX_REQUEST_ID_CHARS) {
            throw new IllegalArgumentException("requestId is required and bounded");
        }
        WireText.requireNoControl(requestId, "requestId");
        Objects.requireNonNull(action, "action");
        if (action == FileManageAction.ROOTS) {
            rootId = null;
            relativePath = null;
            offset = 0;
            limit = 0;
        } else {
            if (rootId == null || rootId.isBlank() || rootId.length() > MAX_ROOT_ID_CHARS) {
                throw new IllegalArgumentException("rootId is required and bounded");
            }
            WireText.requireNoControl(rootId, "rootId");
            relativePath = relativePath == null ? "" : relativePath;
            if (relativePath.length() > MAX_PATH_CHARS) {
                throw new IllegalArgumentException("relativePath is too long");
            }
            WireText.requireNoControl(relativePath, "relativePath");
            if (offset < 0) {
                throw new IllegalArgumentException("offset cannot be negative");
            }
            if (limit < 1 || limit > MAX_TEXT_BYTES) {
                throw new IllegalArgumentException("limit must be 1 to " + MAX_TEXT_BYTES);
            }
            if (action == FileManageAction.READ_TEXT && relativePath.isBlank()) {
                throw new IllegalArgumentException("a text read needs a file path");
            }
        }
    }

    public static FileManageRequest roots(String requestId) {
        return new FileManageRequest(requestId, FileManageAction.ROOTS, null, null, 0, 0);
    }

    public static FileManageRequest list(String requestId, String rootId, String relativePath, int limit) {
        return new FileManageRequest(requestId, FileManageAction.LIST, rootId, relativePath, 0, limit);
    }

    public static FileManageRequest readText(
            String requestId, String rootId, String relativePath, long offset, int limit) {
        return new FileManageRequest(requestId, FileManageAction.READ_TEXT, rootId, relativePath, offset, limit);
    }
}

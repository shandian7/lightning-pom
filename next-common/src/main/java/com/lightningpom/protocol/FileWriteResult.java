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

/** Frame 81: the answer to one write. A refusal carries a code and a reason, never a silent partial write. */
public record FileWriteResult(String requestId, boolean accepted, ErrorCode code, String reason, String backupPath) {

    public static final int MAX_REASON_CHARS = 512;

    public FileWriteResult {
        if (requestId == null || requestId.isBlank()) {
            throw new IllegalArgumentException("requestId is required");
        }
        if (!accepted && code == null) {
            throw new IllegalArgumentException("a refusal needs a code");
        }
        if (accepted && code != null) {
            throw new IllegalArgumentException("an accepted answer carries no error code");
        }
        if (reason != null && reason.length() > MAX_REASON_CHARS) {
            throw new IllegalArgumentException("reason is too long");
        }
        if (backupPath != null && backupPath.length() > 1_024) {
            throw new IllegalArgumentException("backupPath is too long");
        }
    }

    public static FileWriteResult ok(String requestId, String backupPath) {
        return new FileWriteResult(requestId, true, null, null, backupPath);
    }

    public static FileWriteResult refused(String requestId, ErrorCode code, String reason) {
        return new FileWriteResult(requestId, false, code, reason, null);
    }
}

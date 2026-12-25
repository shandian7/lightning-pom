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
 * Frame 76: the answer to one log request. A tail carries the text and whether older lines were left behind;
 * a clear carries the number of files removed. {@code accepted} is the agent's own yes/no, so a refusal
 * crosses the wire as a result rather than as a broken frame - the operator reads the same shape either way.
 */
public record ServiceLogResult(
        String requestId,
        String serviceId,
        ServiceLogAction action,
        boolean accepted,
        String text,
        boolean truncated,
        int lines,
        int clearedFiles,
        String reason) {

    /** A quarter of a mebibyte of characters: enough for 200 typical lines and bounded on the wire. */
    public static final int MAX_TEXT_CHARS = 262_144;

    private static final String UUID_SHAPE =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    public ServiceLogResult {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(requestId, "requestId");
        Objects.requireNonNull(serviceId, "serviceId");
        if (!serviceId.matches(UUID_SHAPE)) {
            throw new IllegalArgumentException("serviceId must be a UUID");
        }
        Objects.requireNonNull(action, "action");
        if (accepted) {
            if (reason != null) {
                throw new IllegalArgumentException("an accepted result carries no reason");
            }
            if (action == ServiceLogAction.TAIL) {
                if (text == null) {
                    throw new IllegalArgumentException("an accepted tail carries its text");
                }
                if (text.length() > MAX_TEXT_CHARS) {
                    throw new IllegalArgumentException("text is too large for one frame");
                }
                WireText.requireNoNul(text, "text");
                WireText.requireWellFormed(text, "text");
                if (lines < 0) {
                    throw new IllegalArgumentException("lines cannot be negative");
                }
                if (clearedFiles != 0) {
                    throw new IllegalArgumentException("a tail clears nothing");
                }
            } else {
                if (text != null) {
                    throw new IllegalArgumentException("a clear carries no text");
                }
                if (clearedFiles < 0) {
                    throw new IllegalArgumentException("clearedFiles cannot be negative");
                }
                if (lines != 0 || truncated) {
                    throw new IllegalArgumentException("a clear has nothing to truncate");
                }
            }
        } else {
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("a refusal names a reason");
            }
            WireText.requireWellFormed(reason, "reason");
            if (text != null || clearedFiles != 0 || lines != 0) {
                throw new IllegalArgumentException("a refusal carries no result");
            }
        }
    }
}

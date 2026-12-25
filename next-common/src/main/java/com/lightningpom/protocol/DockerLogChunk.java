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
 * One slice of a container's log stream, decoded as UTF-8.
 *
 * <p>The engine's log stream is bytes; bytes are not a wire type. The agent decodes each engine frame and
 * splits anything longer than {@link #MAX_TEXT_CHARS} so one frame never tests the session's ceiling. The
 * limit is characters rather than bytes because the text is what JSON carries: sixteen thousand characters,
 * even when every one of them is escaped to six, still fit one frame with the header and JSON punctuation.
 *
 * <p>{@code sequence} starts at one for each stream and increases by one. Unlike pull progress, which is
 * advisory, a gap in this sequence is a lost line of evidence and the control plane may say so.
 */
public record DockerLogChunk(String requestId, long sequence, String text) {

    /** Even a control character escapes to six characters, so this stays well under the frame budget. */
    public static final int MAX_TEXT_CHARS = 16_000;

    public DockerLogChunk {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        if (sequence < 1) {
            throw new IllegalArgumentException("a log chunk sequence starts at 1, got " + sequence);
        }
        Objects.requireNonNull(text, "text");
        if (text.isEmpty()) {
            throw new IllegalArgumentException("a log chunk must carry text");
        }
        if (text.length() > MAX_TEXT_CHARS) {
            throw new IllegalArgumentException(
                    "a log chunk may not exceed " + MAX_TEXT_CHARS + " characters, got " + text.length());
        }
        requireWellFormed(text);
    }

    /**
     * A Java string can hold half of a surrogate pair, which UTF-8 cannot encode. The agent decodes the
     * engine bytes with the platform decoder, so production cannot produce this; a caller that built the record
     * by hand is refused here, where the field can still be named, rather than at the transport.
     */
    private static void requireWellFormed(String text) {
        for (int index = 0; index < text.length(); index++) {
            char current = text.charAt(index);
            if (Character.isHighSurrogate(current)) {
                if (index + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(index + 1))) {
                    throw new IllegalArgumentException("log text contains an unpaired high surrogate at " + index);
                }
                index++;
            } else if (Character.isLowSurrogate(current)) {
                throw new IllegalArgumentException("log text contains an unpaired low surrogate at " + index);
            }
        }
    }
}

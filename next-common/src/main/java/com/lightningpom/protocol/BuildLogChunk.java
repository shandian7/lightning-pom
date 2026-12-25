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
 * One slice of a build's output, decoded as UTF-8.
 *
 * <p>The same budget {@link DockerLogChunk} established: sixteen thousand characters per frame, so one
 * chunk never tests the session's ceiling even when every character escapes to six. {@code sequence} starts
 * at one for each build and increases by one across both streams - a gap is a lost line of evidence and the
 * control plane may say so. {@code stream} keeps the command's two pipes apart by tag, not by reordering:
 * the transcript interleaves them in the order the process wrote them.
 */
public record BuildLogChunk(String requestId, long sequence, BuildLogStream stream, String text) {

    public static final int MAX_TEXT_CHARS = 16_000;

    public BuildLogChunk {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        if (sequence < 1) {
            throw new IllegalArgumentException("sequence starts at one, got " + sequence);
        }
        Objects.requireNonNull(stream, "stream");
        Objects.requireNonNull(text, "text");
        if (text.isEmpty()) {
            throw new IllegalArgumentException("a log chunk carries at least one character");
        }
        if (text.length() > MAX_TEXT_CHARS) {
            throw new IllegalArgumentException(
                    "a log chunk may not exceed " + MAX_TEXT_CHARS + " characters, got " + text.length());
        }
    }
}

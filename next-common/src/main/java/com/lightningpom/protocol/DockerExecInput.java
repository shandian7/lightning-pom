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
 * Text the operator typed into an exec session, sent to the process's stdin.
 *
 * <p>Terminal input is not prose: escape sequences are how an editor and an arrow key work, so control
 * characters are allowed. The text still has to be well-formed UTF-8, and it is bounded by the same
 * sixteen-thousand-character ceiling as output because it has to fit the same frame.
 */
public record DockerExecInput(String requestId, String text) {

    public static final int MAX_TEXT_CHARS = DockerExecOutput.MAX_TEXT_CHARS;

    public DockerExecInput {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(text, "text");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(requestId, "requestId");
        if (text.isEmpty()) {
            throw new IllegalArgumentException("exec input must carry text");
        }
        if (text.length() > MAX_TEXT_CHARS) {
            throw new IllegalArgumentException(
                    "exec input may not exceed " + MAX_TEXT_CHARS + " characters, got " + text.length());
        }
        WireText.requireWellFormed(text, "text");
    }
}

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

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** An ordered, bounded chunk of command stdout or stderr. */
public record CommandOutput(String commandId, long seq, CommandOutputStream stream, String text, boolean truncated) {

    public static final int MAX_TEXT_CHARS = 16 * 1024;

    public CommandOutput {
        Objects.requireNonNull(commandId, "commandId");
        Objects.requireNonNull(stream, "stream");
        Objects.requireNonNull(text, "text");
        if (seq < 1 || text.length() > MAX_TEXT_CHARS) {
            throw new IllegalArgumentException("command output seq or text size is invalid");
        }
        if (text.getBytes(StandardCharsets.UTF_8).length > MAX_TEXT_CHARS) {
            throw new IllegalArgumentException("command output exceeds 16 KiB");
        }
    }
}

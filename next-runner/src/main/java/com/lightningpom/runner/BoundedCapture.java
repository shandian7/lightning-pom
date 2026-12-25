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
package com.lightningpom.runner;

/**
 * A bounded tail of a build client's output. The code that names the failure is at the end of the output, so
 * the tail is what must survive: the first sixteen kibibytes of a long checkout's progress lines tell us
 * nothing. Synchronized because the pump thread appends while the runner reads the text.
 */
final class BoundedCapture {

    private static final int MAX_CHARS = 16_384;

    private final StringBuilder text = new StringBuilder();

    synchronized void append(char[] buffer, int offset, int length) {
        text.append(buffer, offset, length);
        int excess = text.length() - MAX_CHARS;
        if (excess > 0) {
            text.delete(0, excess);
        }
    }

    synchronized String text() {
        return text.toString();
    }
}

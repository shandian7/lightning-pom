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
package com.lightningpom.agent.session;

import com.lightningpom.core.failure.Failures;
import com.lightningpom.protocol.BuildLogChunk;
import com.lightningpom.protocol.BuildLogStream;
import com.lightningpom.protocol.MsgType;
import java.util.function.BooleanSupplier;

/**
 * Splits one output slice at the chunk ceiling, never between the halves of a surrogate pair, and numbers the
 * pieces from one across both streams. Past the log budget the chunks stop and the end frame carries the
 * truncation; the daemon keeps running because the command's outcome still matters.
 */
final class BuildFrameEmitter {

    private BuildFrameEmitter() {}

    static void emit(
            AgentFrameSender sender,
            ActiveBuildState build,
            BuildLogStream stream,
            String text,
            long maxLogBytes,
            BooleanSupplier closing) {
        int start = 0;
        while (start < text.length()) {
            if (closing.getAsBoolean() || build.ended || build.cancelled.get() || build.sendFailed) {
                return;
            }
            int end = Math.min(start + BuildLogChunk.MAX_TEXT_CHARS, text.length());
            if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) {
                end--;
            }
            String part = text.substring(start, end);
            start = end;
            if (part.isEmpty()) {
                continue;
            }
            // Both of the command's pipes call this, so the budget is claimed atomically: two threads
            // reading and writing a plain long would each see room for their own chunk and the accepted
            // output could pass the ceiling by however much they overlapped.
            if (build.bytes.addAndGet(utf8Length(part)) > maxLogBytes) {
                build.truncated = true;
                return;
            }
            try {
                sender.send(
                        MsgType.BUILD_LOG_CHUNK,
                        new BuildLogChunk(build.requestId, build.sequence.incrementAndGet(), stream, part));
            } catch (RuntimeException e) {
                build.sendFailed = true;
                Failures.rethrow(e);
            }
        }
    }

    /** Counts without allocating: the reader thread pays this per chunk, the same lesson the exec registry learned. */
    private static int utf8Length(String text) {
        int bytes = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c <= 0x7F) {
                bytes += 1;
            } else if (c <= 0x7FF) {
                bytes += 2;
            } else if (Character.isHighSurrogate(c)) {
                bytes += 4;
                i++;
            } else {
                bytes += 3;
            }
        }
        return bytes;
    }
}

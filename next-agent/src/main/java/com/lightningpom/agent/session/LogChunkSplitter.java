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
import com.lightningpom.protocol.DockerLogChunk;
import com.lightningpom.protocol.MsgType;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * Splits one engine log frame at the protocol's chunk ceiling, never between the halves of a surrogate pair, and
 * numbers the pieces. A frame from the engine is usually one line, but a single line can be long, and one
 * over-long chunk would make the control plane refuse the frame and close the session.
 *
 * <p>The container and the service log paths differ only in the frame type and in what "the stream stopped"
 * means; the split itself is one algorithm, so it lives here rather than twice beside the two senders.
 */
final class LogChunkSplitter {

    private LogChunkSplitter() {}

    static void emit(
            AgentFrameSender sender,
            MsgType type,
            String requestId,
            AtomicLong sequence,
            String text,
            BooleanSupplier stopped,
            Runnable sendFailed) {
        int start = 0;
        while (start < text.length()) {
            if (stopped.getAsBoolean()) {
                // The session is gone or the drawer was closed; a frame sent now would name a request the
                // receiver may already have dropped, and a reconnect's new socket is not the one it belongs to.
                return;
            }
            int end = Math.min(start + DockerLogChunk.MAX_TEXT_CHARS, text.length());
            if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) {
                end--;
            }
            String part = text.substring(start, end);
            start = end;
            if (part.isEmpty()) {
                continue;
            }
            try {
                sender.send(type, new DockerLogChunk(requestId, sequence.incrementAndGet(), part));
            } catch (RuntimeException e) {
                // The session's send path is gone. Stopping the engine stream is the only useful answer; there
                // is no channel left for a failure frame either.
                sendFailed.run();
                Failures.rethrow(e);
            }
        }
    }
}

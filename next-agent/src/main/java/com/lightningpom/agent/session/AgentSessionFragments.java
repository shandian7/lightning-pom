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

import java.net.http.WebSocket;
import java.util.function.Supplier;

/**
 * The transport-fragment buffer between sockets.
 *
 * <p>The appender is whichever socket is currently open, and replacing a socket does not retire its listener
 * atomically: a reconnect clears the buffer on the supervisory thread while a dying session's listener can still
 * be delivering text. The lock around the buffer and the identity fence inside it are what stop a stale tail from
 * corrupting the replacement's first frame - and the fence is why a frame owed by a superseded socket gets no
 * answer on the session that replaced it.
 */
final class AgentSessionFragments {

    private final Supplier<WebSocket> socket;
    private final StringBuilder fragment = new StringBuilder();
    private final Object fragmentLock = new Object();

    AgentSessionFragments(Supplier<WebSocket> socket) {
        this.socket = socket;
    }

    /** Drops a partial frame left by the session being replaced. */
    void clear() {
        synchronized (fragmentLock) {
            fragment.setLength(0);
        }
    }

    /**
     * Appends one text chunk when it belongs to the live socket, returning the whole frame once its last chunk
     * arrived. A chunk from a superseded socket is dropped silently.
     */
    String take(WebSocket webSocket, CharSequence data, boolean last) {
        synchronized (fragmentLock) {
            if (webSocket != socket.get()) {
                return null;
            }
            fragment.append(data);
            if (!last) {
                return null;
            }
            String payload = fragment.toString();
            fragment.setLength(0);
            return payload;
        }
    }
}

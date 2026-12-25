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
package com.lightningpom.core.port;

import com.lightningpom.protocol.DockerLogCloseReason;

/**
 * Receives the frames of one open container log stream.
 *
 * <p>Exactly one of {@link #closed} or {@link #failed} ends a stream; after it the gateway delivers no more
 * chunks, and a chunk or failure naming a request id nobody waits on is dropped. The callbacks run on the
 * session's own reader thread, so an implementation forwards to its sink and returns: a listener that blocks
 * holds up every other frame that machine sends.
 *
 * <p>{@code reason} is a short vocabulary code, never a sentence: the agent's own answer ({@code BUSY},
 * {@code ENGINE_UNAVAILABLE}, ...) travels through unchanged, and the control plane adds {@code TIMED_OUT} for
 * a snapshot that outlived its deadline and {@code SESSION_GONE} when the machine's session ended under the
 * stream.
 */
public interface DockerLogListener {

    /** One slice of text, already decoded and in the order the engine produced it. */
    void chunk(String text);

    /** The stream ended on its own: the snapshot finished, or a followed container stopped writing. */
    void closed(DockerLogCloseReason reason);

    /** The stream could not continue: the engine refused, the session ended, or a deadline expired. */
    void failed(String reason);
}

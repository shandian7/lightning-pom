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
package com.lightningpom.session;

/**
 * A frame whose type code this build does not know.
 *
 * <p>Codes are append-only: a peer that meets one it was not built for must skip that frame and keep
 * the connection. A subtype rather than a separate signal so every existing
 * {@link InvalidFrameException} catch still ignores the frame, while the control plane can tell
 * "this frame is for a newer peer" apart from "these bytes are malformed".
 */
public final class UnknownFrameTypeException extends InvalidFrameException {

    private final int code;

    public UnknownFrameTypeException(int code) {
        super("unknown message type code " + code);
        this.code = code;
    }

    /** The discriminator the peer sent, for the one log line that reports the skip. */
    public int code() {
        return code;
    }
}

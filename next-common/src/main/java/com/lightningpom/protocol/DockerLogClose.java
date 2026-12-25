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
 * Ends one container log stream.
 *
 * <p>This frame is an answer, not a request: the agent sends it once when the stream is over, and the control
 * plane stops waiting for chunks on that request id. An engine failure does not use this frame - it travels as
 * the existing {@link DockerFailure}, correlated by {@code requestId}, because "the engine broke" and "the log
 * stream ended" are different next steps for an operator.
 */
public record DockerLogClose(String requestId, DockerLogCloseReason reason) {

    public DockerLogClose {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(reason, "reason");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
    }
}

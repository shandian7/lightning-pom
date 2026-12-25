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
 * Stops one build the control plane no longer waits for. The runner kills the clone or the command and
 * still answers with {@link BuildEnd} carrying {@code CANCELLED}: a stopped build is an outcome, not a
 * protocol failure, exactly as a cancelled exec still ends with its exit frame.
 *
 * <p>A cancel naming a build that already ended is not an error; the end frame is already on its way.
 */
public record BuildCancel(
        String requestId, String runId, String stageRunId, int attempt, String ackToken, boolean ackRequired) {

    /** The pre-ACK wire shape; existing callers keep their original behaviour. */
    public BuildCancel(String requestId) {
        this(requestId, requestId, requestId, 1, requestId, false);
    }

    public BuildCancel {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(stageRunId, "stageRunId");
        Objects.requireNonNull(ackToken, "ackToken");
        if (requestId.isBlank() || runId.isBlank() || stageRunId.isBlank() || ackToken.isBlank()) {
            throw new IllegalArgumentException("request identifiers must not be blank");
        }
        if (attempt < 1) {
            throw new IllegalArgumentException("attempt must be at least 1");
        }
        WireText.requireWellFormed(requestId, "requestId");
        WireText.requireWellFormed(runId, "runId");
        WireText.requireWellFormed(stageRunId, "stageRunId");
        WireText.requireWellFormed(ackToken, "ackToken");
    }
}

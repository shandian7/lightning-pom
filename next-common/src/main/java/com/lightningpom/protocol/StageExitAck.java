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
 * Confirms that the process tree named by a cancellation frame has stopped. The token, attempt and stage run
 * identify one request; a late acknowledgement from an older attempt must not close a newer stage run.
 */
public record StageExitAck(
        String runId,
        String stageRunId,
        int attempt,
        String ackToken,
        Integer exitCode,
        String signal,
        Long pid,
        boolean descendantsExited,
        StageExitResult result) {

    public StageExitAck {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(stageRunId, "stageRunId");
        Objects.requireNonNull(ackToken, "ackToken");
        Objects.requireNonNull(result, "result");
        if (attempt < 1) {
            throw new IllegalArgumentException("attempt must be at least 1");
        }
        if (runId.isBlank() || stageRunId.isBlank() || ackToken.isBlank()) {
            throw new IllegalArgumentException("runId, stageRunId and ackToken must not be blank");
        }
        WireText.requireWellFormed(runId, "runId");
        WireText.requireWellFormed(stageRunId, "stageRunId");
        WireText.requireWellFormed(ackToken, "ackToken");
        if (signal != null) {
            WireText.requireWellFormed(signal, "signal");
        }
        if (pid != null && pid < 1) {
            throw new IllegalArgumentException("pid must be positive");
        }
    }
}

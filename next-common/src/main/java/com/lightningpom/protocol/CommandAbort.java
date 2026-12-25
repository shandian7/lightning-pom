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

/**
 * Control-plane initiated abort of an in-flight command. The agent acknowledges with a
 * {@link CommandResult} whose {@code exitCode} is null.
 */
public record CommandAbort(
        String commandId,
        String reason,
        String runId,
        String stageRunId,
        int attempt,
        String ackToken,
        boolean ackRequired) {

    /** The pre-ACK wire shape; existing callers keep their original behaviour. */
    public CommandAbort(String commandId, String reason) {
        this(commandId, reason, commandId, commandId, 1, commandId, false);
    }

    public CommandAbort {
        if (commandId == null || commandId.isBlank()) {
            throw new IllegalArgumentException("commandId is required");
        }
        if (runId == null
                || stageRunId == null
                || ackToken == null
                || runId.isBlank()
                || stageRunId.isBlank()
                || ackToken.isBlank()) {
            throw new IllegalArgumentException("runId, stageRunId and ackToken are required");
        }
        if (attempt < 1) {
            throw new IllegalArgumentException("attempt must be at least 1");
        }
        WireText.requireWellFormed(commandId, "commandId");
        WireText.requireWellFormed(runId, "runId");
        WireText.requireWellFormed(stageRunId, "stageRunId");
        WireText.requireWellFormed(ackToken, "ackToken");
    }
}

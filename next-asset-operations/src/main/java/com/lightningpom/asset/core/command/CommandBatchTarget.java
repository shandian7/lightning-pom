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
package com.lightningpom.asset.core.command;

import com.lightningpom.core.AgentId;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One machine's place in a batch. {@code runId} is null until the dispatcher links the run it created; the
 * link and the run row are written in one transaction so a target never points at a run that does not exist,
 * and a run is never created without its target knowing. {@code error} is set when dispatch was refused.
 */
public record CommandBatchTarget(UUID batchId, AgentId agent, UUID runId, String error, Instant createdAt) {

    /** The same ceiling the dispatch refusal text is bounded to, one place rather than two copies. */
    public static final int MAX_ERROR_CHARS = 256;

    public CommandBatchTarget {
        Objects.requireNonNull(batchId, "batchId");
        Objects.requireNonNull(agent, "agent");
        Objects.requireNonNull(createdAt, "createdAt");
        if (error != null && error.length() > MAX_ERROR_CHARS) {
            throw new IllegalArgumentException("error must be at most " + MAX_ERROR_CHARS + " chars");
        }
    }

    public static CommandBatchTarget pending(UUID batchId, AgentId agent, Instant createdAt) {
        return new CommandBatchTarget(batchId, agent, null, null, createdAt);
    }

    /** Bounds a refusal message to the column width; a null message reads as a generic refusal. */
    public static String boundedError(String message) {
        String text = message == null ? "dispatch refused" : message;
        return text.length() <= MAX_ERROR_CHARS ? text : text.substring(0, MAX_ERROR_CHARS);
    }
}

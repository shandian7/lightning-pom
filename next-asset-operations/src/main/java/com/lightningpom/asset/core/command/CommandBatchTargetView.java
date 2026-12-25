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

/**
 * One target as the console reads it. {@code state} is the run's own status name once a run is linked, or the
 * batch-side facts (QUEUED before dispatch, CANCELLED after a cancel, LOST when the run row is gone, FAILED
 * when dispatch was refused). Kept as a string because it is the wire vocabulary the console already reads.
 */
public record CommandBatchTargetView(String agentId, String runId, String state, String error) {

    public static final String QUEUED = "QUEUED";
    public static final String CANCELLED = "CANCELLED";
    public static final String LOST = "LOST";
    public static final String FAILED = "FAILED";

    /**
     * Derives the target state from the row and its run. A refusal wins over everything; an unlinked target is
     * queued (or cancelled once the batch asked to stop); a linked target whose run row is gone reads lost.
     */
    public static CommandBatchTargetView of(CommandBatchTarget target, CommandRun run, boolean batchCancelled) {
        String agentId = target.agent().value().toString();
        String runId = target.runId() == null ? null : target.runId().toString();
        if (target.error() != null) {
            return new CommandBatchTargetView(agentId, runId, FAILED, target.error());
        }
        if (target.runId() == null) {
            return new CommandBatchTargetView(agentId, null, batchCancelled ? CANCELLED : QUEUED, null);
        }
        if (run == null) {
            return new CommandBatchTargetView(agentId, runId, LOST, null);
        }
        return new CommandBatchTargetView(agentId, runId, run.status().name(), run.failureReason());
    }
}

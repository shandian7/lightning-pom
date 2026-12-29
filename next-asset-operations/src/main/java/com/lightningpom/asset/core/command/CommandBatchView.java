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

import java.util.List;
import java.util.UUID;

/**
 * A batch as the console reads it: the row's facts plus the derived status and the per-target states. The
 * status derivation is domain logic and lives here, not in the application service that loads the rows.
 *
 * <p>Successes are counted, not failures: TIMED_OUT / ABORTED / LOST are terminal but not SUCCEEDED, so an
 * all-timed-out batch reads FAILED rather than slipping through as SUCCEEDED.
 */
public record CommandBatchView(
        UUID id,
        String scriptId,
        String requestedBy,
        String status,
        int targetCount,
        int concurrency,
        long timeoutMillis,
        boolean cancelRequested,
        long createdAtEpochMillis,
        int variableCount,
        int secretCount,
        List<CommandBatchTargetView> targets) {

    public static final String RUNNING = "RUNNING";
    public static final String SUCCEEDED = "SUCCEEDED";
    public static final String FAILED = "FAILED";
    public static final String PARTIAL = "PARTIAL";
    public static final String CANCELLED = "CANCELLED";

    public CommandBatchView {
        targets = List.copyOf(targets);
    }

    /** Derives the batch status from its already-derived target states. */
    public static CommandBatchView of(CommandBatch batch, List<CommandBatchTargetView> targets) {
        Tally tally = tallyTargets(targets);
        String status = deriveStatus(batch.cancelRequested(), tally);
        return new CommandBatchView(
                batch.id(),
                batch.scriptId().toString(),
                batch.requestedBy(),
                status,
                batch.targetCount(),
                batch.concurrency(),
                batch.timeoutMillis(),
                batch.cancelRequested(),
                batch.createdAt().toEpochMilli(),
                batch.variables().size(),
                batch.secretRefs().size(),
                targets);
    }

    private record Tally(int total, int running, int succeeded, boolean allStopped) {}

    private static Tally tallyTargets(List<CommandBatchTargetView> targets) {
        int running = 0;
        int succeeded = 0;
        boolean allStopped = true;
        for (CommandBatchTargetView target : targets) {
            String state = target.state();
            if (CommandBatchTargetView.QUEUED.equals(state) || RUNNING.equals(state)) {
                running++;
            }
            if (SUCCEEDED.equals(state)) {
                succeeded++;
            }
            if (!CommandBatchTargetView.CANCELLED.equals(state) && !"ABORTED".equals(state)) {
                allStopped = false;
            }
        }
        return new Tally(targets.size(), running, succeeded, allStopped);
    }

    private static String deriveStatus(boolean cancelRequested, Tally tally) {
        if (tally.running() > 0) {
            return RUNNING;
        }
        if (cancelRequested) {
            return tally.allStopped() ? CANCELLED : PARTIAL;
        }
        if (tally.succeeded() == tally.total()) {
            return SUCCEEDED;
        }
        if (tally.succeeded() == 0) {
            return FAILED;
        }
        return PARTIAL;
    }
}

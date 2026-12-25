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
 * One stage a runner is still executing, as the runner itself can see it.
 *
 * <p>{@code targetId} is always known: it is the build run id ({@code BUILD_OPEN.requestId}) for a build or
 * the command id for a script, which is what the platform stores on the stage row as
 * {@code build_run_id} / {@code command_run_id}. The four cancellation fields are present only once the
 * runner has received a stop frame for this target - that frame is the only place a runner ever learns the
 * pipeline run id, the stage run id, the attempt and the token. A report without them is still useful (the
 * platform resolves the stage from {@code targetId}); a report with them can be matched without a lookup.
 */
public record StageActivityEntry(
        StageActivityKind kind, String targetId, String runId, String stageRunId, Integer attempt, String ackToken) {

    public StageActivityEntry {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(targetId, "targetId");
        if (targetId.isBlank()) {
            throw new IllegalArgumentException("targetId must not be blank");
        }
        WireText.requireWellFormed(targetId, "targetId");
        if ((runId == null) != (stageRunId == null)
                || (runId == null) != (ackToken == null)
                || (runId == null) != (attempt == null)) {
            throw new IllegalArgumentException("runId, stageRunId, attempt and ackToken travel together");
        }
        if (runId != null) {
            if (runId.isBlank() || stageRunId.isBlank() || ackToken.isBlank()) {
                throw new IllegalArgumentException("cancellation identity must not be blank");
            }
            if (attempt < 1) {
                throw new IllegalArgumentException("attempt must be at least 1");
            }
            WireText.requireWellFormed(runId, "runId");
            WireText.requireWellFormed(stageRunId, "stageRunId");
            WireText.requireWellFormed(ackToken, "ackToken");
        }
    }

    /** The identity-less shape: the platform resolves the stage from the target it dispatched. */
    public static StageActivityEntry of(StageActivityKind kind, String targetId) {
        return new StageActivityEntry(kind, targetId, null, null, null, null);
    }
}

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
package com.lightningpom.pipeline.core.build;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildListener;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.protocol.BuildLogChunk;
import java.time.Instant;
import java.util.UUID;

/**
 * Turns the one terminal a build session delivers into the run row's terminal.
 *
 * <p>A command that exited is a success or a failure by its own code; a platform reason is the failure; a
 * cancel is the cancelled state with no reason of its own; a skip is the up-to-date state, which carries the
 * commit it found rather than an exit code. The store's compare-and-set is what makes a cancel that raced this
 * callback harmless - the second writer reads {@code false} and the history keeps the first.
 *
 * <p>Chunks are the gateway's buffer; this listener's business is only the end. It lives here, outside the
 * use-case package, because it has no caller to name: it is handed to a gateway, not invoked by an operator.
 */
public final class BuildRunRecorder implements BuildListener {

    private final BuildRunStore runs;
    private final TenantId tenant;
    private final UUID runId;

    public BuildRunRecorder(BuildRunStore runs, TenantId tenant, UUID runId) {
        this.runs = runs;
        this.tenant = tenant;
        this.runId = runId;
    }

    @Override
    public void chunk(BuildLogChunk chunk) {
        // The transcript is the gateway's; the row's business is the one terminal below.
    }

    @Override
    public void ended(
            Integer exitCode,
            String failed,
            boolean logTruncated,
            String commitSha,
            String sourceRevision,
            boolean skipped) {
        BuildRunStatus status;
        if (skipped) {
            status = BuildRunStatus.UP_TO_DATE;
        } else if (exitCode != null) {
            status = exitCode == 0 ? BuildRunStatus.SUCCEEDED : BuildRunStatus.FAILED;
        } else if ("CANCELLED".equals(failed)) {
            status = BuildRunStatus.CANCELLED;
        } else {
            status = BuildRunStatus.FAILED;
        }
        Instant now = Instant.now();
        if (status == BuildRunStatus.CANCELLED
                && runs.find(tenant, runId).map(BuildRun::cancelRequestedAt).isPresent()) {
            // The ACK path owns this terminal. BUILD_END proves the daemon returned; only STAGE_EXIT_ACK proves
            // the process tree is gone.
            return;
        }
        runs.finish(tenant, runId, status, exitCode, failed, commitSha, sourceRevision, logTruncated, now);
    }

    @Override
    public void lost(String reason) {
        BuildRun run = runs.find(tenant, runId).orElse(null);
        if (run != null && run.cancelRequestedAt() != null && !run.isTerminal()) {
            return;
        }
        runs.finish(tenant, runId, BuildRunStatus.FAILED, null, reason, null, false, Instant.now());
    }
}

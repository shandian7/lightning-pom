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
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The release rows: one batch per request and one target row per machine it ships to.
 *
 * <p>Three schema facts carry the state machine. {@link #createRunning} writes the batch and its targets in one
 * transaction and answers false when the run already has a running batch - the uniqueness is the batch's
 * {@code running_run_id} index, not a read this adapter hopes is still true when it writes. {@link #finishTarget}
 * and {@link #finishBatch} are compare-and-sets from {@code RUNNING}, so a late second finish keeps the first
 * answer.
 *
 * <p>The aggregate counts are written only by {@link #finishBatch}; while the batch runs, the per-target rows are
 * the only progress there is.
 */
public interface BuildReleaseStore {

    /**
     * Writes the running batch, its target rows and the run's single release claim in one step.
     *
     * @return false when this run already has a running batch; the caller answers with its own refusal rather
     *     than writing a second one
     */
    boolean createRunning(BuildReleaseBatch batch, List<BuildRelease> targets);

    Optional<BuildReleaseBatch> findBatch(TenantId tenant, UUID batchId);

    /** The batch still running for one run, if any; the read the refusal message uses. */
    Optional<BuildReleaseBatch> findRunningForRun(TenantId tenant, UUID runId);

    /**
     * Records an operator's intent to stop a batch. The write is a compare-and-set on the running status,
     * so the first cancel wins and a second caller cannot audit a stop it did not cause.
     *
     * @return false when the batch is missing, not this tenant's, or already terminal
     */
    boolean requestCancel(TenantId tenant, UUID batchId, Instant requestedAt);

    /** What the driver reads at each step boundary; a missing or finished batch reads false. */
    boolean cancelRequested(TenantId tenant, UUID batchId);

    /** The run's release history, newest first. */
    List<BuildReleaseBatch> recentForRun(TenantId tenant, UUID runId, int limit);

    /** The configuration's release history across runs, newest first; the rollback picker reads this. */
    List<BuildReleaseBatch> recentForConfig(TenantId tenant, UUID configId, int limit);

    /** The fallback window for adapters without a database; the JDBC adapter never reads this many. */
    int PAGE_FALLBACK_LIMIT = 1000;

    /** One page of a run's release history; the parent configuration's scope is checked by the use case. */
    default PageResult<BuildReleaseBatch> pageRecentForRun(TenantId tenant, UUID runId, PageRequest request) {
        List<BuildReleaseBatch> all = recentForRun(tenant, runId, PAGE_FALLBACK_LIMIT);
        int from = (int) Math.min(request.offset(), all.size());
        int to = Math.min(from + request.size(), all.size());
        return PageResult.of(all.subList(from, to), all.size(), request);
    }

    /** One page of a configuration's release history across runs. */
    default PageResult<BuildReleaseBatch> pageRecentForConfig(TenantId tenant, UUID configId, PageRequest request) {
        List<BuildReleaseBatch> all = recentForConfig(tenant, configId, PAGE_FALLBACK_LIMIT);
        int from = (int) Math.min(request.offset(), all.size());
        int to = Math.min(from + request.size(), all.size());
        return PageResult.of(all.subList(from, to), all.size(), request);
    }

    /** One batch's target rows, in the order they were written. */
    List<BuildRelease> targets(TenantId tenant, UUID batchId);

    Optional<BuildRelease> findTarget(TenantId tenant, UUID targetId);

    /** Marks the target as started; false when it is already terminal or not this tenant's. */
    boolean startTarget(TenantId tenant, UUID targetId, Instant startedAt);

    /**
     * Ends one target row.
     *
     * @return false when the row was already terminal, or no row of this tenant carries that id
     */
    boolean finishTarget(
            TenantId tenant,
            UUID targetId,
            BuildReleaseStatus status,
            int artifactCount,
            long artifactBytes,
            String failureReason,
            String failureDetail,
            Instant finishedAt);

    /**
     * Ends the batch with its aggregate.
     *
     * @return false when the batch was already terminal, or no batch of this tenant carries that id
     */
    boolean finishBatch(
            TenantId tenant,
            UUID batchId,
            BuildReleaseBatchStatus status,
            int succeededCount,
            int failedCount,
            int artifactCount,
            long artifactBytes,
            String failureReason,
            String failureDetail,
            Instant finishedAt);
}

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
package com.lightningpom.core.build;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.protocol.StageExitResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The run rows: the tenant's history of what was built, and the state machine the control plane moves.
 *
 * <p>Two writes are compare-and-set on the status the row is leaving, because two ends race for the same
 * terminal: the operator's cancel, the runner's own end frame, and the session tearing down all try to close
 * one run. The first writer wins and the others read {@code false} - not an error, an answer that says this
 * caller was not the one that ended it.
 */
public interface BuildRunStore {

    /**
     * Writes the queued row and allocates its {@code buildNo} in one step. The number is the tenant-visible
     * counter per configuration and the workspace segment on the runner, so a duplicate is a correctness
     * problem rather than a cosmetic one: the unique index on {@code (tenant_id, config_id, build_no)} is the
     * rule, and the adapter retries the allocation when a concurrent request won the same number.
     */
    BuildRun createQueued(
            TenantId tenant, UUID id, UUID configId, AgentId runnerId, String requestedBy, Instant requestedAt);

    Optional<BuildRun> find(TenantId tenant, UUID id);

    /**
     * The newest runs of one configuration, newest first and capped. The console's history drawer reads this;
     * the transcript stays with {@code GET .../runs/{runId}}, so a history page never carries a build's output.
     */
    List<BuildRun> recent(TenantId tenant, UUID configId, int limit);

    /**
     * The fallback window an adapter without a database answers a page from. It is not a product
     * cap: the JDBC adapter counts and pages in the database and never reads this many rows.
     */
    int PAGE_FALLBACK_LIMIT = 1000;

    /**
     * One page of a configuration's run history. The parent configuration's row scope is checked by
     * the use case, so the page itself is keyed by tenant and configuration; the default slices
     * {@link #recent} within {@link #PAGE_FALLBACK_LIMIT}.
     */
    default PageResult<BuildRun> pageRecent(TenantId tenant, UUID configId, PageRequest request) {
        List<BuildRun> all = recent(tenant, configId, PAGE_FALLBACK_LIMIT);
        int from = (int) Math.min(request.offset(), all.size());
        int to = Math.min(from + request.size(), all.size());
        return PageResult.of(all.subList(from, to), all.size(), request);
    }

    /**
     * The commit the last successful run of one configuration built, if its history has one. This is what a
     * "build only new commits" start compares the branch head against; failed and cancelled runs are skipped
     * on purpose, so a commit that never produced an artifact is retried instead of being treated as done.
     */
    Optional<String> findLastSucceededCommit(TenantId tenant, UUID configId);

    /** Files one idempotent cancellation request; false when the run already left an active state. */
    default boolean requestCancel(TenantId tenant, UUID id, String ackToken, Instant deadline, Instant requestedAt) {
        return false;
    }

    /** Persists the runner's ACK and closes the run only when the whole process tree is confirmed gone. */
    default boolean acknowledgeCancel(
            TenantId tenant, UUID id, String ackToken, StageExitResult result, boolean descendantsExited, Instant at) {
        return false;
    }

    /** Active cancellation requests whose confirmation deadline has passed. */
    default List<BuildRun> cancellationsDue(Instant now) {
        return List.of();
    }

    /** The SVN revision the last successful run of this configuration checked out, if any. */
    default Optional<String> findLastSucceededRevision(TenantId tenant, UUID configId) {
        return Optional.empty();
    }

    /** Moves a queued row to running; {@code false} when it already left the queue by another path. */
    boolean markRunning(TenantId tenant, UUID id, Instant startedAt);

    /**
     * Ends a non-terminal row. {@code false} when the row was already terminal - the caller's write lost the
     * race and its reason is not the one the history keeps.
     *
     * @param commitSha the head the clone landed on, or null when no clone completed
     * @param sourceRevision the SVN revision the checkout landed on, or null for a git run
     */
    default boolean finish(
            TenantId tenant,
            UUID id,
            BuildRunStatus status,
            Integer exitCode,
            String failureReason,
            String commitSha,
            boolean logTruncated,
            Instant finishedAt) {
        return finish(tenant, id, status, exitCode, failureReason, commitSha, null, logTruncated, finishedAt);
    }

    /** The source-revision shape: a run may name the SVN revision instead of (or as well as) a git commit. */
    boolean finish(
            TenantId tenant,
            UUID id,
            BuildRunStatus status,
            Integer exitCode,
            String failureReason,
            String commitSha,
            String sourceRevision,
            boolean logTruncated,
            Instant finishedAt);
}

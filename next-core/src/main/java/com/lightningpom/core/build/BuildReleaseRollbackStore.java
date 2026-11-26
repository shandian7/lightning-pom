package com.lightningpom.core.build;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The rollback rows: one row per operator's attempt to take a release's files back.
 *
 * <p>The row is created while the rollback runs and finished when every target has an answer, so the
 * history of a release is the history of what was done to it - forwards and backwards - without the
 * release's own terminal being rewritten.
 */
public interface BuildReleaseRollbackStore {

    /**
     * Writes the running rollback.
     *
     * @return false when this release already has a rollback running; the caller answers with its own
     *     refusal rather than starting a second one over the same files
     */
    boolean createRunning(BuildReleaseRollback rollback, List<UUID> targetIds);

    /** The exact targets this rollback was filed for, in a deterministic order. */
    List<UUID> targetIds(TenantId tenant, UUID rollbackId);

    Optional<BuildReleaseRollback> find(TenantId tenant, UUID rollbackId);

    /** The rollbacks of one release, newest first. */
    List<BuildReleaseRollback> recentForBatch(TenantId tenant, UUID batchId, int limit);

    /** The fallback window for adapters without a database (D2); the JDBC adapter never reads this many. */
    int PAGE_FALLBACK_LIMIT = 1000;

    /** One page of a release's rollback history (D2). */
    default PageResult<BuildReleaseRollback> pageRecentForBatch(TenantId tenant, UUID batchId, PageRequest request) {
        List<BuildReleaseRollback> all = recentForBatch(tenant, batchId, PAGE_FALLBACK_LIMIT);
        int from = (int) Math.min(request.offset(), all.size());
        int to = Math.min(from + request.size(), all.size());
        return PageResult.of(all.subList(from, to), all.size(), request);
    }

    /**
     * Ends the rollback with the per-target counts.
     *
     * <p>The write is a compare-and-set on the running status, so the first ending wins and a late second
     * one keeps the first answer.
     */
    boolean finish(
            TenantId tenant,
            UUID rollbackId,
            BuildReleaseRollbackStatus status,
            int succeededCount,
            int failedCount,
            String failureReason,
            String failureDetail,
            Instant finishedAt);
}

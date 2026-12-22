package com.lightningpom.pipeline.core.build;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildReleaseStepKind;
import com.lightningpom.core.build.BuildReleaseStepStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The structured step log of a release batch.
 *
 * <p>Two operations, because the log is append-only from the orchestration's side and cursor-read from the
 * console's: {@link #append} writes one ended step, {@link #read} answers the rows after the caller's last
 * sequence. The store assigns the sequence, so concurrent targets interleave honestly without a shared
 * counter in the runner.
 */
public interface BuildReleaseStepStore {

    /**
     * Appends one step row.
     *
     * @param targetId the target the step belongs to, or null for a batch-level pull
     */
    void append(
            TenantId tenant,
            UUID batchId,
            UUID targetId,
            BuildReleaseStepKind kind,
            BuildReleaseStepStatus status,
            String detail,
            Instant occurredAt);

    /**
     * The steps after {@code afterSequence}, oldest first.
     *
     * @param targetId optional filter; null reads the whole batch
     * @param limit the caller's bounded page size
     */
    List<BuildReleaseStep> read(TenantId tenant, UUID batchId, UUID targetId, long afterSequence, int limit);
}

package com.lightningpom.observability.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildReleaseBatch;
import java.util.List;
import java.util.UUID;

/**
 * The release batches the observability service reads.
 *
 * <p>They belong to the pipeline-build service; an alert about a failed or partial release reads them to
 * know which releases ended badly.
 */
public interface BuildReleaseStore {

    /** The batches of one build configuration, newest first, at most {@code limit} of them. */
    List<BuildReleaseBatch> recentForConfig(TenantId tenant, UUID configId, int limit);
}

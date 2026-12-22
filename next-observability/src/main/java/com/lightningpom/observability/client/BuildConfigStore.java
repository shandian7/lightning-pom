package com.lightningpom.observability.client;

import com.lightningpom.core.TenantId;
import java.util.List;

/**
 * The build configurations the observability service reads.
 *
 * <p>They belong to the pipeline-build service; an alert evaluation reads them to know which builds to look
 * at. The tenant is an argument of the call rather than an attribute of the store.
 */
public interface BuildConfigStore {

    /** The tenant's build configurations. */
    List<BuildConfig> list(TenantId tenant);
}

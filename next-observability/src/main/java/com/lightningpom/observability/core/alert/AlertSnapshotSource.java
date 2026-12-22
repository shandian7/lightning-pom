package com.lightningpom.observability.core.alert;

import com.lightningpom.core.TenantId;
import java.time.Instant;

/** The one read the evaluator and the preview share; the production implementation is the snapshot builder. */
@FunctionalInterface
public interface AlertSnapshotSource {

    AlertSnapshot build(TenantId tenant, Instant now);
}

package com.lightningpom.core.pipeline;

import java.util.UUID;

/** Which run this is: identity, definition version/snapshot, run number, trigger and idempotency key. */
public record RunIdentity(
        UUID id,
        UUID tenantId,
        UUID definitionId,
        int definitionVersion,
        String definitionSnapshotJson,
        long runNo,
        PipelineTriggerSource triggerSource,
        String triggeredBy,
        String idempotencyKey,
        UUID rerunOf) {}

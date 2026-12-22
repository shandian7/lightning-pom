package com.lightningpom.asset.core.usecase;

import com.lightningpom.core.TenantId;
import java.util.Optional;
import java.util.UUID;

/**
 * Presents the asset-operations script store through the narrow port the pipeline service reads. The split
 * moved {@code RunScriptTriggerUseCase} into pipeline and gave it a read-only view of scripts (identity and
 * kind); the store itself stays with asset. This adapter is only for tests that drive the moved use case
 * with the in-memory asset store.
 */
final class PipelineScriptStoreAdapter implements com.lightningpom.pipeline.client.ScriptStore {

    private final com.lightningpom.asset.core.script.ScriptStore delegate;

    PipelineScriptStoreAdapter(com.lightningpom.asset.core.script.ScriptStore delegate) {
        this.delegate = delegate;
    }

    @Override
    public Optional<com.lightningpom.pipeline.client.Script> find(TenantId tenant, UUID id) {
        return delegate.find(tenant, id).map(s -> new com.lightningpom.pipeline.client.Script(s.id(), s.kind()));
    }
}

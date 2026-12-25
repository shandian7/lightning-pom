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

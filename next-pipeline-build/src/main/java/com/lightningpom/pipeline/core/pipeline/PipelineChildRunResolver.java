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
package com.lightningpom.pipeline.core.pipeline;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Resolves the authoritative child run for one parent stage. */
public final class PipelineChildRunResolver {

    private final PipelineCrossTenantRunLinkStore links;

    public PipelineChildRunResolver(PipelineCrossTenantRunLinkStore links) {
        this.links = Objects.requireNonNull(links, "links");
    }

    public Optional<ChildRun> resolve(
            UUID parentTenantId, UUID parentRunId, UUID parentStageRunId, UUID cachedSubRunId) {
        Optional<PipelineCrossTenantRunLink> link = links.find(parentTenantId, parentRunId, parentStageRunId);
        if (link.isPresent()) {
            PipelineCrossTenantRunLink found = link.orElseThrow();
            return Optional.of(new ChildRun(found.childTenantId(), found.childRunId(), true, found.id()));
        }
        return cachedSubRunId == null
                ? Optional.empty()
                : Optional.of(new ChildRun(parentTenantId, cachedSubRunId, false, null));
    }

    public record ChildRun(UUID tenantId, UUID runId, boolean crossTenant, UUID linkId) {}
}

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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.core.pipeline.PipelineGrantValidator;
import java.time.Clock;
import java.util.Objects;
import java.util.UUID;

/** Shared save-time and dispatch-time resolver for one sub-pipeline call. */
public final class PipelineSubPipelineCallResolver {

    private final PipelineDefinitionQueries definitions;
    private final PipelineDefinitionRevisionStore revisions;
    private final PipelineGrantStore grants;
    private final PipelineFeatures features;
    private final Clock clock;

    public PipelineSubPipelineCallResolver(
            PipelineDefinitionQueries definitions,
            PipelineDefinitionRevisionStore revisions,
            PipelineGrantStore grants,
            PipelineFeatures features,
            Clock clock) {
        this.definitions = Objects.requireNonNull(definitions, "definitions");
        this.revisions = revisions;
        this.grants = grants;
        this.features = features == null ? PipelineFeatures.disabled() : features;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public ResolvedCall resolve(TenantId tenant, UUID currentDefinitionId, UUID targetId, Long version) {
        PipelineDefinition local =
                definitions.findDefinition(tenant.value(), targetId).orElse(null);
        if (local != null) {
            return new ResolvedCall(tenant, snapshot(tenant, targetId, version, local), null, false);
        }
        if (!features.crossTenant()) {
            throw new PipelineGraphInvalidException("sub-pipeline definition does not exist");
        }
        if (grants == null || currentDefinitionId == null) {
            throw new PipelineGrantInvalidException("cross-tenant sub-pipeline requires a CALL grant");
        }
        PipelineGrant outbound = grants.findOutbound(tenant.value(), currentDefinitionId, targetId)
                .orElseThrow(
                        () -> new PipelineGrantInvalidException("cross-tenant sub-pipeline requires a CALL grant"));
        PipelineGrant inbound =
                grants.find(outbound.counterpartyTenantId(), outbound.id()).orElse(null);
        var blocker = PipelineGrantValidator.callBlocker(
                outbound, inbound, tenant.value(), currentDefinitionId, targetId, clock.instant());
        if (blocker.isPresent()) {
            if ("GRANT_EXPIRED".equals(blocker.get())) {
                throw new PipelineGrantExpiredException("pipeline grant has expired");
            }
            throw new PipelineGrantInvalidException("pipeline grant does not cover this sub-pipeline call");
        }
        TenantId targetTenant = new TenantId(outbound.counterpartyTenantId());
        PipelineDefinition foreign = definitions
                .findDefinition(targetTenant.value(), targetId)
                .orElseThrow(() -> new PipelineGraphInvalidException("sub-pipeline definition does not exist"));
        return new ResolvedCall(targetTenant, snapshot(targetTenant, targetId, version, foreign), outbound.id(), true);
    }

    private PipelineDefinitionSnapshot snapshot(
            TenantId tenant, UUID targetId, Long version, PipelineDefinition current) {
        if (!current.enabled()) {
            throw new PipelineGraphInvalidException("sub-pipeline definition is disabled");
        }
        PipelineDefinitionSnapshot target;
        if (version != null) {
            if (version < 1 || revisions == null) {
                throw new PipelineFormatUnsupportedException("requested sub-pipeline version is unavailable");
            }
            target = revisions
                    .findSnapshot(tenant.value(), targetId, version.intValue())
                    .orElseThrow(() ->
                            new PipelineFormatUnsupportedException("requested sub-pipeline version is unavailable"));
        } else {
            target = PipelineDefinitionSnapshot.ofAll(current);
        }
        if (!target.enabled()) {
            throw new PipelineGraphInvalidException("sub-pipeline revision is disabled");
        }
        return target;
    }

    public record ResolvedCall(
            TenantId tenant, PipelineDefinitionSnapshot snapshot, UUID grantId, boolean crossTenant) {}
}

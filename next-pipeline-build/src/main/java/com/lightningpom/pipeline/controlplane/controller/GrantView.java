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
package com.lightningpom.pipeline.controlplane.controller;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineGrantViewGroups.GrantViewDefinitions;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineGrantViewGroups.GrantViewIdentity;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineGrantViewGroups.GrantViewMeta;
import java.util.Set;
import java.util.UUID;

/**
 * The caller's own mirror row, plus the readable names behind the ids. A name is only ever read for a
 * pair this grant already names, so the view cannot be used to look up a definition the caller has no
 * established relationship with; when no row answers (the counterparty has not approved yet, or the
 * definition is gone) the name is null and the console keeps showing the id.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record GrantView(
        @JsonUnwrapped GrantViewIdentity identity,
        @JsonUnwrapped GrantViewDefinitions definitions,
        @JsonUnwrapped GrantViewMeta meta) {
    public GrantView(
            UUID id,
            UUID tenantId,
            PipelineGrant.Direction direction,
            UUID counterpartyTenantId,
            String counterpartyTenantName,
            UUID upstreamDefinitionId,
            String upstreamDefinitionName,
            UUID downstreamDefinitionId,
            String downstreamDefinitionName,
            Set<PipelineGrant.Scope> scopes,
            boolean enabled,
            boolean approved,
            Long expiresAtEpochMillis,
            long createdAtEpochMillis,
            long updatedAtEpochMillis) {
        this(
                new GrantViewIdentity(id, tenantId, direction, counterpartyTenantId, counterpartyTenantName),
                new GrantViewDefinitions(
                        upstreamDefinitionId, upstreamDefinitionName, downstreamDefinitionId, downstreamDefinitionName),
                new GrantViewMeta(
                        scopes, enabled, approved, expiresAtEpochMillis, createdAtEpochMillis, updatedAtEpochMillis));
    }

    public UUID id() {
        return identity.id();
    }

    public UUID tenantId() {
        return identity.tenantId();
    }

    public PipelineGrant.Direction direction() {
        return identity.direction();
    }

    public UUID counterpartyTenantId() {
        return identity.counterpartyTenantId();
    }

    public String counterpartyTenantName() {
        return identity.counterpartyTenantName();
    }

    public UUID upstreamDefinitionId() {
        return definitions.upstreamDefinitionId();
    }

    public String upstreamDefinitionName() {
        return definitions.upstreamDefinitionName();
    }

    public UUID downstreamDefinitionId() {
        return definitions.downstreamDefinitionId();
    }

    public String downstreamDefinitionName() {
        return definitions.downstreamDefinitionName();
    }

    public Set<PipelineGrant.Scope> scopes() {
        return meta.scopes();
    }

    public boolean enabled() {
        return meta.enabled();
    }

    public boolean approved() {
        return meta.approved();
    }

    public Long expiresAtEpochMillis() {
        return meta.expiresAtEpochMillis();
    }

    public long createdAtEpochMillis() {
        return meta.createdAtEpochMillis();
    }

    public long updatedAtEpochMillis() {
        return meta.updatedAtEpochMillis();
    }
}

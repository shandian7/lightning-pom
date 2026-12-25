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
package com.lightningpom.pipeline.controlplane.api.groups;

import com.lightningpom.core.pipeline.PipelineGrant;
import java.util.Set;
import java.util.UUID;

/** Grouped fields for the pipeline grant view. */
public final class PipelineGrantViewGroups {

    private PipelineGrantViewGroups() {}

    public record GrantViewIdentity(
            UUID id,
            UUID tenantId,
            PipelineGrant.Direction direction,
            UUID counterpartyTenantId,
            String counterpartyTenantName) {}

    public record GrantViewDefinitions(
            UUID upstreamDefinitionId,
            String upstreamDefinitionName,
            UUID downstreamDefinitionId,
            String downstreamDefinitionName) {}

    public record GrantViewMeta(
            Set<PipelineGrant.Scope> scopes,
            boolean enabled,
            boolean approved,
            Long expiresAtEpochMillis,
            long createdAtEpochMillis,
            long updatedAtEpochMillis) {}
}

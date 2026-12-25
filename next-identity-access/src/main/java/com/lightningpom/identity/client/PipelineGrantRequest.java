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
package com.lightningpom.identity.client;

import com.lightningpom.core.pipeline.PipelineGrant;
import java.util.Set;
import java.util.UUID;

/**
 * The request that mints one half of a pipeline grant.
 *
 * <p>The shape is the one the pipeline-build service already accepts: the direction this tenant's half
 * points, the counterparty, the two definitions the grant joins, the scopes it carries, whether it starts
 * enabled, and when it expires.
 */
public record PipelineGrantRequest(
        PipelineGrant.Direction direction,
        UUID counterpartyTenantId,
        UUID upstreamDefinitionId,
        UUID downstreamDefinitionId,
        Set<PipelineGrant.Scope> scopes,
        Boolean enabled,
        Long expiresAtEpochMillis) {}

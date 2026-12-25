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

import java.util.UUID;

/**
 * One cross-tenant run link, as the pipeline-build service reports it.
 *
 * <p>A link is the edge between a parent run in one tenant and a child run in another. Both sides are named
 * because the authorization is a comparison between them: the link's grant, the two tenants, and the two
 * definitions.
 */
public record PipelineCrossTenantLinkSummary(
        UUID parentTenantId,
        UUID parentRunId,
        UUID parentStageRunId,
        UUID parentDefinitionId,
        UUID childTenantId,
        UUID childRunId,
        UUID childDefinitionId,
        UUID grantId,
        LinkState state) {

    /**
     * Where the link is in its delivery: queued, claimed by a worker, applied, or failed.
     *
     * <p>The states are the pipeline-build service's own; they are repeated here because the identity
     * service reads them to decide whether a child run is visible, and a service may not import another
     * service's classes.
     */
    public enum LinkState {
        PENDING,
        CLAIMED,
        APPLIED,
        FAILED
    }
}

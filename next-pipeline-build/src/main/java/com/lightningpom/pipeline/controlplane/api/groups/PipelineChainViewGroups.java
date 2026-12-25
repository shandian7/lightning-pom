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

import com.lightningpom.pipeline.core.pipeline.PipelineChainEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineChainTrigger;
import java.util.UUID;

/** Grouped fields for the pipeline chain event view; kept out of the controller sources as an internal shape. */
public final class PipelineChainViewGroups {

    private PipelineChainViewGroups() {}

    public record ChainEventViewIds(
            UUID id, UUID chainTriggerId, UUID upstreamRunId, UUID upstreamDefinitionId, UUID downstreamDefinitionId) {}

    public record ChainEventViewRun(
            com.lightningpom.core.pipeline.PipelineRunStatus upstreamStatus,
            PipelineChainTrigger.OnStatus onStatus,
            PipelineChainEvent.State state,
            String reason,
            UUID downstreamRunId) {}

    public record ChainEventViewMeta(
            int attempts, Long nextAttemptAtEpochMillis, long createdAtEpochMillis, long updatedAtEpochMillis) {}
}

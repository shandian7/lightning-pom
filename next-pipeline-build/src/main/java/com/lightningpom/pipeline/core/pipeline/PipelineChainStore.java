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

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped chain configuration plus the system-scoped dispatch outbox. */
public interface PipelineChainStore {

    PipelineChainTrigger create(PipelineChainTrigger chain);

    Optional<PipelineChainTrigger> find(UUID tenantId, UUID chainId);

    /** Includes a soft-deleted edge so a later create can restore its historical identity. */
    Optional<PipelineChainTrigger> findByEdge(
            UUID tenantId,
            UUID upstreamDefinitionId,
            UUID downstreamDefinitionId,
            PipelineChainTrigger.OnStatus onStatus);

    List<PipelineChainTrigger> chains(UUID tenantId, UUID definitionId);

    /** Every live edge, including disabled edges, for save-time cycle detection. */
    List<PipelineChainTrigger> graph(UUID tenantId);

    List<PipelineChainTrigger> enabledForUpstream(UUID tenantId, UUID upstreamDefinitionId);

    boolean update(PipelineChainTrigger chain);

    boolean delete(UUID tenantId, UUID chainId, Instant at);

    List<PipelineRun> terminalRunsAwaitingChain(Instant now, Instant afterEndedAt, UUID afterId, int limit);

    boolean markChainEnqueued(UUID tenantId, UUID runId, Instant at);

    PageResult<PipelineChainEvent> events(UUID tenantId, UUID upstreamRunId, PageRequest page);

    /** The newest events of one configured chain, newest first. */
    PageResult<PipelineChainEvent> eventsForChain(UUID tenantId, UUID chainId, PageRequest page);

    List<PipelineChainEvent> dueEvents(Instant now, int limit);

    /**
     * Claims up to {@code limit} due events and returns them carrying their claim token. MySQL takes each
     * row with {@code FOR UPDATE SKIP LOCKED} inside a transaction; SQLite and a store without a transaction
     * manager keep the conditional-update CAS.
     */
    List<PipelineChainEvent> claimDueEvents(Instant now, Instant claimExpiresAt, int limit);

    boolean createEvent(PipelineChainEvent event);

    boolean claimEvent(UUID tenantId, UUID eventId, String token, Instant expiresAt, Instant now);

    boolean deferEvent(UUID tenantId, UUID eventId, String token, Instant nextAttemptAt, Instant now);

    boolean retryEvent(UUID tenantId, UUID eventId, String token, int attempts, Instant nextAttemptAt, Instant now);

    boolean startEvent(UUID tenantId, UUID eventId, String token, UUID downstreamRunId, Instant now);

    boolean skipEvent(UUID tenantId, UUID eventId, String token, String reason, Instant now);

    boolean failEvent(UUID tenantId, UUID eventId, String token, String reason, Instant now);

    int queuedRunCount(UUID tenantId, UUID definitionId);

    int queuedEventCount(UUID tenantId, UUID definitionId);

    /** Serializes busy checks and downstream run creation on MySQL; SQLite relies on its write transaction. */
    boolean lockDownstream(UUID tenantId, UUID definitionId);

    int deleteEventsBefore(Instant before);
}

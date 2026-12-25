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
package com.lightningpom.asset.core.command;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The batch rows and their targets: the queue a bounded dispatcher fills. The lease is a database row, so a
 * second control-plane instance cannot dispatch the same batch and a crashed instance is taken over when the
 * lease expires.
 *
 * <p>The link between a target and the run it dispatched is written in the same transaction as the run row
 * (see {@code RunScriptUseCase.start}'s in-transaction hook), so a target never points at a run that does not
 * exist and a run is never created without its target knowing.
 */
public interface CommandBatchStore {

    /** Writes the batch and its pending targets together. */
    CommandBatch create(CommandBatch batch, List<CommandBatchTarget> targets);

    Optional<CommandBatch> find(TenantId tenant, UUID id);

    /**
     * One page of the tenant's command batches for a caller's row scope. A batch is a dispatch of a
     * script, so its scope key is {@code script_id} under the SCRIPT resource (one of the two scopes the
     * DISPATCH_COMMAND action carries). SCRIPT has an owner column but this read scopes by the script the
     * batch ran, not by who requested it; CUSTOM ids are script ids.
     */
    PageResult<CommandBatch> page(TenantId tenant, ResolvedScope scope, String callerId, PageRequest request);

    List<CommandBatchTarget> targets(UUID batchId);

    /** All targets for several batches at once, so a page of batches is assembled without a query per row. */
    List<CommandBatchTarget> targetsFor(Collection<UUID> batchIds);

    /** Flips the cancel flag once; {@code false} when it was already set (or the batch is not this tenant's). */
    boolean requestCancel(TenantId tenant, UUID id);

    /** Links a dispatched run to its target. Called inside the run row's own transaction. */
    void linkTarget(UUID batchId, AgentId agent, UUID runId);

    void failTarget(UUID batchId, AgentId agent, String error);

    /** Unleased batches that still have a pending target, oldest first, up to {@code limit}. */
    List<CommandBatch> claimDue(Instant now, int limit);

    /** Claims the lease for {@code owner} until {@code until}; {@code false} when another instance holds it. */
    boolean claim(UUID batchId, String owner, Instant until);

    void renewLease(UUID batchId, String owner, Instant until);

    /** How many of the batch's targets have a run still QUEUED or RUNNING. */
    int activeCount(UUID batchId);

    /** Pending (unlinked, unfailed) target agents, oldest first, up to {@code limit}. */
    List<AgentId> pendingTargets(UUID batchId, int limit);

    /** Deletes this tenant's batches created before {@code cutoff} (targets by explicit delete). Returns rows went. */
    int sweep(TenantId tenant, Instant cutoff);

    /**
     * Linked targets whose run is still QUEUED and was created before {@code cutoff}: the executor died before
     * it could mark the run running, so the command never ran. The dispatcher fails these rather than let them
     * hold a slot forever.
     */
    List<CommandBatchStaleRun> staleQueued(Instant cutoff);
}

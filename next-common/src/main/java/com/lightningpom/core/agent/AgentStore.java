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
package com.lightningpom.core.agent;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

public interface AgentStore {

    /**
     * Fails when the tenant already holds an agent with the same name. Dispatch addresses a machine by its id,
     * so the handle a name has to stay unambiguous for is the one an operator reads: the fleet list is ordered
     * and shown by name, and every refusal and audit line about a machine quotes it back that way. Two agents
     * answering to one name is a correctness problem for whoever is reading, not a cosmetic one.
     */
    void save(AgentRecord agent);

    Optional<AgentRecord> findById(TenantId tenant, AgentId id);

    /**
     * Not how the one-name-per-tenant rule above is enforced: that is {@code uq_agent_name} and the violation
     * {@link #save} reads back from it. Asking here first would be the read-then-decide shape the ports
     * deliberately avoid.
     */
    Optional<AgentRecord> findByName(TenantId tenant, String name);

    /**
     * The fleet: the AGENT rows of this tenant, ordered however the adapter reads them. A build runner
     * shares this table and is deliberately absent here - it is not a machine anybody
     * dispatches to; {@link #listRunners} is its read.
     */
    List<AgentRecord> list(TenantId tenant);

    /**
     * One page of the fleet for a caller's row scope. The default answers from {@link #list} and
     * slices in memory, which is the correct semantics for an adapter that owns no database - and is
     * what keeps the port honest for the in-memory test adapters. {@code JdbcAgentStore} overrides it
     * with {@code COUNT(*)} and {@code LIMIT/OFFSET} over the same predicate, so the total a console
     * shows is the tenant's count rather than the page's own size.
     *
     * <p>AGENT has no owner column ({@code ResourceType.supportsSelf} is false), so SELF contributes
     * nothing here; CUSTOM ids are the agent ids.
     */
    default PageResult<AgentRecord> page(
            TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
        String needle = query == null ? null : query.toLowerCase(Locale.ROOT);
        List<AgentRecord> visible = list(tenant).stream()
                .filter(agent -> scope.allows(agent.id().value(), null, callerId))
                .filter(agent ->
                        needle == null || agent.name().toLowerCase(Locale.ROOT).contains(needle))
                .toList();
        int from = (int) Math.min(request.offset(), visible.size());
        int to = Math.min(from + request.size(), visible.size());
        return PageResult.of(visible.subList(from, to), visible.size(), request);
    }

    /** The RUNNER rows of this tenant; the build domain's roster read. */
    List<AgentRecord> listRunners(TenantId tenant);

    void markSeen(TenantId tenant, AgentId id, Instant seenAt);

    /**
     * Marks an agent revoked. Revocation is not a delete: the row is what the audit chain refers to, and
     * a machine that stops being managed still has to appear in the record of what was done to it.
     */
    void markRevoked(TenantId tenant, AgentId id, Instant revokedAt);

    /** The current revocation fence; zero for an unknown id or an in-memory adapter. */
    default long revocationEpoch(TenantId tenant, AgentId id) {
        return 0;
    }

    /**
     * Atomically records the first trusted heartbeat/version after a signed handshake. The JDBC adapter fences
     * this with the revocation epoch; the default exists for in-memory test adapters.
     */
    default boolean activateIfActive(
            TenantId tenant,
            AgentId id,
            long expectedRevocationEpoch,
            Instant seenAt,
            String agentVersion,
            boolean runningCommandsAdvertised) {
        Optional<AgentRecord> current = findById(tenant, id);
        if (current.isEmpty() || current.get().isRevoked() || revocationEpoch(tenant, id) != expectedRevocationEpoch) {
            return false;
        }
        markSeen(tenant, id, seenAt);
        if (runningCommandsAdvertised) {
            markRunningCommandsAdvertised(tenant, id);
        }
        return true;
    }

    /**
     * Records that this machine has advertised the running-commands report. Monotonic: a machine that
     * promised the report once is capable of it, and a later session that stays silent does not take that
     * back. Written once per authenticated handshake, never per heartbeat.
     *
     * <p>The fact is persisted because the capability itself lives on the in-memory session of whichever
     * instance holds the socket, while the read that needs it may land on any instance. Without it an empty
     * command mirror cannot say whether the machine is idle or never promised a report at all.
     */
    void markRunningCommandsAdvertised(TenantId tenant, AgentId id);

    /** Whether this machine has ever advertised the running-commands report; false for an unknown id. */
    boolean runningCommandsAdvertised(TenantId tenant, AgentId id);

    /**
     * Resolves which agent owns a presented public key, before any tenant context exists.
     *
     * <p>This is the one read that is deliberately not tenant scoped, and it is allowed for the same
     * reason a login lookup by username is: possession of the key is what establishes identity, and
     * identity has to be resolved before a scope can be chosen. Every other read in this interface
     * still requires a {@link TenantId}. The unique index on {@code agent.public_key} is what makes
     * the answer unambiguous.
     */
    Optional<AgentRecord> findByPublicKey(String publicKeyHex);
}

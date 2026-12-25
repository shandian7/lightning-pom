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
package com.lightningpom.platform.infra.standalone.abort;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.CommandAbortStore;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The standalone delivery's inbox: a map, because there is one instance and the instruction it files is for
 * itself. It exists so both deliveries answer the same questions the same way, which is what the conformance
 * suite is for — not because a single process needs a durable note to itself.
 *
 * <p>Bounded by the collector rather than by a row cap: a pending instruction is short-lived by design and a
 * terminal one is kept for the same window before it goes, which is the rule the cluster adapter applies too.
 * Keeping the terminal row is what lets a reader tell a delivered stop from an expired one; deleting it on
 * delivery made those the same absence.
 */
public final class InMemoryCommandAbortStore implements CommandAbortStore {

    private final Map<String, Instruction> rows = new ConcurrentHashMap<>();

    @Override
    public boolean request(TenantId tenant, AgentId agent, String commandId, String reason, Instant at) {
        return request(tenant, agent, commandId, reason, at, null, null, 1, null, false);
    }

    @Override
    public boolean request(
            TenantId tenant,
            AgentId agent,
            String commandId,
            String reason,
            Instant at,
            String runId,
            String stageRunId,
            int attempt,
            String ackToken,
            boolean ackRequired) {
        Instruction filed = new Instruction(
                tenant,
                agent,
                commandId,
                CommandAbortStore.clipToRow(reason),
                at,
                InstructionState.PENDING,
                at,
                runId,
                stageRunId,
                attempt,
                ackToken,
                ackRequired);
        // One id names one row for the whole deployment. putIfAbsent decides ownership without a read before
        // it, and the replacement is conditional on the row still being the one this caller saw — the same
        // question the database's UPDATE ... WHERE command_id AND tenant_id asks. An unconditional put would
        // let a caller whose row was cleared and re-filed by another tenant take that tenant's id.
        Instruction existing = rows.putIfAbsent(commandId, filed);
        if (existing == null) {
            return true;
        }
        if (!existing.tenant().equals(tenant)) {
            return false;
        }
        return rows.replace(commandId, existing, filed);
    }

    @Override
    public Optional<Instruction> find(TenantId tenant, String commandId) {
        return Optional.ofNullable(rows.get(commandId))
                .filter(row -> row.tenant().equals(tenant));
    }

    @Override
    public boolean markDelivered(TenantId tenant, String commandId, Instant at) {
        AtomicBoolean consumed = new AtomicBoolean();
        // One compute, so the state test and the write cannot be split by a concurrent filing: the same
        // reason the transfer ledger's finished is a compute rather than a read-then-put.
        rows.computeIfPresent(commandId, (_, row) -> {
            if (!row.tenant().equals(tenant) || row.state() != InstructionState.PENDING) {
                return row;
            }
            consumed.set(true);
            return withState(row, InstructionState.DELIVERED, at);
        });
        return consumed.get();
    }

    @Override
    public int collect(Instant now, Duration keep) {
        Instant cutoff = now.minus(keep);
        AtomicInteger expired = new AtomicInteger();
        for (String key : rows.keySet()) {
            rows.computeIfPresent(key, (_, row) -> {
                if (row.state() == InstructionState.PENDING) {
                    if (!row.requestedAt().isBefore(cutoff)) {
                        return row;
                    }
                    expired.incrementAndGet();
                    return withState(row, InstructionState.EXPIRED, now);
                }
                // A terminal row is evidence for one window, then it is garbage like any other row.
                return row.stateAt().isBefore(cutoff) ? null : row;
            });
        }
        return expired.get();
    }

    private static Instruction withState(Instruction row, InstructionState state, Instant at) {
        return new Instruction(
                row.tenant(),
                row.agent(),
                row.commandId(),
                row.reason(),
                row.requestedAt(),
                state,
                at,
                row.runId(),
                row.stageRunId(),
                row.attempt(),
                row.ackToken(),
                row.ackRequired());
    }
}

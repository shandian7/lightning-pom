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
package com.lightningpom.observability.controlplane.session;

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
 * A map-shaped inbox for tests in this module, because the real in-memory adapter lives in
 * {@code next-infra-standalone}, a module this build does not put on the control plane's classpath.
 *
 * <p>It is deliberately the same rules the shared conformance suite pins, minus the suite itself: those claims
 * are proven against both production adapters, and a test double here that drifted from them would make the
 * cases below prove nothing about the shipped code.
 */
final class InMemoryAbortStore implements CommandAbortStore {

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
        Instruction existing = rows.get(commandId);
        if (existing != null && !existing.tenant().equals(tenant)) {
            return false;
        }
        rows.put(
                commandId,
                new Instruction(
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
                        ackRequired));
        return true;
    }

    @Override
    public Optional<Instruction> find(TenantId tenant, String commandId) {
        return Optional.ofNullable(rows.get(commandId))
                .filter(row -> row.tenant().equals(tenant));
    }

    @Override
    public boolean markDelivered(TenantId tenant, String commandId, Instant at) {
        AtomicBoolean consumed = new AtomicBoolean();
        rows.computeIfPresent(commandId, (ignored, row) -> {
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
            rows.computeIfPresent(key, (ignored, row) -> {
                if (row.state() == InstructionState.PENDING) {
                    if (!row.requestedAt().isBefore(cutoff)) {
                        return row;
                    }
                    expired.incrementAndGet();
                    return withState(row, InstructionState.EXPIRED, now);
                }
                return row.stateAt().isBefore(cutoff) ? null : row;
            });
        }
        return expired.get();
    }

    int rows() {
        return rows.size();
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

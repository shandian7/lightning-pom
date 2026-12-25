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
package com.lightningpom.contract;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.TransferLedger;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The ledger a contract test shows its driver, standing in for the row another instance wrote.
 *
 * <p>Contract tests move bytes across a real socket; the shared table itself is proved by
 * {@code TransferLedgerTck} and the JDBC suite. What only a real session can show is what the driver does with
 * an instruction it did not write: it is the one party holding the socket, so a decision recorded elsewhere
 * reaches the customer's machine through this thread or not at all.
 *
 * <p>Constructed with an instruction, {@link #cancelRequested} answers with it on every read — which is exactly
 * what a sibling instance's write looks like to a driver that has not closed its row yet.
 */
public final class StandingInLedger implements TransferLedger {

    private final Map<String, Transfer> rows = new ConcurrentHashMap<>();
    private final Map<String, String> instructions = new ConcurrentHashMap<>();
    private final List<Long> reports = new CopyOnWriteArrayList<>();

    /**
     * What the driver reported, in order. A test that wants to know whether bytes were said to move while the
     * transfer ran asks this, because the row itself only carries the last number.
     */
    List<Long> progressReports() {
        return List.copyOf(reports);
    }

    private final String preset;

    public StandingInLedger() {
        this(null);
    }

    public StandingInLedger(String instructionLeftByAnotherInstance) {
        this.preset = instructionLeftByAnotherInstance;
    }

    @Override
    public void opened(Transfer transfer) {
        rows.put(transfer.transferId(), transfer);
    }

    @Override
    public boolean finished(
            TenantId tenant,
            String transferId,
            State state,
            long bytesTransferred,
            Verified verified,
            String detail,
            Instant at) {
        Transfer row = rows.get(transferId);
        if (row == null || !row.tenant().equals(tenant)) {
            return false;
        }
        rows.put(
                transferId,
                new Transfer(
                        row.transferId(),
                        row.tenant(),
                        row.agent(),
                        row.direction(),
                        row.pathDigest(),
                        row.sizeBytes(),
                        row.sha256(),
                        state,
                        bytesTransferred,
                        detail,
                        row.openedAt(),
                        at,
                        row.progressAt()));
        return true;
    }

    /**
     * Kept as honest as the adapters it stands in for: the bytes and the progress stamp move together, and a
     * row that is no longer in flight answers nothing. A contract test that wants to know whether the driver
     * reported reads that back rather than trusting a call log.
     */
    @Override
    public boolean progress(TenantId tenant, String transferId, long bytesTransferred, Instant at) {
        Transfer row = rows.get(transferId);
        if (row == null || !row.tenant().equals(tenant) || row.state() != State.IN_FLIGHT) {
            return false;
        }
        rows.put(
                transferId,
                new Transfer(
                        row.transferId(),
                        row.tenant(),
                        row.agent(),
                        row.direction(),
                        row.pathDigest(),
                        row.sizeBytes(),
                        row.sha256(),
                        row.state(),
                        bytesTransferred,
                        row.detail(),
                        row.openedAt(),
                        at,
                        at));
        reports.add(bytesTransferred);
        return true;
    }

    @Override
    public Optional<Transfer> find(TenantId tenant, String transferId) {
        Transfer row = rows.get(transferId);
        return row != null && row.tenant().equals(tenant) ? Optional.of(row) : Optional.empty();
    }

    @Override
    public Optional<Transfer> findById(String transferId) {
        return Optional.ofNullable(rows.get(transferId));
    }

    @Override
    public boolean requestCancel(TenantId tenant, String transferId, String reason, Instant at) {
        instructions.put(transferId, reason);
        return true;
    }

    @Override
    public Optional<String> cancelRequested(TenantId tenant, String transferId) {
        if (preset != null) {
            return Optional.of(preset);
        }
        return Optional.ofNullable(instructions.get(transferId));
    }

    @Override
    public List<Transfer> recent(TenantId tenant, AgentId agent, int limit) {
        return List.of();
    }

    @Override
    public int collect(Instant now, Duration keep) {
        return 0;
    }
}

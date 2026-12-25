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
package com.lightningpom.core.transfer;

import static com.lightningpom.core.port.TransferLedger.State;
import static com.lightningpom.core.port.TransferLedger.Transfer;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.protocol.FileDirection;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The heartbeat's reconcile: an agent that says it published a push closes a row its dead driver left
 * {@code IN_FLIGHT} ({@code the public API contract}). The two shapes — bytes stopped halfway
 * and file delivered but the platform was never told — stop looking alike, because only the delivered one is
 * reported and only a delivered one can be closed.
 *
 * <p>The ledger fake keeps the production guard in {@code finished} — a terminal row is answered "no row
 * updated" rather than rewritten — because that is what makes the reconcile idempotent: a beat that repeats
 * a completion must not record a second event.
 */
class TransferReconcilerTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId AGENT = AgentId.random();
    private static final AgentId OTHER = AgentId.random();
    private static final Instant AT = Instant.parse("2026-11-10T09:00:00Z");
    private static final String SHA = "a".repeat(64);
    private static final String DELIVERED = "t-delivered";
    private static final String HALFWAY = "t-halfway";

    private final Ledger ledger = new Ledger();
    private final Audit audit = new Audit();
    private final TransferReconciler reconciler =
            new TransferReconciler(ledger, audit, NoTransactionUnitOfWork.INSTANCE);

    @Test
    void aPublishedTransferWhoseRowIsStillInFlightIsClosedWithAReconcileEvent() {
        ledger.opened(row(DELIVERED, AGENT, 4096L));

        int closed = reconciler.reconcile(TENANT, AGENT, List.of(DELIVERED), AT);

        assertEquals(1, closed);
        Transfer row = ledger.find(TENANT, DELIVERED).orElseThrow();
        assertEquals(State.COMPLETED, row.state(), "the delivered file stops being counted as in flight");
        assertEquals(4096L, row.bytesTransferred(), "the whole file arrived, even if the last progress report did not");
        assertEquals(1, audit.events.size(), "the chain records that the machine confirmed the file, once");
        AuditEvent event = audit.events.getFirst();
        assertEquals(TransferReconciler.ACTION, event.action());
        assertEquals("agent:" + AGENT, event.actor(), "no operator was present; the confirming machine is the actor");
        assertEquals(AuditTargets.FILE + DELIVERED, event.target());
        assertTrue(event.detail().contains("outcome=reconciled"), event.detail());
    }

    @Test
    void aRowThatIsAlreadyTerminalIsLeftAlone() {
        ledger.opened(row(DELIVERED, AGENT, 4096L));
        ledger.finished(TENANT, DELIVERED, State.COMPLETED, 4096L, new TransferLedger.Verified(4096L, SHA), "", AT);

        int closed = reconciler.reconcile(TENANT, AGENT, List.of(DELIVERED), AT);

        assertEquals(0, closed, "a beat that repeats a completion does not close anything twice");
        assertEquals(List.of(), audit.events, "and it records no second reconcile event");
    }

    @Test
    void aRowOwnedByAnotherAgentIsNotTouched() {
        ledger.opened(row(DELIVERED, OTHER, 4096L));

        int closed = reconciler.reconcile(TENANT, AGENT, List.of(DELIVERED), AT);

        assertEquals(0, closed, "one machine's report cannot close another machine's transfer");
        assertEquals(
                State.IN_FLIGHT, ledger.find(TENANT, DELIVERED).orElseThrow().state());
        assertEquals(List.of(), audit.events);
    }

    @Test
    void anUnknownTransferIdIsSkipped() {
        int closed = reconciler.reconcile(TENANT, AGENT, List.of("never-opened"), AT);

        assertEquals(0, closed);
        assertEquals(List.of(), audit.events);
    }

    @Test
    void aHalfFinishedTransferWithNoReportIsNeverClosed() {
        // The halfway orphan: a row was opened and the driver died, so the agent never published and never
        // reports it. Reconcile sees an empty (or unrelated) report and leaves the row stalled.
        ledger.opened(row(HALFWAY, AGENT, 4096L));

        int closed = reconciler.reconcile(TENANT, AGENT, List.of(), AT);

        assertEquals(0, closed);
        assertEquals(
                State.IN_FLIGHT,
                ledger.find(TENANT, HALFWAY).orElseThrow().state(),
                "the halfway orphan is exactly the one that must stay unattributed");
    }

    private static Transfer row(String transferId, AgentId agent, long size) {
        return Transfer.beginning(
                transferId, TENANT, agent, FileDirection.PUSH, "apps", "deploy/app.jar", size, SHA, AT);
    }

    /** Keeps the production guard: only an in-flight row is closed, so reconcile is idempotent. */
    private static final class Ledger implements TransferLedger {

        private final Map<String, Transfer> rows = new HashMap<>();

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
            if (row == null || !row.tenant().equals(tenant) || row.state() != State.IN_FLIGHT) {
                return false;
            }
            rows.put(
                    transferId,
                    new Transfer(
                            transferId,
                            tenant,
                            row.agent(),
                            row.direction(),
                            row.pathDigest(),
                            row.sizeBytes(),
                            verified == null ? row.sha256() : verified.sha256(),
                            state,
                            bytesTransferred,
                            detail,
                            row.openedAt(),
                            at,
                            row.progressAt()));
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
        public boolean progress(TenantId tenant, String transferId, long bytesTransferred, Instant at) {
            throw new UnsupportedOperationException("this file is not about a living driver");
        }

        @Override
        public boolean requestCancel(TenantId tenant, String transferId, String reason, Instant at) {
            throw new UnsupportedOperationException("this file is not about cancelling");
        }

        @Override
        public Optional<String> cancelRequested(TenantId tenant, String transferId) {
            return Optional.empty();
        }

        @Override
        public List<Transfer> recent(TenantId tenant, AgentId agent, int limit) {
            List<Transfer> mine = new ArrayList<>(rows.values());
            return mine.size() <= limit ? mine : mine.subList(0, limit);
        }

        @Override
        public int collect(Instant now, Duration keep) {
            throw new UnsupportedOperationException("this file is not about ageing rows out");
        }
    }

    private static final class Audit implements AuditRecorder {

        private final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            events.add(event);
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            throw new UnsupportedOperationException("this file is not about reading the chain");
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            throw new UnsupportedOperationException("this file is not about reading the chain");
        }
    }
}

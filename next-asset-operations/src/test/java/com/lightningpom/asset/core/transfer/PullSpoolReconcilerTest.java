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
package com.lightningpom.asset.core.transfer;

import static com.lightningpom.core.port.TransferLedger.State;
import static com.lightningpom.core.port.TransferLedger.Transfer;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.usecase.RecordingAudit;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.protocol.FileDirection;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * What a pull entry does with the two things a dead driver leaves in the spool: the published file it
 * never closed, and the half-received attempt whose own deadline has passed.
 */
class PullSpoolReconcilerTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId AGENT = AgentId.random();
    private static final Instant NOW = Instant.parse("2026-11-10T12:00:00Z");
    private static final String SHA = "b".repeat(64);

    private final Ledger ledger = new Ledger();
    private final RecordingAudit audit = new RecordingAudit();

    private PullSpoolReconciler reconciler() {
        return new PullSpoolReconciler(ledger, audit, NoTransactionUnitOfWork.INSTANCE);
    }

    @Test
    void aPublishedFileClosesTheRowWithTheNumbersTheSpoolMeasured() {
        ledger.open("t-1", 0L);
        SpoolLeftovers leftovers =
                new SpoolLeftovers(List.of(new SpoolLeftovers.Delivered("t-1", 4_096, SHA)), List.of());

        assertEquals(1, reconciler().reconcile(leftovers, NOW));

        Transfer row = ledger.rows.get("t-1");
        assertEquals(State.COMPLETED, row.state());
        assertEquals(4_096, row.sizeBytes(), "the size the receiver measured, not the zero a pull opens with");
        assertEquals(SHA, row.sha256());
        assertEquals(1, audit.events.size());
        AuditEvent event = audit.events.getFirst();
        assertEquals(PullSpoolReconciler.ACTION, event.action());
        assertEquals("spool", event.actor());
        assertTrue(event.detail().contains("outcome=reconciled"), event.detail());
        assertEquals(TENANT, event.tenant(), "the write lands in the chain the row belongs to");
    }

    @Test
    void anExpiredHalfFileClosesFailedAndInventsNoSize() {
        ledger.open("t-2", 1_024L);

        assertEquals(1, reconciler().reconcile(new SpoolLeftovers(List.of(), List.of("t-2")), NOW));

        Transfer row = ledger.rows.get("t-2");
        assertEquals(State.FAILED, row.state());
        assertEquals(0, row.sizeBytes(), "nothing was ever whole, so no size is invented");
        assertEquals(1, audit.events.size());
        assertTrue(
                audit.events.getFirst().detail().contains("never finished"),
                audit.events.getFirst().detail());
    }

    @Test
    void anExpiredHalfFileKeepsTheBytesTheDriverHadReported() {
        ledger.open("t-2b", 1_024L);

        assertEquals(1, reconciler().reconcile(new SpoolLeftovers(List.of(), List.of("t-2b")), NOW));

        assertEquals(
                1_024, ledger.rows.get("t-2b").bytesTransferred(), "the bytes the driver reported are not thrown away");
    }

    @Test
    void aRowThatAlreadyEndedIsNotClosedAgain() {
        ledger.open("t-3", 0L);
        ledger.rows.put("t-3", withState(ledger.rows.get("t-3"), State.COMPLETED));

        assertEquals(
                0,
                reconciler()
                        .reconcile(
                                new SpoolLeftovers(
                                        List.of(new SpoolLeftovers.Delivered("t-3", 4_096, SHA)), List.of("t-3")),
                                NOW));
        assertEquals(State.COMPLETED, ledger.rows.get("t-3").state());
        assertTrue(audit.events.isEmpty(), "a second terminal is not a second event");
    }

    @Test
    void anIdNobodyRegisteredIsSkipped() {
        assertEquals(
                0,
                reconciler()
                        .reconcile(
                                new SpoolLeftovers(
                                        List.of(new SpoolLeftovers.Delivered("never-seen", 4_096, SHA)),
                                        List.of("never-seen")),
                                NOW));
        assertTrue(audit.events.isEmpty());
    }

    /**
     * The race the ledger's own guard exists for: the driver finished between this reconciler's read and its
     * write, so the close is refused. Nothing may be overwritten, and no second terminal event may appear.
     */
    /**
     * A close that fails is confined to its own leftover. The failed one stays in flight for the next pull,
     * the rest are still closed, and the pull that asked is not answered with an error because a piece of
     * its housekeeping could not be written.
     */
    @Test
    void aLeftoverThatCannotBeClosedDoesNotStopTheOthers() {
        ledger.open("t-bad", 0L);
        ledger.open("t-good", 0L);
        AtomicInteger attempts = new AtomicInteger();
        UnitOfWork flaky = new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                if (attempts.getAndIncrement() == 0) {
                    throw new IllegalStateException("the chain refused this append");
                }
                return work.get();
            }
        };
        PullSpoolReconciler reconciler = new PullSpoolReconciler(ledger, audit, flaky);

        int closed = reconciler.reconcile(
                new SpoolLeftovers(
                        List.of(
                                new SpoolLeftovers.Delivered("t-bad", 4_096, SHA),
                                new SpoolLeftovers.Delivered("t-good", 4_096, SHA)),
                        List.of()),
                NOW);

        assertEquals(1, closed);
        assertEquals(
                State.IN_FLIGHT, ledger.rows.get("t-bad").state(), "the failed close left the row for the next pull");
        assertEquals(
                State.COMPLETED, ledger.rows.get("t-good").state(), "the leftover behind the failure was still closed");
        assertEquals(1, audit.events.size());
    }

    @Test
    void aDriverThatWinsTheRaceIsNotOverwrittenAndLeavesNoSecondEvent() {
        ledger.open("t-4", 0L);
        ledger.refuseCloses = true;

        assertEquals(
                0,
                reconciler()
                        .reconcile(
                                new SpoolLeftovers(List.of(new SpoolLeftovers.Delivered("t-4", 4_096, SHA)), List.of()),
                                NOW));
        assertEquals(State.IN_FLIGHT, ledger.rows.get("t-4").state());
        assertTrue(audit.events.isEmpty());
    }

    private static Transfer withState(Transfer row, State state) {
        return new Transfer(
                row.transferId(),
                row.tenant(),
                row.agent(),
                row.direction(),
                row.pathDigest(),
                row.sizeBytes(),
                row.sha256(),
                state,
                row.bytesTransferred(),
                row.detail(),
                row.openedAt(),
                row.updatedAt(),
                row.progressAt());
    }

    private static final class Ledger implements TransferLedger {

        final Map<String, Transfer> rows = new LinkedHashMap<>();
        boolean refuseCloses;

        void open(String id, long bytes) {
            Transfer row =
                    Transfer.beginning(id, TENANT, AGENT, FileDirection.PULL, "apps", "logs/app.log", 0L, "", NOW);
            rows.put(
                    id,
                    new Transfer(
                            row.transferId(),
                            row.tenant(),
                            row.agent(),
                            row.direction(),
                            row.pathDigest(),
                            row.sizeBytes(),
                            row.sha256(),
                            row.state(),
                            bytes,
                            row.detail(),
                            row.openedAt(),
                            row.updatedAt(),
                            row.progressAt()));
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
            if (row == null || !row.tenant().equals(tenant) || row.state() != State.IN_FLIGHT) {
                return false;
            }
            if (refuseCloses) {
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
                            verified == null ? row.sizeBytes() : verified.sizeBytes(),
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
        public boolean requestCancel(TenantId tenant, String transferId, String reason, Instant at) {
            throw new UnsupportedOperationException("the reconciler does not cancel");
        }

        @Override
        public Optional<String> cancelRequested(TenantId tenant, String transferId) {
            throw new UnsupportedOperationException("the reconciler does not read instructions");
        }

        @Override
        public List<Transfer> recent(TenantId tenant, AgentId agent, int limit) {
            throw new UnsupportedOperationException("the reconciler does not list");
        }

        @Override
        public boolean progress(TenantId tenant, String transferId, long bytesTransferred, Instant at) {
            throw new UnsupportedOperationException("the reconciler does not report progress");
        }

        @Override
        public int collect(Instant now, Duration keep) {
            throw new UnsupportedOperationException("collection belongs to the use case");
        }
    }
}

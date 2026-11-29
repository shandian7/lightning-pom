package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.TransferLedger.State;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.protocol.ErrorCode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The exact bytes push and pull put in the chain's {@code detail} column, and the small vocabulary the two
 * directions share for a failed attempt.
 *
 * <p>These strings are not presentation: the conformance suites filter the trail on them, the handoff quotes them,
 * and two copies of the same twenty lines are exactly how one of them starts saying {@code cancel=} where the other
 * says {@code code=}. So the assertions below are literal, including the space between the structural prefix and the
 * outcome fragment.
 */
class TransferRecorderTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final String TRANSFER_ID = "0b9a0d3f-1c2e-4a5b-8d7c-6e5f4a3b2c1d";
    private static final Instant NOW = Instant.parse("2026-11-13T09:00:00Z");

    @Test
    void oneEventCarriesThePrefixTheOutcomeAndTheFileTarget() {
        RecordingAudit audit = new RecordingAudit();
        TransferRecorder recorder = new TransferRecorder(audit, new DirectUnitOfWork());

        recorder.record(
                TENANT,
                caller(),
                PushFileUseCase.START_ACTION,
                TRANSFER_ID,
                "root=apps path=deploy/app.jar replace=false",
                "outcome=started sizeBytes=4096 sha256=" + "b".repeat(64),
                NOW,
                () -> assertEquals(1, audit.appended.size(), "the event is appended before the bookkeeping runs"));

        assertEquals(1, audit.appended.size());
        AuditEvent event = audit.appended.getFirst();
        assertEquals(TENANT, event.tenant());
        assertEquals("alice", event.actor());
        assertEquals(PushFileUseCase.START_ACTION, event.action());
        assertEquals("file/" + TRANSFER_ID, event.target());
        assertEquals(NOW, event.occurredAt());
        assertEquals(
                "root=apps path=deploy/app.jar replace=false outcome=started sizeBytes=4096 sha256=" + "b".repeat(64),
                event.detail(),
                "the detail is the prefix, one space, then the outcome - byte for byte what the two use cases wrote");
    }

    @Test
    void theBookkeepingRunsInTheSameUnitOfWorkAfterTheAppend() {
        RecordingAudit audit = new RecordingAudit();
        List<String> order = new ArrayList<>();
        UnitOfWork unitOfWork = new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                order.add("transaction");
                return work.get();
            }
        };
        TransferRecorder recorder = new TransferRecorder(audit, unitOfWork);

        recorder.record(
                TENANT,
                caller(),
                PushFileUseCase.FINISH_ACTION,
                TRANSFER_ID,
                "root=apps path=a",
                "outcome=ok",
                NOW,
                () -> {
                    order.add("bookkeeping:" + audit.appended.size());
                });

        assertEquals(List.of("transaction", "bookkeeping:1"), order, "the append is inside the same transaction");
    }

    /**
     * The bytes already moved when this bookkeeping runs, so a rolled-back unit of work leaves the
     * transfer's outcome on no record at all - the event and the ledger row were one transaction. The
     * recorder returns normally and the loss is one tick of the gap counter the operations page reads.
     */
    @Test
    void aRolledBackBookkeepingTicksTheGapCounterAndReturns() {
        RecordingAudit audit = new RecordingAudit();
        AuditGapCounter gaps = new AuditGapCounter();
        TransferRecorder recorder = new TransferRecorder(audit, broken(), gaps);

        recorder.record(
                TENANT,
                caller(),
                PushFileUseCase.FINISH_ACTION,
                TRANSFER_ID,
                "root=apps path=a",
                "outcome=ok sizeBytes=4096 sha256=" + "b".repeat(64),
                NOW,
                () -> {});

        assertTrue(audit.appended.isEmpty(), "the transaction rolled the event and the ledger row back");
        assertEquals(1L, gaps.count(), "a gap the chain check reports as zero still has to be countable");
    }

    private static UnitOfWork broken() {
        return new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                throw new IllegalStateException("the database is gone");
            }
        };
    }

    @Test
    void aRefusalCarriesTheProtocolCodeWhenThePlatformHoldsOne() {
        FileTransferRejectedException refused =
                new FileTransferRejectedException(ErrorCode.INVALID_REQUEST, "the path climbs out of the root");

        assertEquals(
                "outcome=failed code=INVALID_REQUEST reason=the path climbs out of the root",
                TransferRecorder.failureFact(refused));
        assertEquals(State.FAILED, TransferRecorder.failedState(refused));
    }

    @Test
    void aDeadLinkIsNamedByItsExceptionTypeBecauseThereIsNoProtocolCode() {
        AgentUnreachableException gone = new AgentUnreachableException("agent went away mid-transfer");

        assertEquals(
                "outcome=failed code=AgentUnreachableException reason=agent went away mid-transfer",
                TransferRecorder.failureFact(gone));
        assertEquals(State.FAILED, TransferRecorder.failedState(gone));
    }

    /**
     * The one code that is not a failure: a transfer stopped by somebody who owns it. The row says CANCELLED so an
     * operator reading the list can tell it from a broken link, and that distinction is the reason the ledger
     * stores a state at all.
     */
    @Test
    void aCancellationIsRecordedAsACancelledRowWhileStillBeingAFailedOutcome() {
        FileTransferRejectedException cancelled =
                new FileTransferRejectedException(ErrorCode.CANCELLED, "the operator stopped it");

        assertEquals(
                "outcome=failed code=CANCELLED reason=the operator stopped it",
                TransferRecorder.failureFact(cancelled));
        assertEquals(State.CANCELLED, TransferRecorder.failedState(cancelled));
    }

    @Test
    void aDetailLongerThanTheColumnIsClippedRatherThanRefused() {
        RecordingAudit audit = new RecordingAudit();
        TransferRecorder recorder = new TransferRecorder(audit, new DirectUnitOfWork());
        FileTransferRejectedException refused =
                new FileTransferRejectedException(ErrorCode.INVALID_REQUEST, "x".repeat(6_000));

        recorder.record(
                TENANT,
                caller(),
                PushFileUseCase.FINISH_ACTION,
                TRANSFER_ID,
                "root=apps path=a replace=false",
                TransferRecorder.failureFact(refused),
                NOW,
                () -> {});

        String detail = audit.appended.getFirst().detail();
        assertTrue(detail.length() <= AuditEvent.MAX_DETAIL_CHARS, "got " + detail.length() + " characters");
        assertTrue(detail.startsWith("root=apps path=a replace=false outcome=failed"), detail.substring(0, 40));
    }

    private Principal caller() {
        return new Principal("alice", TENANT, Set.of(Role.OWNER));
    }

    private static final class RecordingAudit implements AuditRecorder {

        private final List<AuditEvent> appended = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            appended.add(event);
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }

    private static final class DirectUnitOfWork implements UnitOfWork {

        @Override
        public <T> T run(Supplier<T> work) {
            return work.get();
        }
    }
}

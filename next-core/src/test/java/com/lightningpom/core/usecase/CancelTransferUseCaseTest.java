package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.FileTransferControl;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.TransferLedger.State;
import com.lightningpom.core.port.TransferLedger.Transfer;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileDirection;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The ownership check a cancel needs, on the in-memory adapters: what makes it safe to hand an operator a
 * transfer id is that the ledger can say whose it is before anybody is told to stop.
 */
class CancelTransferUseCaseTest {

    private static final Instant T0 = Instant.parse("2026-11-02T09:00:00Z");
    private static final String TRANSFER_ID = "0b9a0d3f-1c2e-4a5b-8d7c-6e5f4a3b2c1d";

    private final TenantId tenant = TenantId.STANDALONE;
    private final AgentId agent = AgentId.random();
    private final RecordingAgents agents = new RecordingAgents();
    private final RecordingLedger ledger = new RecordingLedger();
    private final RecordingControl control = new RecordingControl();
    private final RecordingAudit audit = new RecordingAudit();
    private final CancelTransferUseCase useCase =
            new CancelTransferUseCase(agents, ledger, control, audit, new DirectUnitOfWork());

    @Test
    void anOwnerCancelsItsOwnInFlightTransferAndItIsRecorded() {
        agents.add(agent, "web-01", null);
        ledger.rows.add(row(State.IN_FLIGHT, agent));

        useCase.cancel(owner(), tenant, agent, TRANSFER_ID, "wrong host", T0);

        assertEquals(1, control.cancelled.size());
        assertEquals(TRANSFER_ID, control.cancelled.getFirst());
        assertEquals("wrong host", control.reason);
        assertEquals(1, audit.appended.size());
        assertEquals(CancelTransferUseCase.ACTION, audit.appended.getFirst().action());
        assertEquals("file/" + TRANSFER_ID, audit.appended.getFirst().target());
        assertTrue(
                audit.appended.getFirst().detail().contains("reason=wrong host"),
                audit.appended.getFirst().detail());
        assertTrue(
                audit.appended.getFirst().detail().contains("actor=alice"),
                audit.appended.getFirst().detail());
        // The row carries the instruction too, or a driver on another instance would never learn.
        assertEquals(List.of(TRANSFER_ID + "=wrong host"), ledger.instructions);
    }

    /**
     * The ordinary cluster answer: this instance is not the one holding the socket, so its `cancel` says so.
     * That is not a failure to cancel and must not be reported as one — the decision is on the row, the caller
     * is told it was recorded, and the instance driving the transfer is the one that will read it. Nothing here
     * claims the agent stopped, which is why the endpoint answers 202 and not 200.
     */
    @Test
    void aCancelThatLandedOnTheInstanceWithoutTheSocketIsStillRecorded() {
        agents.add(agent, "web-sibling", null);
        ledger.rows.add(row(State.IN_FLIGHT, agent));
        control.notified = false;

        useCase.cancel(owner(), tenant, agent, TRANSFER_ID, "the deploy is wrong", T0);

        assertEquals(
                List.of(TRANSFER_ID + "=the deploy is wrong"),
                ledger.instructions,
                "the instruction is the part that survives the wrong instance");
        assertEquals(1, audit.appended.size(), "and the decision is attributable to whoever asked");
    }

    /**
     * A blank reason is a real decision, and storing it as an empty string would make it indistinguishable
     * from "nobody asked" — the driver would read the row and carry on.
     */
    @Test
    void aCancelWithoutAReasonIsStillAnInstruction() {
        agents.add(agent, "web-unreasoned", null);
        ledger.rows.add(row(State.IN_FLIGHT, agent));

        useCase.cancel(owner(), tenant, agent, TRANSFER_ID, "", T0);

        assertEquals(List.of(TRANSFER_ID + "=no reason given"), ledger.instructions);
    }

    /**
     * The row may close between the three questions and the write, and a decision that can no longer be acted
     * on is not a decision: the instruction refuses, the caller gets the conflict, and no instruction is left
     * behind on a terminal row. (The audit event that came with it goes back with the transaction — that half
     * is the store's job, proved at the chain level, not this fake's.)
     */
    @Test
    void aTransferThatEndedBeforeTheInstructionCouldBeWrittenIsRefused() {
        agents.add(agent, "web-race", null);
        ledger.rows.add(row(State.IN_FLIGHT, agent));
        ledger.refusesInstructionFor = TRANSFER_ID;

        FileTransferRejectedException failure = assertThrows(
                FileTransferRejectedException.class,
                () -> useCase.cancel(owner(), tenant, agent, TRANSFER_ID, "too late", T0));

        assertEquals(ErrorCode.CONFLICT, failure.code());
        assertTrue(ledger.instructions.isEmpty(), "nothing was asked of anybody");
        assertTrue(control.cancelled.isEmpty(), "and nobody's machine was touched");
    }

    /**
     * An observer watches; it does not stop things. And the denial happens before anything is written
     * anywhere, so a refused cancel leaves no record of an instruction nobody gave.
     */
    @Test
    void anObserverCannotCancelAndNothingHappens() {
        agents.add(agent, "web-02", null);
        ledger.rows.add(row(State.IN_FLIGHT, agent));
        Principal observer = new Principal("viewer", tenant, Set.of(Role.OBSERVER));

        assertThrows(
                AuthorizationException.class, () -> useCase.cancel(observer, tenant, agent, TRANSFER_ID, "no", T0));

        assertTrue(control.cancelled.isEmpty());
        assertTrue(audit.appended.isEmpty());
    }

    @Test
    void aTransferThisTenantDoesNotHaveIsNotFound() {
        assertThrows(
                FileTransferRejectedException.class,
                () -> useCase.cancel(owner(), tenant, agent, TRANSFER_ID, "x", T0));

        assertTrue(control.cancelled.isEmpty());
        assertTrue(audit.appended.isEmpty(), "an id that is not ours is not even worth a record of trying");
    }

    /**
     * The same id held by another tenant must not be distinguishable from one that does not exist: otherwise
     * the endpoint becomes a probe for "did anyone else run a transfer with this id".
     */
    @Test
    void anotherTenantsTransferIsNotYoursEither() {
        TenantId elsewhere = new TenantId(UUID.randomUUID());
        ledger.rows.add(row(State.IN_FLIGHT, agent, elsewhere));

        FileTransferRejectedException failure = assertThrows(
                FileTransferRejectedException.class,
                () -> useCase.cancel(owner(), tenant, agent, TRANSFER_ID, "x", T0));

        assertEquals(ErrorCode.NOT_FOUND, failure.code());
        assertTrue(control.cancelled.isEmpty());
    }

    /**
     * Right tenant, wrong machine. The message is the same shape as "not found" on purpose: confirming which
     * agent owns a transfer is not something this endpoint does for a caller who guessed the id.
     */
    @Test
    void aTransferIsNotCancellableThroughAnAgentThatDoesNotOwnIt() {
        AgentId ownerOfTheRow = AgentId.random();
        agents.add(agent, "web-guest", null);
        agents.add(ownerOfTheRow, "web-real", null);
        ledger.rows.add(row(State.IN_FLIGHT, ownerOfTheRow));

        // Same tenant, same id, the wrong machine in the URL: the row exists, so a plain lookup would let the
        // cancel through. The agent it belongs to is part of the ownership answer.
        FileTransferRejectedException failure = assertThrows(
                FileTransferRejectedException.class,
                () -> useCase.cancel(owner(), tenant, agent, TRANSFER_ID, "x", T0));

        assertEquals(ErrorCode.NOT_FOUND, failure.code());
        assertTrue(control.cancelled.isEmpty(), "the other machine must not be told to stop");
        assertTrue(audit.appended.isEmpty());
    }

    @Test
    void cancellingSomethingThatAlreadyEndedIsAConflictNotASuccess() {
        agents.add(agent, "web-04", null);
        ledger.rows.add(row(State.COMPLETED, agent));

        FileTransferRejectedException failure = assertThrows(
                FileTransferRejectedException.class,
                () -> useCase.cancel(owner(), tenant, agent, TRANSFER_ID, "too late", T0));

        assertEquals(ErrorCode.CONFLICT, failure.code());
        assertTrue(failure.getMessage().contains("COMPLETED"), failure.getMessage());
        assertTrue(control.cancelled.isEmpty());
        assertTrue(audit.appended.isEmpty());
    }

    /**
     * The revoked machine cannot be cancelled through. Its ledger row may still read IN_FLIGHT — revocation
     * cuts the session, and the row is closed by whatever was driving it — so the agent row has to win here
     * rather than the ledger's idea of what is running.
     */
    @Test
    void aRevokedAgentIsUnreachableRatherThanCancellable() {
        agents.add(agent, "web-05", T0);
        ledger.rows.add(row(State.IN_FLIGHT, agent));

        assertThrows(
                AgentUnreachableException.class, () -> useCase.cancel(owner(), tenant, agent, TRANSFER_ID, "x", T0));

        assertTrue(control.cancelled.isEmpty());
        assertTrue(audit.appended.isEmpty(), "the instruction is refused before it is recorded as given");
    }

    private Transfer row(State state, AgentId owner) {
        return row(state, owner, tenant);
    }

    private Transfer row(State state, AgentId owner, TenantId of) {
        return new Transfer(
                TRANSFER_ID, of, owner, FileDirection.PUSH, "digest", 4_096, "ab", state, 0, "", T0, T0, T0);
    }

    private Principal owner() {
        return new Principal("alice", tenant, Set.of(Role.OWNER));
    }

    private static final class RecordingControl implements FileTransferControl {

        final List<String> cancelled = new ArrayList<>();
        String reason;

        /** False stands in for the cluster case: no session here, so nothing could be sent. */
        boolean notified = true;

        @Override
        public boolean cancel(AgentRecord agent, String transferId, String why) {
            cancelled.add(transferId);
            reason = why;
            return notified;
        }
    }

    private static final class RecordingLedger implements TransferLedger {

        final List<Transfer> rows = new ArrayList<>();
        final List<String> instructions = new ArrayList<>();

        /**
         * False for the row named here, so a test can stand in for "another instance already closed it"
         * without owning a second ledger.
         */
        String refusesInstructionFor;

        @Override
        public void opened(Transfer transfer) {
            rows.add(transfer);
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
            return true;
        }

        @Override
        public boolean progress(TenantId tenant, String transferId, long bytesTransferred, Instant at) {
            // The driver reports progress; no use case does. A fake that quietly accepted it would let a
            // future test believe it had moved bytes it never moved.
            throw new UnsupportedOperationException("progress is reported by the thread driving the transfer");
        }

        @Override
        public boolean requestCancel(TenantId tenant, String transferId, String reason, Instant at) {
            if (transferId.equals(refusesInstructionFor)) {
                return false;
            }
            instructions.add(transferId + "=" + reason);
            return true;
        }

        @Override
        public Optional<String> cancelRequested(TenantId tenant, String transferId) {
            return Optional.empty();
        }

        @Override
        public Optional<Transfer> find(TenantId tenant, String transferId) {
            return rows.stream()
                    .filter(r -> r.tenant().equals(tenant) && r.transferId().equals(transferId))
                    .findFirst();
        }

        @Override
        public Optional<Transfer> findById(String transferId) {
            return rows.stream().filter(r -> r.transferId().equals(transferId)).findFirst();
        }

        @Override
        public List<Transfer> recent(TenantId tenant, AgentId agent, int limit) {
            return rows.stream()
                    .filter(r -> r.tenant().equals(tenant) && r.agent().equals(agent))
                    .toList();
        }

        @Override
        public int collect(Instant now, Duration keep) {
            return 0;
        }
    }

    private static final class RecordingAgents implements AgentStore {

        private final List<AgentRecord> rows = new ArrayList<>();

        void add(AgentId id, String name, Instant revokedAt) {
            rows.add(new AgentRecord(id, TenantId.STANDALONE, name, "key", "1.0.0", T0, T0, revokedAt));
        }

        @Override
        public void save(AgentRecord agent) {
            rows.add(agent);
        }

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            return rows.stream().filter(a -> a.id().equals(id)).findFirst();
        }

        @Override
        public Optional<AgentRecord> findByName(TenantId tenant, String name) {
            return rows.stream().filter(a -> a.name().equals(name)).findFirst();
        }

        @Override
        public List<AgentRecord> list(TenantId tenant) {
            return List.copyOf(rows);
        }

        @Override
        public List<AgentRecord> listRunners(TenantId tenant) {
            return List.of();
        }

        @Override
        public void markSeen(TenantId tenant, AgentId id, Instant seenAt) {
            // Not this use case's job.
        }

        @Override
        public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {
            // Not this use case's job.
        }

        @Override
        public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {
            // Not this use case's job.
        }

        @Override
        public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
            return false;
        }

        @Override
        public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
            return Optional.empty();
        }
    }

    private static final class RecordingAudit implements AuditRecorder {

        final List<AuditEvent> appended = new ArrayList<>();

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

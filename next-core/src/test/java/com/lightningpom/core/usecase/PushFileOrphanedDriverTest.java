package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserAccount.Status;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.identity.UserStore.TenantMember;
import com.lightningpom.core.port.FilePushGateway;
import com.lightningpom.core.port.FilePushGateway.FilePush;
import com.lightningpom.core.port.FilePushGateway.Pushed;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.TransferLedger.State;
import com.lightningpom.core.port.TransferLedger.Transfer;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.protocol.OpaqueBytes;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * What the platform is left holding when the driver stops between the two records — and who can see it.
 *
 * <p>{@code PushFileUseCase} writes {@code file.push.start} plus a ledger row, then runs the transfer, then
 * writes the finish. The catch around the transfer is deliberately {@code RuntimeException}: a refusal, a lost
 * session, a cancelled instruction all reach the finish record, and those cases are covered elsewhere. What is
 * left outside the catch is the interesting remainder — anything that stops the thread without an ordinary
 * failure, which is what "the process died halfway" looks like from inside the surviving process. This file
 * pins the two things that remain true afterwards, because the design notes had only ever asserted that they
 * might:
 *
 * <ul>
 *   <li>the chain keeps a start with no finish — the pairing the audit chain has always refused to guarantee
 *       now has a test that says so, rather than a paragraph that hopes so;</li>
 *   <li>the ledger row stays {@code IN_FLIGHT}, and it is {@code ReadOpsSummaryUseCase} that turns that into
 *       something an operator sees. Without the page the orphan exists only in a table nobody queries; with it,
 *       the count says "one transfer is claiming to run and has not moved in an hour".</li>
 * </ul>
 *
 * <p>The gateway here throws a {@link LinkageError} rather than killing a JVM, and that is the honest limit of
 * a unit test: the observable state a crash leaves behind is "the second record was never written", and
 * anything that escapes the catch produces exactly that. It is not a simulation of every way to die — a real
 * crash also loses the in-memory ledger of a standalone box, which this file says nothing about.
 */
class PushFileOrphanedDriverTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant AT = Instant.parse("2026-11-04T09:00:00Z");
    private static final OpaqueBytes SHA = OpaqueBytes.of(new byte[32]);

    /** The id rule is a hex-and-dash one, because the transfer id is a file name on the agent's disk. */
    private static final String ORPHAN_1 = UUID.randomUUID().toString();

    private static final String ORPHAN_2 = UUID.randomUUID().toString();
    private static final String ORPHAN_3 = UUID.randomUUID().toString();
    private static final Duration FIFTEEN = Duration.ofMinutes(15);
    /** The window the wiring hands the use case — the same one a transfer's own partial is given. */
    private static final Duration KEEP = Duration.ofHours(4);

    private final Principal caller = new Principal("operator", TENANT, Set.of(Role.OWNER));
    private final AgentId id = AgentId.random();

    @Test
    void aDriverStoppedBetweenTheRecordsLeavesAStartWithNoFinishAndARowStillClaimingToRun() {
        Ledger ledger = new Ledger();
        Audit audit = new Audit();

        assertThrows(LinkageError.class, () -> pushWith(audit, ledger).push(caller, TENANT, id, request(ORPHAN_1), AT));

        assertEquals(
                List.of(PushFileUseCase.START_ACTION),
                audit.actions(),
                "the chain is left with the opening and nothing after it — the pairing it never promised");
        assertTrue(
                audit.events.getFirst().detail().contains("outcome=started"),
                "and the start says what it promised: "
                        + audit.events.getFirst().detail());

        Transfer row = ledger.find(TENANT, ORPHAN_1).orElseThrow();
        assertEquals(State.IN_FLIGHT, row.state(), "nobody reached the ledger to say it ended");
        assertEquals(0, row.bytesTransferred());
        assertEquals(AT, row.updatedAt(), "the row's own timestamp is the only evidence of when it last moved");
    }

    @Test
    void theOrphanIsInFlightFromTheFirstMomentButOnlyBecomesStalledOnceItStopsMoving() {
        Ledger ledger = new Ledger();
        Audit audit = new Audit();

        assertThrows(LinkageError.class, () -> pushWith(audit, ledger).push(caller, TENANT, id, request(ORPHAN_2), AT));

        ReadOpsSummaryUseCase ops = new ReadOpsSummaryUseCase(new Members(), new Agents(id), ledger);
        ReadOpsSummaryUseCase.OpsSummary whileMoving = ops.read(caller, FIFTEEN, AT);
        assertEquals(1, whileMoving.inFlightTransfers(), "the page counts it the moment the row exists");
        assertEquals(
                0,
                whileMoving.stalledInFlightTransfers(),
                "an hour ago it was still moving; calling that stalled would be the page lying");
        assertTrue(whileMoving.complete());

        ReadOpsSummaryUseCase.OpsSummary goneQuiet = ops.read(caller, FIFTEEN, AT.plus(Duration.ofHours(1)));
        assertEquals(1, goneQuiet.inFlightTransfers());
        assertEquals(
                1,
                goneQuiet.stalledInFlightTransfers(),
                "the same row, untouched for an hour against a fifteen-minute threshold, is what the number is"
                        + " for");
    }

    /**
     * The other direction of the same field, and the reason it is a monitoring signal rather than an alarm: the
     * number goes back to zero when somebody finishes the transfer, by cancel or by resume. Written here
     * because the row is the only truth the page has — an orphan that gets a terminal stops being evidence of
     * anything, which is precisely what an operator wants to happen next.
     */
    @Test
    void writingTheTerminalLaterIsWhatClearsTheNumber() {
        Ledger ledger = new Ledger();
        Audit audit = new Audit();
        assertThrows(LinkageError.class, () -> pushWith(audit, ledger).push(caller, TENANT, id, request(ORPHAN_3), AT));

        ReadOpsSummaryUseCase ops = new ReadOpsSummaryUseCase(new Members(), new Agents(id), ledger);
        assertEquals(1, ops.read(caller, FIFTEEN, AT.plus(Duration.ofHours(1))).stalledInFlightTransfers());

        assertTrue(ledger.finished(
                TENANT, ORPHAN_3, State.FAILED, 0, null, "cleaned up by hand", AT.plus(Duration.ofHours(2))));

        ReadOpsSummaryUseCase.OpsSummary after = ops.read(caller, FIFTEEN, AT.plus(Duration.ofHours(3)));
        assertEquals(0, after.inFlightTransfers(), "the row is history now, not a claim");
        assertEquals(0, after.stalledInFlightTransfers());
        assertEquals(
                State.FAILED,
                ledger.rows.get(ORPHAN_3).state(),
                "the row stays as history with a state on it; the page stops counting it and the chain still"
                        + " holds the start that never got its finish");
    }

    /**
     * The other half of the boundary, and the half that was only ever written down: an abandoned row is
     * retired by the next transfer's start — the collector had no caller at all until {@code T10e}, which made
     * every "that row will age out" sentence in {@code V6}, the port's javadoc and this file's own design notes
     * a promise nothing kept. The chain is untouched by it, because the chain is where the start that never got
     * its finish lives forever: the table stops claiming, the record keeps saying.
     */
    @Test
    void theOrphanIsRetiredByTheNextStartAndTheChainStillHoldsWhatItNeverClosed() {
        Audit audit = new Audit();
        Ledger ledger = new Ledger();
        assertThrows(LinkageError.class, () -> pushWith(audit, ledger).push(caller, TENANT, id, request(ORPHAN_1), AT));
        ReadOpsSummaryUseCase ops = new ReadOpsSummaryUseCase(new Members(), new Agents(id), ledger);
        assertEquals(
                1,
                ops.read(caller, FIFTEEN, AT.plus(Duration.ofDays(1))).stalledInFlightTransfers(),
                "a day on, the page is still claiming a transfer nobody is driving");

        // A second transfer begins — and dies the same way. The point is the step before the driver: the
        // start retires the row the first one left.
        assertThrows(
                LinkageError.class,
                () -> pushWith(audit, ledger).push(caller, TENANT, id, request(ORPHAN_2), AT.plus(Duration.ofDays(1))));

        assertFalse(
                ledger.rows.containsKey(ORPHAN_1),
                "the abandoned row was retired by the next start, not by a timer nobody configured");
        assertTrue(ledger.rows.containsKey(ORPHAN_2), "and the new claim stands in its place");
        ReadOpsSummaryUseCase.OpsSummary after = ops.read(caller, FIFTEEN, AT.plus(Duration.ofDays(1)));
        assertEquals(1, after.inFlightTransfers(), "the table never grows past the transfers it is claiming");
        assertEquals(0, after.stalledInFlightTransfers(), "the retired row is not counted as stalled either");

        List<String> actions =
                audit.events.stream().map(event -> event.action()).toList();
        assertEquals(
                List.of(PushFileUseCase.START_ACTION, PushFileUseCase.START_ACTION),
                actions,
                "the chain got no finish for either one, and collection took nothing from it: the record is"
                        + " where a start without an end stays, which is exactly what the page stops claiming");
    }

    private PushFileUseCase pushWith(Audit audit, Ledger ledger) {
        return new PushFileUseCase(new Agents(id), new DeadDriver(), audit, ledger, new DirectUnitOfWork(), KEEP);
    }

    private static FilePush request(String transferId) {
        return new FilePush(
                transferId, Path.of("target", "orphan-source.jar"), "apps", "deploy/orphan.jar", 4096, SHA, false);
    }

    /** The gateway that stops without an ordinary failure — the crash's shape from inside the survivor. */
    private static final class DeadDriver implements FilePushGateway {
        @Override
        public Pushed push(AgentRecord agent, FilePush push) {
            throw new LinkageError("the driver stopped between the two records");
        }
    }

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
            if (row == null || !row.tenant().equals(tenant)) {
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
        public boolean progress(TenantId tenant, String transferId, long bytesTransferred, Instant at) {
            // The driver reports progress; no use case does. A fake that quietly accepted it would let a
            // future test believe it had moved bytes it never moved.
            throw new UnsupportedOperationException("progress is reported by the thread driving the transfer");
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
        public List<Transfer> recent(TenantId tenant, AgentId agent, int limit) {
            List<Transfer> mine = new ArrayList<>(rows.values());
            return mine.size() <= limit ? mine : mine.subList(0, limit);
        }

        @Override
        public boolean requestCancel(TenantId tenant, String transferId, String reason, Instant at) {
            throw new UnsupportedOperationException("not what this file is about");
        }

        @Override
        public Optional<String> cancelRequested(TenantId tenant, String transferId) {
            return Optional.empty();
        }

        /**
         * Kept honest about age rather than a no-op: this file is about what a dead driver leaves behind, and
         * what it leaves behind is only interesting in the light of who eventually takes it away.
         */
        @Override
        public int collect(Instant now, Duration keep) {
            Instant cutoff = now.minus(keep);
            List<String> stale = rows.values().stream()
                    .filter(row -> row.updatedAt().isBefore(cutoff))
                    .map(Transfer::transferId)
                    .toList();
            stale.forEach(rows::remove);
            return stale.size();
        }
    }

    private static final class Audit implements AuditRecorder {

        private final List<AuditEvent> events = new ArrayList<>();

        List<String> actions() {
            return events.stream().map(AuditEvent::action).toList();
        }

        @Override
        public void append(AuditEvent event) {
            events.add(event);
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

    private static final class Agents implements AgentStore {

        private final AgentRecord record;

        Agents(AgentId id) {
            this.record = new AgentRecord(id, TENANT, "web-orphan", "key", "1.0.0", AT, AT, null);
        }

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId agentId) {
            return Optional.ofNullable(record.id().equals(agentId) ? record : null);
        }

        @Override
        public List<AgentRecord> list(TenantId tenant) {
            return List.of(record);
        }

        @Override
        public List<AgentRecord> listRunners(TenantId tenant) {
            return List.of();
        }

        @Override
        public void save(AgentRecord agent) {
            throw new UnsupportedOperationException("not what this file is about");
        }

        @Override
        public Optional<AgentRecord> findByName(TenantId tenant, String name) {
            return Optional.empty();
        }

        @Override
        public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
            return Optional.empty();
        }

        @Override
        public void markSeen(TenantId tenant, AgentId agentId, Instant seenAt) {
            throw new UnsupportedOperationException("not what this file is about");
        }

        @Override
        public void markRevoked(TenantId tenant, AgentId agentId, Instant revokedAt) {
            throw new UnsupportedOperationException("not what this file is about");
        }

        @Override
        public void markRunningCommandsAdvertised(TenantId tenant, AgentId agentId) {
            throw new UnsupportedOperationException("not what this file is about");
        }

        @Override
        public boolean runningCommandsAdvertised(TenantId tenant, AgentId agentId) {
            throw new UnsupportedOperationException("not what this file is about");
        }
    }

    private static final class Members implements UserStore {

        @Override
        public List<TenantMember> membersIn(TenantId tenant) {
            return List.of(new TenantMember(
                    UUID.randomUUID(), "operator", "Operator", Set.of(Role.OWNER), Status.ACTIVE, false, false));
        }

        @Override
        public void save(UserAccount account, TenantId homeTenant, Set<Role> roles, Instant at) {
            throw new UnsupportedOperationException("not what this file is about");
        }

        @Override
        public Optional<UserAccount> findByLogin(String loginName) {
            return Optional.empty();
        }

        @Override
        public Optional<UserAccount> findById(UUID userId) {
            return Optional.empty();
        }

        @Override
        public Set<Role> rolesOf(UUID userId, TenantId tenant) {
            return Set.of();
        }

        @Override
        public void addMembership(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
            throw new UnsupportedOperationException("not what this file is about");
        }

        @Override
        public int removeRolesUnlessLastOwner(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
            throw new UnsupportedOperationException("not what this file is about");
        }

        @Override
        public List<Membership> membershipsOf(UUID userId) {
            return List.of();
        }

        @Override
        public void updatePassword(UUID userId, String passwordHash, Instant at) {
            throw new UnsupportedOperationException("not what this file is about");
        }

        @Override
        public void updatePasswordRequiringRotation(UUID userId, String passwordHash, Instant at) {
            throw new UnsupportedOperationException("not what this file is about");
        }

        @Override
        public int suspendUnlessLastActiveOwner(UUID userId, Instant at) {
            throw new UnsupportedOperationException("not what this file is about");
        }

        @Override
        public void reinstate(UUID userId, Instant at) {
            throw new UnsupportedOperationException("not what this file is about");
        }

        @Override
        public boolean hasAnyUser() {
            return true;
        }
    }

    private static final class DirectUnitOfWork implements UnitOfWork {

        @Override
        public <T> T run(Supplier<T> work) {
            return work.get();
        }
    }
}

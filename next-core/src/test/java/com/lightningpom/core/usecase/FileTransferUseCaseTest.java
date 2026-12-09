package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import com.lightningpom.core.port.FilePullGateway;
import com.lightningpom.core.port.FilePushGateway;
import com.lightningpom.core.port.FilePushGateway.Pushed;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.TransferLedger.State;
import com.lightningpom.core.port.TransferLedger.Transfer;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.transfer.PullSpoolReconciler;
import com.lightningpom.core.transfer.SpoolLeftoverSource;
import com.lightningpom.core.transfer.SpoolLeftovers;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileDirection;
import com.lightningpom.protocol.OpaqueBytes;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The audit half of a file transfer, against in-memory adapters: what a push and a pull promise the chain is
 * that it says the same thing whether the bytes arrived or did not, and the only way to check that is to make
 * the seam fail on purpose.
 */
class FileTransferUseCaseTest {

    private static final String TRANSFER_ID = "0b9a0d3f-1c2e-4a5b-8d7c-6e5f4a3b2c1d";
    private static final Instant NOW = Instant.parse("2026-11-02T09:00:00Z");

    private final InMemoryAgents agents = new InMemoryAgents();
    private final InMemoryAudit audit = new InMemoryAudit();
    private final RecordingPush pushGateway = new RecordingPush();
    private final RecordingPull pullGateway = new RecordingPull();
    private final TenantId tenant = TenantId.STANDALONE;
    private final AgentId id = AgentId.random();

    private final RecordingLedger ledger = new RecordingLedger();
    /** The window the deployment gives a transfer; the ledger is retired against exactly this. */
    private static final Duration KEEP = Duration.ofHours(4);

    private final PushFileUseCase pushFile =
            new PushFileUseCase(agents, pushGateway, audit, ledger, new DirectUnitOfWork(), KEEP);
    private final PullFileUseCase pullFile = new PullFileUseCase(
            agents,
            pullGateway,
            audit,
            ledger,
            new DirectUnitOfWork(),
            (now, stillInFlight) -> new SpoolLeftovers(List.of(), List.of()),
            new PullSpoolReconciler(ledger, audit, new DirectUnitOfWork()),
            KEEP);

    private FilePushGateway.FilePush pushRequest() {
        return new FilePushGateway.FilePush(
                TRANSFER_ID,
                Path.of("target", "source.txt"),
                "apps",
                "deploy/app.jar",
                4_096,
                OpaqueBytes.fromHex("b".repeat(64)),
                false);
    }

    private FilePullGateway.FilePull pullRequest() {
        return new FilePullGateway.FilePull(
                TRANSFER_ID, "apps", "logs/app.log", Path.of("target", "spool", TRANSFER_ID));
    }

    @Test
    void aPushWritesOneEventBeforeTheBytesMoveAndOneAfter() {
        agents.agents.add(record("web-01", null));

        pushFile.push(owner(), tenant, id, pushRequest(), NOW);

        assertEquals(
                List.of(PushFileUseCase.START_ACTION, PushFileUseCase.FINISH_ACTION),
                audit.appended.stream().map(AuditEvent::action).toList());
        assertTrue(
                audit.appended.stream().allMatch(e -> e.target().equals("file/" + TRANSFER_ID)),
                "both events must be findable by the transfer id alone");
        assertEquals("alice", audit.appended.getFirst().actor());

        String start = audit.appended.getFirst().detail();
        assertTrue(start.contains("root=apps") && start.contains("path=deploy/app.jar"), start);

        String finish = audit.appended.get(1).detail();
        assertTrue(finish.contains("outcome=ok"), finish);
        assertTrue(finish.contains("sizeBytes=4096") && finish.contains("sha256="), finish);
    }

    @Test
    void aPullWritesTheSamePairAndKeepsTheNumbersTheAgentDeclared() {
        agents.agents.add(record("web-02", null));

        pullFile.pull(owner(), tenant, id, pullRequest(), NOW);

        assertEquals(
                List.of(PullFileUseCase.START_ACTION, PullFileUseCase.FINISH_ACTION),
                audit.appended.stream().map(AuditEvent::action).toList());
        String finish = audit.appended.get(1).detail();
        assertTrue(finish.contains("sizeBytes=8192"), finish);
        assertTrue(finish.contains("sha256=" + OpaqueBytes.of(new byte[32]).toHex()), finish);

        assertEquals(
                0L,
                ledger.opened.getFirst().sizeBytes(),
                "a pull cannot know the size before the bytes arrive, and its row must not invent one");
        assertEquals("", ledger.opened.getFirst().sha256());
        assertEquals(
                8_192,
                ledger.closures.getFirst().sizeBytes(),
                "and the close is where the numbers the agent declared, verified here, land on that row");
        assertEquals(
                OpaqueBytes.of(new byte[32]).toHex(), ledger.closures.getFirst().sha256());
    }

    /**
     * The literal detail column, byte for byte. The two directions share one recorder now, and a prefix that lost
     * a space or a field would still pass every {@code contains} assertion above while changing what an operator
     * filtering the trail by {@code replace=} or {@code path=} can find.
     */
    @Test
    void thePushDetailIsPinnedByteForByte() {
        agents.agents.add(record("web-detail-push", null));

        pushFile.push(owner(), tenant, id, pushRequest(), NOW);

        String hex = OpaqueBytes.fromHex("b".repeat(64)).toHex();
        assertEquals(
                "root=apps path=deploy/app.jar replace=false outcome=started sizeBytes=4096 sha256=" + hex,
                audit.appended.getFirst().detail());
        assertEquals(
                "root=apps path=deploy/app.jar replace=false outcome=ok sizeBytes=4096 sha256=" + hex,
                audit.appended.get(1).detail());
    }

    @Test
    void aResumedPushPinsTheResumptionInItsStartDetail() {
        agents.agents.add(record("web-detail-resume", null));
        ledger.known = resumableRow(State.FAILED, 4_096, "apps", "deploy/app.jar");

        pushFile.resume(owner(), tenant, id, pushRequest(), NOW);

        String hex = OpaqueBytes.fromHex("b".repeat(64)).toHex();
        assertEquals(
                "root=apps path=deploy/app.jar replace=false outcome=started resumed=" + TRANSFER_ID
                        + " sizeBytes=4096 sha256=" + hex,
                audit.appended.getFirst().detail());
    }

    @Test
    void thePullDetailIsPinnedByteForByte() {
        agents.agents.add(record("web-detail-pull", null));

        pullFile.pull(owner(), tenant, id, pullRequest(), NOW);

        assertEquals(
                "root=apps path=logs/app.log outcome=started sizeBytes=undeclared",
                audit.appended.getFirst().detail(),
                "a pull has no size or digest to declare at the start, and it says so rather than inventing zeroes");
        assertEquals(
                "root=apps path=logs/app.log outcome=ok sizeBytes=8192 sha256="
                        + OpaqueBytes.of(new byte[32]).toHex(),
                audit.appended.get(1).detail());
    }

    @Test
    void aRefusedPushPinsItsFailureDetail() {
        agents.agents.add(record("web-detail-refused", null));
        pushGateway.failure =
                new FileTransferRejectedException(ErrorCode.INVALID_REQUEST, "the path climbs out of the root");

        assertThrows(FileTransferRejectedException.class, () -> pushFile.push(owner(), tenant, id, pushRequest(), NOW));

        assertEquals(
                "root=apps path=deploy/app.jar replace=false outcome=failed code=INVALID_REQUEST"
                        + " reason=the path climbs out of the root",
                audit.appended.get(1).detail());
    }

    /**
     * The point of two events instead of one: a refusal is a fact about the machine, and a trail that only
     * records successes cannot tell "this file was deployed" apart from "someone tried and the agent said no".
     */
    @Test
    void aRefusedPushStillEndsTheTrailWithTheAgentsReason() {
        agents.agents.add(record("web-03", null));
        pushGateway.failure =
                new FileTransferRejectedException(ErrorCode.INVALID_REQUEST, "the path climbs out of the root");

        FileTransferRejectedException failure = assertThrows(
                FileTransferRejectedException.class, () -> pushFile.push(owner(), tenant, id, pushRequest(), NOW));

        assertEquals(2, audit.appended.size(), "the start event is not retracted when the transfer fails");
        String finish = audit.appended.get(1).detail();
        assertEquals(PushFileUseCase.FINISH_ACTION, audit.appended.get(1).action());
        assertTrue(finish.contains("outcome=failed"), finish);
        assertTrue(finish.contains("code=INVALID_REQUEST"), finish);
        assertTrue(finish.contains(failure.getMessage()), finish);
    }

    @Test
    void aLinkThatDiedHalfwayIsRecordedAsAFailureAndNotAsASuccess() {
        agents.agents.add(record("web-04", null));
        pushGateway.failure = new AgentUnreachableException("agent went away mid-transfer");

        assertThrows(AgentUnreachableException.class, () -> pushFile.push(owner(), tenant, id, pushRequest(), NOW));

        assertEquals(2, audit.appended.size());
        assertTrue(
                audit.appended.get(1).detail().contains("outcome=failed"),
                audit.appended.get(1).detail());
    }

    @Test
    void aPullThatIsRefusedEndsItsTrailToo() {
        agents.agents.add(record("web-05", null));
        pullGateway.failure =
                new FileTransferRejectedException(ErrorCode.NOT_SUPPORTED, "this agent has no file roots");

        assertThrows(FileTransferRejectedException.class, () -> pullFile.pull(owner(), tenant, id, pullRequest(), NOW));

        assertEquals(
                List.of(PullFileUseCase.START_ACTION, PullFileUseCase.FINISH_ACTION),
                audit.appended.stream().map(AuditEvent::action).toList());
        assertTrue(
                audit.appended.get(1).detail().contains("code=NOT_SUPPORTED"),
                audit.appended.get(1).detail());
    }

    /**
     * Denial before anything is written: an unauthorized call leaves no success record behind, and the seam is
     * never touched. This is what makes the chain usable as evidence rather than as a log.
     */
    @Test
    void anObserverCantMoveAFileEitherWayAndNothingIsRecorded() {
        agents.agents.add(record("web-06", null));
        Principal observer = new Principal("viewer", tenant, Set.of(Role.OBSERVER));

        assertThrows(AuthorizationException.class, () -> pushFile.push(observer, tenant, id, pushRequest(), NOW));
        assertThrows(AuthorizationException.class, () -> pullFile.pull(observer, tenant, id, pullRequest(), NOW));

        assertTrue(audit.appended.isEmpty());
        assertEquals(0, pushGateway.calls);
        assertEquals(0, pullGateway.calls);
    }

    @Test
    void anUnknownOrRevokedAgentIsRefusedBeforeTheStartEvent() {
        assertThrows(AgentUnreachableException.class, () -> pushFile.push(owner(), tenant, id, pushRequest(), NOW));

        agents.agents.add(record("web-07", NOW));
        assertThrows(AgentUnreachableException.class, () -> pullFile.pull(owner(), tenant, id, pullRequest(), NOW));

        assertTrue(audit.appended.isEmpty(), "a transfer that never began has no pair of events");
        assertEquals(0, pushGateway.calls);
    }

    /**
     * The detail column is VARCHAR(2048) and an agent's refusal message is its own text. A reason long enough
     * to overflow the column would fail the audit write, and the failure event would vanish — which is the
     * worst possible outcome for the one row that exists to record failures.
     */
    @Test
    void aReasonTooLongForTheColumnIsCutRatherThanRejected() {
        agents.agents.add(record("web-08", null));
        pushGateway.failure = new FileTransferRejectedException(ErrorCode.INVALID_REQUEST, "x".repeat(6_000));

        assertThrows(FileTransferRejectedException.class, () -> pushFile.push(owner(), tenant, id, pushRequest(), NOW));

        String finish = audit.appended.get(1).detail();
        assertTrue(finish.length() <= 2_000, "got " + finish.length() + " characters");
        assertTrue(finish.startsWith("root=apps"), finish.substring(0, 40));
    }

    @Test
    void actionNamesAreStableEnoughToGrepFor() {
        assertEquals("file.push.start", PushFileUseCase.START_ACTION);
        assertEquals("file.push.finish", PushFileUseCase.FINISH_ACTION);
        assertEquals("file.pull.start", PullFileUseCase.START_ACTION);
        assertEquals("file.pull.finish", PullFileUseCase.FINISH_ACTION);
    }

    /**
     * A caller-supplied transfer id is only safe behind the ledger's answer to "whose is this" — which is the
     * precondition that kept resume out of production until {@code TransferLedger} existed. These four are that
     * precondition being enforced: not-yours and still-running refuse identically to "no such transfer" for the
     * first, and no bytes move for any of them.
     */
    @Test
    void resumingATransferThisTenantDoesNotHaveIsNotFound() {
        agents.agents.add(record("web-07", null));

        FileTransferRejectedException failure = assertThrows(
                FileTransferRejectedException.class, () -> pushFile.resume(owner(), tenant, id, pushRequest(), NOW));

        assertEquals(ErrorCode.NOT_FOUND, failure.code());
        assertEquals(0, pushGateway.calls, "an id we cannot resolve may not touch anybody's machine");
        assertTrue(audit.appended.isEmpty());
    }

    @Test
    void aTransferStillInFlightIsNotResumableBecauseTwoDriversWouldRaceOnePartial() {
        agents.agents.add(record("web-07", null));
        ledger.known = resumableRow(State.IN_FLIGHT, 4_096, "apps", "deploy/app.jar");

        FileTransferRejectedException failure = assertThrows(
                FileTransferRejectedException.class, () -> pushFile.resume(owner(), tenant, id, pushRequest(), NOW));

        assertEquals(ErrorCode.CONFLICT, failure.code());
        assertEquals(0, pushGateway.calls);
    }

    /** Direction is part of what the id names: a pull row must not be driven as a push by the same id. */
    @Test
    void aPullRowIsNotResumableThroughThePushDoor() {
        agents.agents.add(record("web-07", null));
        ledger.known = new Transfer(
                TRANSFER_ID,
                tenant,
                id,
                FileDirection.PULL,
                TransferLedger.pathDigest("apps", "deploy/app.jar"),
                4_096,
                "b".repeat(64),
                State.FAILED,
                0,
                "",
                NOW,
                NOW,
                NOW);

        FileTransferRejectedException failure = assertThrows(
                FileTransferRejectedException.class, () -> pushFile.resume(owner(), tenant, id, pushRequest(), NOW));

        assertEquals(ErrorCode.CONFLICT, failure.code());
        assertTrue(failure.getMessage().contains("pull"), failure.getMessage());
        assertEquals(0, pushGateway.calls);
    }

    /**
     * The sharp one: a transfer id names one file. If size, digest or target could be changed under an existing
     * id, "resume" would be a way to write an arbitrary path using somebody else's half-received partial as the
     * reason for doing it.
     */
    @Test
    void resumeMeansTheSameBytesToTheSamePathOrItIsRefused() {
        agents.agents.add(record("web-07", null));

        for (Transfer changed : List.of(
                resumableRow(State.FAILED, 8_192, "apps", "deploy/app.jar"),
                resumableRow(State.FAILED, 4_096, "apps", "deploy/elsewhere.jar"))) {
            ledger.known = changed;

            FileTransferRejectedException failure = assertThrows(
                    FileTransferRejectedException.class,
                    () -> pushFile.resume(owner(), tenant, id, pushRequest(), NOW),
                    "must refuse a resume under " + changed.state() + " " + changed.sizeBytes() + " "
                            + changed.pathDigest().substring(0, 6));
            assertEquals(ErrorCode.CONFLICT, failure.code());
        }

        // a different digest under the same size and path is the same refusal, by the same argument
        ledger.known = new Transfer(
                TRANSFER_ID,
                tenant,
                id,
                FileDirection.PUSH,
                TransferLedger.pathDigest("apps", "deploy/app.jar"),
                4_096,
                "c".repeat(64),
                State.FAILED,
                0,
                "",
                NOW,
                NOW,
                NOW);
        FileTransferRejectedException digestChanged = assertThrows(
                FileTransferRejectedException.class, () -> pushFile.resume(owner(), tenant, id, pushRequest(), NOW));
        assertEquals(ErrorCode.CONFLICT, digestChanged.code());
        assertEquals(0, pushGateway.calls);
    }

    /**
     * The happy path, and what it has to leave behind: the row opened a second time (a resume is not a new
     * transfer, so two rows would make "how many are running" a lie) and a chain that says this attempt was a
     * resumption rather than pretending to be the first.
     */
    @Test
    void aResumedPushReOpensTheRowAndSaysItIsAResumeOnTheChain() {
        agents.agents.add(record("web-07", null));
        ledger.known = resumableRow(State.FAILED, 4_096, "apps", "deploy/app.jar");

        Pushed pushed = pushFile.resume(owner(), tenant, id, pushRequest(), NOW);

        assertEquals(TRANSFER_ID, pushed.transferId());
        assertEquals(1, pushGateway.calls);
        assertEquals(2, audit.appended.size(), "start and finish, as for any push");
        assertTrue(
                audit.appended.getFirst().detail().contains("resumed=" + TRANSFER_ID),
                audit.appended.getFirst().detail());
        assertEquals(TRANSFER_ID, ledger.opened.getFirst().transferId());
        assertEquals(State.COMPLETED, ledger.states.getLast());
    }

    private Transfer resumableRow(State state, long sizeBytes, String rootId, String relativePath) {
        return new Transfer(
                TRANSFER_ID,
                tenant,
                id,
                FileDirection.PUSH,
                TransferLedger.pathDigest(rootId, relativePath),
                sizeBytes,
                "b".repeat(64),
                state,
                0,
                "",
                NOW,
                NOW,
                NOW);
    }

    /**
     * The wiring witness for T162: a pull entry is the only thing that asks the spool, so this asserts the
     * real use case answers a leftover the source reports. Without the call the event is simply absent, and
     * every reconciler unit test would still pass.
     */
    @Test
    void aPullEntryClosesWhatThePreviousDriverLeftInTheSpool() {
        agents.agents.add(record("web-reconcile", null));
        String leftover = "11111111-2222-3333-4444-555555555555";
        ledger.known =
                Transfer.beginning(leftover, tenant, id, FileDirection.PULL, "apps", "logs/app.log", 0L, "", NOW);
        SpoolLeftoverSource source = (now, stillInFlight) ->
                new SpoolLeftovers(List.of(new SpoolLeftovers.Delivered(leftover, 4_096, "b".repeat(64))), List.of());
        PullFileUseCase reconciling = new PullFileUseCase(
                agents,
                pullGateway,
                audit,
                ledger,
                new DirectUnitOfWork(),
                source,
                new PullSpoolReconciler(ledger, audit, new DirectUnitOfWork()),
                KEEP);

        reconciling.pull(owner(), tenant, id, pullRequest(), NOW);

        AuditEvent reconcileEvent = audit.appended.stream()
                .filter(event -> PullSpoolReconciler.ACTION.equals(event.action()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no reconcile event; the pull entry never asked the spool"));
        assertEquals("spool", reconcileEvent.actor());
        assertTrue(reconcileEvent.detail().contains("outcome=reconciled"), reconcileEvent.detail());
    }

    /**
     * The housekeeping is not a precondition of the transfer. A spool that cannot be read leaves the old
     * leftovers for the next attempt; it does not answer the operator's new pull with an error.
     */
    @Test
    void aSpoolThatCannotBeReadDoesNotStopANewPull() {
        agents.agents.add(record("web-broken-spool", null));
        SpoolLeftoverSource broken = (now, stillInFlight) -> {
            throw new IllegalStateException("the spool is unreadable");
        };
        PullFileUseCase guarded = new PullFileUseCase(
                agents,
                pullGateway,
                audit,
                ledger,
                new DirectUnitOfWork(),
                broken,
                new PullSpoolReconciler(ledger, audit, new DirectUnitOfWork()),
                KEEP);

        guarded.pull(owner(), tenant, id, pullRequest(), NOW);

        assertEquals(1, pullGateway.calls, "the pull itself still ran");
        assertTrue(
                audit.appended.stream().anyMatch(event -> PullFileUseCase.START_ACTION.equals(event.action())),
                "and its start event was still written");
    }

    private Principal owner() {
        return new Principal("alice", tenant, Set.of(Role.OWNER));
    }

    private AgentRecord record(String name, Instant revokedAt) {
        return new AgentRecord(id, tenant, name, "key-of-" + name, "1.0.0", NOW, NOW, revokedAt);
    }

    private static final class RecordingPush implements FilePushGateway {

        int calls;
        RuntimeException failure;

        @Override
        public Pushed push(AgentRecord agent, FilePush push) {
            calls++;
            if (failure != null) {
                throw failure;
            }
            // The real adapter's shape: it verifies the size still matches what was declared and reports that
            // declaration back, so a receipt that disagreed with the open would be a bug in the fake rather
            // than a state the use case has to survive.
            return new Pushed(push.transferId(), push.sizeBytes(), push.sha256());
        }
    }

    private static final class RecordingPull implements FilePullGateway {

        int calls;
        RuntimeException failure;

        @Override
        public Pulled pull(AgentRecord agent, FilePull pull) {
            calls++;
            if (failure != null) {
                throw failure;
            }
            return new Pulled(pull.destination(), 8_192, OpaqueBytes.of(new byte[32]));
        }
    }

    private static final class InMemoryAgents implements AgentStore {

        final List<AgentRecord> agents = new ArrayList<>();

        @Override
        public void save(AgentRecord agent) {
            agents.add(agent);
        }

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            return agents.stream()
                    .filter(a -> a.tenant().equals(tenant) && a.id().equals(id))
                    .findFirst();
        }

        @Override
        public Optional<AgentRecord> findByName(TenantId tenant, String name) {
            return agents.stream()
                    .filter(a -> a.tenant().equals(tenant) && a.name().equals(name))
                    .findFirst();
        }

        @Override
        public List<AgentRecord> list(TenantId tenant) {
            return agents.stream().filter(a -> a.tenant().equals(tenant)).toList();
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
            return agents.stream()
                    .filter(a -> a.publicKey().equals(publicKeyHex))
                    .findFirst();
        }
    }

    private static final class InMemoryAudit implements AuditRecorder {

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

    /**
     * The ledger is written in the same transaction as each event, so a transfer cannot be on the chain
     * without being in the table: the operator who needs to stop something looks in the table.
     */
    @Test
    void theSameTransactionThatWritesTheEventAlsoPutsTheTransferInTheLedger() {
        agents.agents.add(record("web-ledger", null));

        pushFile.push(owner(), tenant, id, pushRequest(), NOW);

        assertEquals(1, ledger.opened.size(), "one row when the transfer begins");
        assertEquals(1, ledger.states.size(), "and one close, whichever way it went");
        assertEquals(State.IN_FLIGHT, ledger.opened.getFirst().state());
        assertEquals(4_096, ledger.opened.getFirst().sizeBytes(), "declared before the first byte moved");
        assertEquals("b".repeat(64), ledger.opened.getFirst().sha256());
        assertEquals(State.COMPLETED, ledger.states.getFirst());
        assertEquals(
                "b".repeat(64),
                ledger.closures.getFirst().sha256(),
                "the close repeats the pair the receipt carried, so the row never contradicts the event");
        assertEquals(4_096, ledger.closures.getFirst().sizeBytes());
    }

    /**
     * The port has carried a collector since the ledger existed, and its own javadoc, `V6`'s comment and two
     * design notes all say a row older than the window is no longer evidence. **Nothing ever called it** — the
     * abandoned row two real JVMs left behind was still `IN_FLIGHT` an hour later and would have stayed that
     * way forever, keeping its phantom stall in the page an operator reads. So both write paths now ask, once
     * per transfer, with the window the deployment already gave the transfer itself.
     */
    @Test
    void startingATransferIsWhatAsksTheLedgerToRetireWhatIsNoLongerEvidence() {
        agents.agents.add(record("web-janitor", null));

        pushFile.push(owner(), tenant, id, pushRequest(), NOW);

        assertEquals(1, ledger.collections.size(), "one ask when a transfer begins");
        assertEquals(
                NOW,
                ledger.collections.getFirst(),
                "against the moment the transfer began, not a clock read somewhere else");
        assertEquals(
                KEEP,
                ledger.collectedWith,
                "the window is the one the wiring handed over — the deployment has one knob, not two");

        pullFile.pull(owner(), tenant, id, pullRequest(), NOW.plusSeconds(1));
        assertEquals(2, ledger.collections.size(), "and the other direction asks the same way");
        assertEquals(NOW.plusSeconds(1), ledger.collections.get(1));

        Principal observer = new Principal("viewer", tenant, Set.of(Role.OBSERVER));
        assertThrows(
                AuthorizationException.class,
                () -> pushFile.push(observer, tenant, id, pushRequest(), NOW.plusSeconds(2)));
        assertEquals(
                2, ledger.collections.size(), "a caller who is turned away must not sweep the table on the way out");
    }

    @Test
    void aRefusedPushClosesTheLedgerRowToo() {
        agents.agents.add(record("web-ledger-fail", null));
        pushGateway.failure = new FileTransferRejectedException(ErrorCode.NOT_SUPPORTED, "no roots");

        assertThrows(FileTransferRejectedException.class, () -> pushFile.push(owner(), tenant, id, pushRequest(), NOW));

        assertEquals(1, ledger.opened.size());
        assertEquals(State.FAILED, ledger.states.getFirst());
        assertTrue(ledger.finished.getFirst().contains("NOT_SUPPORTED"), ledger.finished.getFirst());
        assertNull(ledger.closures.getFirst(), "a refusal has nothing measured to report");
    }

    @Test
    void aDeniedCallerWritesToTheLedgerToo() {
        agents.agents.add(record("web-ledger-denied", null));
        Principal observer = new Principal("viewer", tenant, Set.of(Role.OBSERVER));

        assertThrows(AuthorizationException.class, () -> pushFile.push(observer, tenant, id, pushRequest(), NOW));

        assertTrue(ledger.opened.isEmpty(), "a refused request must not appear to be transferring");
        assertTrue(ledger.finished.isEmpty());
    }

    private static final class RecordingLedger implements TransferLedger {

        final List<Transfer> opened = new ArrayList<>();
        final List<TransferLedger.Verified> closures = new ArrayList<>();
        final List<String> finished = new ArrayList<>();
        final List<State> states = new ArrayList<>();

        /** The row a resume is allowed to find, when the test wants one to exist. */
        Transfer known;

        @Override
        public void opened(Transfer transfer) {
            opened.add(transfer);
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
            states.add(state);
            finished.add(detail);
            closures.add(verified);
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
            return true;
        }

        @Override
        public Optional<String> cancelRequested(TenantId tenant, String transferId) {
            return Optional.empty();
        }

        @Override
        public Optional<Transfer> find(TenantId tenant, String transferId) {
            return known != null
                            && known.tenant().equals(tenant)
                            && known.transferId().equals(transferId)
                    ? Optional.of(known)
                    : Optional.empty();
        }

        @Override
        public Optional<Transfer> findById(String transferId) {
            return known != null && known.transferId().equals(transferId) ? Optional.of(known) : Optional.empty();
        }

        @Override
        public List<Transfer> recent(TenantId tenant, AgentId agent, int limit) {
            return List.of();
        }

        /**
         * Collection is recorded rather than simulated: what a use case owes is the ask and the window it
         * used, and what retiring actually drops is the adapters' conformance suite that proves it — a fake
         * that quietly kept every row would let a test claim a cleanup nobody performed.
         */
        final List<Instant> collections = new ArrayList<>();

        Duration collectedWith = null;

        @Override
        public int collect(Instant now, Duration keep) {
            collections.add(now);
            collectedWith = keep;
            return 0;
        }
    }
}

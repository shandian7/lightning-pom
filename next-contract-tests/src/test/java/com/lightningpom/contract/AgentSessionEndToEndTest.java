package com.lightningpom.contract;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.agent.session.AgentSessionClient;
import com.lightningpom.agent.session.ReconnectPolicy;
import com.lightningpom.controlplane.ControlPlaneApplication;
import com.lightningpom.controlplane.session.AgentSessionHandler;
import com.lightningpom.controlplane.session.LyingHeartbeat;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.enroll.EnrollmentRecord;
import com.lightningpom.core.enroll.RegisterAgentUseCase;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.AbortCommandUseCase;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.Heartbeat;
import com.lightningpom.protocol.HelloAck;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.session.SessionPaths;
import java.net.URI;
import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The slice that M1-a is judged on: a machine is enrolled, connects outbound over its own key, runs
 * one real process, and the whole thing is written down in an audit trail that still verifies.
 *
 * <p>The control plane is entered through its use cases rather than an HTTP API on purpose: the API
 * is not defined until there is an identity layer to authenticate its callers, and pretending
 * otherwise would bake in a placeholder credential.
 */
@SpringBootTest(classes = ControlPlaneApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Tag("standalone-delivery")
class AgentSessionEndToEndTest {

    private static final String DATABASE = "target/contract-" + UUID.randomUUID() + ".db";
    private static final String JAVA_BINARY =
            ProcessHandle.current().info().command().orElse("java");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private EnrollmentCodeStore codes;

    @Autowired
    private RegisterAgentUseCase register;

    @Autowired
    private DispatchCommandUseCase dispatch;

    @Autowired
    private AbortCommandUseCase abortCommand;

    @Autowired
    private AuditRecorder audit;

    @Autowired
    private AgentStore agents;

    @Autowired
    private AgentSessionHandler sessions;

    @Autowired
    private CommandAbortStore inbox;

    @Test
    void enrolledAgentConnectsRunsACommandAndLeavesAnIntactAuditChain() {
        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());
        Instant now = Instant.now();
        String digest = "cc" + UUID.randomUUID().toString().replace("-", "");

        codes.save(
                new EnrollmentRecord(digest, TenantId.STANDALONE, "web-e2e", "operator", now.plusSeconds(300), null));
        AgentId agentId = register.register(digest, publicKey.toHex(), "1.0.0", now)
                .orElseThrow(() -> new AssertionError("enrollment was refused"));

        URI endpoint = URI.create("ws://localhost:" + port + SessionPaths.AGENT_SESSION);
        try (AgentSessionClient agent = new AgentSessionClient(
                endpoint, "web-e2e", publicKey, pair.getPrivate(), ExecRootFixture.enforcing())) {
            HelloAck ack = agent.connect(Duration.ofSeconds(15));

            assertEquals(agentId.toString(), ack.credentialId(), "the session must resolve to the enrolled agent");
            assertTrue(ProtocolVersion.CURRENT.isCompatibleWith(ack.agreedVersion()));

            Heartbeat echo = agent.heartbeat(1_000L);
            assertEquals(1_000L, echo.uptimeMillis());

            CommandResult result = dispatch.dispatch(
                    new Principal("operator", TenantId.STANDALONE, Set.of(Role.OWNER)),
                    TenantId.STANDALONE,
                    agentId,
                    spec("c-" + UUID.randomUUID(), List.of(JAVA_BINARY, "-version"), 20_000),
                    Instant.now());

            assertEquals(0, result.exitCode(), "java -version should have run on the agent");
            assertTrue(result.stdoutBytes() + result.stderrBytes() > 0, "the child produced nothing");
        }

        List<AuditChainEntry> chain = audit.chainAfter(TenantId.STANDALONE, 0, 50);
        // Other methods in this class share the STANDALONE tenant; filter to this agent's own rows
        // instead of asserting a whole-chain size, so adding or reordering a test cannot make this red.
        List<AuditChainEntry> mine = chain.stream()
                .filter(entry -> entry.event().target().contains(agentId.toString()))
                .toList();
        assertEquals(2, mine.size(), "enrollment and dispatch are both recorded for this agent");
        assertEquals(RegisterAgentUseCase.ACTION, mine.getFirst().event().action());
        assertEquals(DispatchCommandUseCase.ACTION, mine.get(1).event().action());
        assertTrue(mine.get(1).event().detail().contains("exit=0"));
        assertTrue(AuditChain.firstViolation(chain).isEmpty(), "the audit chain verifies");
    }

    /**
     * The heartbeat's running-command list is a promise about what this machine is doing right now. Until T100 it
     * was a constant empty list that the control plane echoed straight back, so the field could not tell "idle"
     * apart from "a command is running" - and the contract's own javadoc says that distinction is what it is for.
     * These two drive the real writer over a real session, one per direction, so that "never reports" and "never
     * forgets" cannot share a red name.
     */
    @Test
    void theHeartbeatNamesACommandWhileItIsRunning() throws Exception {
        try (Enrolled enrolled = enrollAndConnect("web-running")) {
            assertTrue(
                    enrolled.agent().heartbeat(1_000L).runningCommands().isEmpty(),
                    "an idle agent reports work it is not doing");

            String commandId = "c-" + UUID.randomUUID();
            CommandExecutionSpec slow = spec(
                    commandId,
                    List.of(
                            JAVA_BINARY,
                            "-cp",
                            System.getProperty("java.class.path"),
                            SleepingCommand.class.getName(),
                            "6"),
                    60_000);
            CompletableFuture<CommandResult> inFlight =
                    CompletableFuture.supplyAsync(() -> PermissionContext.legacyEntry(
                            "contract.agentSessionEndToEnd.dispatch",
                            () -> dispatch.dispatch(
                                    new Principal("operator", TenantId.STANDALONE, Set.of(Role.OWNER)),
                                    TenantId.STANDALONE,
                                    enrolled.id(),
                                    slow,
                                    Instant.now())));
            try {
                AtomicReference<List<String>> seen = new AtomicReference<>(List.of());
                await().atMost(Duration.ofSeconds(20))
                        .alias("the heartbeat names the running child")
                        .until(() -> {
                            seen.set(enrolled.agent().heartbeat(2_000L).runningCommands());
                            return seen.get().contains(commandId);
                        });
                assertEquals(
                        List.of(commandId),
                        seen.get(),
                        "the child is running on the agent but the heartbeat does not name it: " + seen.get());
            } finally {
                assertEquals(
                        0,
                        inFlight.get(60, TimeUnit.SECONDS).exitCode(),
                        "the sleeping command did not run to completion");
            }
        }
    }

    /**
     * The other direction: a finished command must stop being reported. A registry that only ever grows would
     * tell the control plane that processes are alive on a customer machine long after they exited, which is the
     * same lie in the opposite direction from the empty list this slice replaced.
     */
    @Test
    void theHeartbeatStopsNamingACommandOnceItsResultIsBack() throws Exception {
        try (Enrolled enrolled = enrollAndConnect("web-finished")) {
            String commandId = "c-" + UUID.randomUUID();
            CommandResult result = dispatch.dispatch(
                    new Principal("operator", TenantId.STANDALONE, Set.of(Role.OWNER)),
                    TenantId.STANDALONE,
                    enrolled.id(),
                    spec(commandId, List.of(JAVA_BINARY, "-version"), 20_000),
                    Instant.now());
            assertEquals(0, result.exitCode(), "java -version should have run on the agent");

            AtomicReference<List<String>> after = new AtomicReference<>(List.of(commandId));
            await().atMost(Duration.ofSeconds(20))
                    .alias("the heartbeat stops naming a finished command")
                    .until(() -> {
                        after.set(enrolled.agent().heartbeat(3_000L).runningCommands());
                        return after.get().isEmpty();
                    });
            assertTrue(
                    after.get().isEmpty(),
                    "the command finished but the agent still reports it as running: " + after.get());
        }
    }

    /**
     * The whole abort over a real session: one thread is parked in dispatch, another asks for the stop, and the
     * parked thread is the one that reports the outcome. Three things have to hold together - the command comes
     * back with no exit code, the chain carries both who asked and what happened, and a second abort of the same
     * id is refused rather than silently doing nothing (nothing is running here any more).
     */
    @Test
    void anAbortStopsTheChildAndBothRecordsAreWritten() throws Exception {
        TenantId tenant = new TenantId(UUID.randomUUID());
        try (Enrolled enrolled = enrollAndConnect("web-abort", tenant)) {
            String commandId = "c-" + UUID.randomUUID();
            CommandExecutionSpec slow = spec(
                    commandId,
                    List.of(
                            JAVA_BINARY,
                            "-cp",
                            System.getProperty("java.class.path"),
                            SleepingCommand.class.getName(),
                            "30"),
                    120_000);
            Principal operator = new Principal("operator", tenant, Set.of(Role.OWNER));
            CompletableFuture<CommandResult> inFlight =
                    CompletableFuture.supplyAsync(() -> PermissionContext.legacyEntry(
                            "contract.agentSessionEndToEnd.dispatch",
                            () -> dispatch.dispatch(operator, tenant, enrolled.id(), slow, Instant.now())));

            await().atMost(Duration.ofSeconds(20))
                    .alias("the child starts running, so there is something to abort")
                    .until(() ->
                            enrolled.agent().heartbeat(2_000L).runningCommands().contains(commandId));

            abortCommand.abort(operator, tenant, enrolled.id(), commandId, "operator asked", Instant.now());

            CommandResult result = inFlight.get(60, TimeUnit.SECONDS);
            assertNull(
                    result.exitCode(),
                    "the aborted command came back with an exit code, so the kill was reported"
                            + " as the program's own outcome");
            assertFalse(result.timedOut(), "an abort is not a timeout");

            // What T104 changed about this claim. Until then a second abort was a 409: this instance was not
            // driving the command and there was nowhere to put the request. There is now a row, so the answer is
            // FILED - and the machine is not asked twice, because the beat that follows no longer names the
            // command, and a beat that does not name it does not consume the row. The assertion below is that
            // quiet half: the instruction sits there rather than reaching the agent as a duplicate frame, which
            // the agent would answer with ERROR and the platform would read as a protocol violation.
            assertEquals(
                    CommandGateway.AbortOutcome.FILED,
                    abortCommand.abort(operator, tenant, enrolled.id(), commandId, "again", Instant.now()));
            assertTrue(inbox.find(tenant, commandId).isPresent(), "the filed answer promised a row and left none");
            enrolled.agent().heartbeat(5_000L);
            assertTrue(
                    inbox.find(tenant, commandId).isPresent(),
                    "a beat that no longer names the command consumed its instruction anyway, so the agent"
                            + " would get an abort for a process that is gone and answer with ERROR - which"
                            + " this endpoint reads as a protocol violation and closes the session over");

            // The audit line is the operator's only record of which kind of abort this was, so the two answers
            // have to be distinguishable in the chain rather than in the HTTP body alone.
            List<AuditChainEntry> filedChain = audit.chainAfter(tenant, 0, 50);
            List<String> aborts = filedChain.stream()
                    .filter(e -> e.event().action().equals(AbortCommandUseCase.ACTION))
                    .map(e -> e.event().detail())
                    .toList();
            assertEquals(2, aborts.size(), "one abort asked, one filed, two events: " + aborts);
            assertTrue(
                    aborts.getFirst().contains("outcome=SENT"),
                    "the delivered instruction does not say so: " + aborts.getFirst());
            assertTrue(
                    aborts.get(1).contains("outcome=FILED"),
                    "the filed instruction is recorded as if it had been delivered: " + aborts.get(1));

            List<AuditChainEntry> chain = audit.chainAfter(tenant, 0, 50);
            assertTrue(
                    chain.stream()
                            .anyMatch(e -> e.event().action().equals(AbortCommandUseCase.ACTION)
                                    && e.event().detail().contains(commandId)),
                    "the instruction is not on the chain: "
                            + chain.stream().map(e -> e.event().action()).toList());
            assertTrue(
                    chain.stream()
                            .anyMatch(e -> e.event().action().equals(DispatchCommandUseCase.ACTION)
                                    && e.event().detail().contains(commandId)),
                    "the command's own record is missing: "
                            + chain.stream()
                                    .map(e -> e.event().action() + " len="
                                            + e.event().detail().length()
                                            + " tail="
                                            + e.event()
                                                    .detail()
                                                    .substring(Math.max(
                                                            0,
                                                            e.event().detail().length() - 60)))
                                    .toList());
            assertTrue(AuditChain.firstViolation(chain).isEmpty(), "the audit chain still verifies");
        }
    }

    /**
     * The consumer of the running-command report, over a real session with a real child: the machine says twice
     * that it is no longer running the command, so the parked dispatch is given up on instead of reporting "the
     * machine is slow" when its own deadline expires. The lie is told through {@link LyingHeartbeat} because a
     * real agent cannot honestly produce it - it unregisters only after handing the result to the transport.
     *
     * <p>The last assertion is the boundary this slice buys and no more: the child is still alive. What was
     * lost is the result, not the process, and without a command ledger this instance can no longer reach it.
     */
    @Test
    void aCommandTheMachineSaysItIsNoLongerRunningIsGivenUpOn() throws Exception {
        TenantId tenant = new TenantId(UUID.randomUUID());
        try (Enrolled enrolled = enrollAndConnect("web-lost", tenant)) {
            String commandId = "c-" + UUID.randomUUID();
            CompletableFuture<CommandResult> inFlight = park(enrolled, tenant, commandId, "8");
            awaitNamedByHeartbeat(enrolled, commandId);

            assertEquals(
                    List.of(),
                    LyingHeartbeat.report(sessions, enrolled.id(), List.of()),
                    "one idle report is a snapshot that may predate the dispatch, not an answer");
            assertEquals(List.of(commandId), LyingHeartbeat.report(sessions, enrolled.id(), List.of()));

            ExecutionException failure =
                    assertThrows(ExecutionException.class, () -> inFlight.get(20, TimeUnit.SECONDS));
            assertInstanceOf(
                    CommandResultLostException.class,
                    failure.getCause(),
                    "the wait ended as something other than a lost result: " + failure.getCause());
            assertTrue(
                    enrolled.agent().heartbeat(4_000L).runningCommands().contains(commandId),
                    "the verdict is about the result, so the child must still be running on the machine");
        }
    }

    /**
     * The other direction: a single idle report must not end a wait whose command is really running, and the
     * command must still complete normally afterwards. Without this the consumer could pass by giving up on
     * everything immediately, which is the same lie in the opposite direction from never giving up.
     */
    @Test
    void oneIdleReportDoesNotStopACommandTheMachineIsStillRunning() throws Exception {
        TenantId tenant = new TenantId(UUID.randomUUID());
        try (Enrolled enrolled = enrollAndConnect("web-sighted", tenant)) {
            String commandId = "c-" + UUID.randomUUID();
            CompletableFuture<CommandResult> inFlight = park(enrolled, tenant, commandId, "4");
            awaitNamedByHeartbeat(enrolled, commandId);

            assertEquals(List.of(), LyingHeartbeat.report(sessions, enrolled.id(), List.of()));

            assertFalse(inFlight.isDone(), "a single report gave up on a command the machine is still running");
            assertTrue(
                    enrolled.agent().heartbeat(4_000L).runningCommands().contains(commandId),
                    "the real report still names it, which is what clears the earlier absence");
            assertEquals(
                    0,
                    inFlight.get(60, TimeUnit.SECONDS).exitCode(),
                    "the command's own result must still arrive after a report that was wrong about it");
        }
    }

    /**
     * The seam T101 left open and T104 closes: a command whose result was declared lost is no longer awaited by
     * anybody, so the instance-local abort could not reach it any more. This drives that exact state over a real
     * session with a real child - the verdict is reached the way T102 reached it, then another instance's
     * instruction is what stops the process, and the machine's own report is the evidence it did.
     */
    @Test
    void aFiledInstructionStopsAChildNobodyIsAwaitingAnymore() throws Exception {
        TenantId tenant = new TenantId(UUID.randomUUID());
        try (Enrolled enrolled = enrollAndConnect("web-filed-abort", tenant)) {
            String commandId = "c-" + UUID.randomUUID();
            CompletableFuture<CommandResult> inFlight = park(enrolled, tenant, commandId, "120");
            awaitNamedByHeartbeat(enrolled, commandId);

            // Nobody is awaiting it from here on: two idle reports end the wait (T102).
            assertEquals(
                    List.of(),
                    LyingHeartbeat.report(sessions, enrolled.id(), List.of()),
                    "one idle report was enough to end the wait");
            assertEquals(List.of(commandId), LyingHeartbeat.report(sessions, enrolled.id(), List.of()));
            assertInstanceOf(
                    CommandResultLostException.class,
                    assertThrows(ExecutionException.class, () -> inFlight.get(20, TimeUnit.SECONDS))
                            .getCause());
            assertTrue(
                    enrolled.agent().heartbeat(6_000L).runningCommands().contains(commandId),
                    "the child is still running, which is the whole reason this case exists");

            inbox.request(tenant, enrolled.id(), commandId, "filed by another instance", Instant.now());
            enrolled.agent().heartbeat(6_000L);

            assertEquals(
                    CommandAbortStore.InstructionState.DELIVERED,
                    inbox.find(tenant, commandId).orElseThrow().state(),
                    "the beat did not consume the instruction it was meant to deliver");
            await().atMost(Duration.ofSeconds(30))
                    .pollInterval(Duration.ofMillis(100))
                    .alias("the machine stops reporting the command it was told to stop")
                    .until(() -> !enrolled.agent()
                            .heartbeat(6_000L)
                            .runningCommands()
                            .contains(commandId));

            // No chain claim here on purpose: this case writes the row the way a second instance would, and
            // that instance's own use case would log its own event in the shared chain. Logging an abort from
            // the delivering instance would credit this one with a decision nobody made in it.
        }
    }

    /** A root-less command: no directory was named, which is the shape a saved script sends. */
    private static CommandExecutionSpec spec(String commandId, List<String> argv, long timeoutMillis) {
        return new CommandExecutionSpec(commandId, argv, null, null, timeoutMillis, Map.of(), List.of(), null);
    }

    private CompletableFuture<CommandResult> park(
            Enrolled enrolled, TenantId tenant, String commandId, String sleepSeconds) {
        CommandExecutionSpec slow = spec(
                commandId,
                List.of(
                        JAVA_BINARY,
                        "-cp",
                        System.getProperty("java.class.path"),
                        SleepingCommand.class.getName(),
                        sleepSeconds),
                120_000);
        Principal operator = new Principal("operator", tenant, Set.of(Role.OWNER));
        return CompletableFuture.supplyAsync(() -> PermissionContext.legacyEntry(
                "contract.agentSessionEndToEnd.dispatch",
                () -> dispatch.dispatch(operator, tenant, enrolled.id(), slow, Instant.now())));
    }

    /** Waits until the agent's own report names the command, so the lie contradicts a real observation. */
    private static void awaitNamedByHeartbeat(Enrolled enrolled, String commandId) {
        await().atMost(Duration.ofSeconds(20))
                .alias("the agent's own report names " + commandId)
                .until(() ->
                        enrolled.agent().heartbeat(4_000L).runningCommands().contains(commandId));
    }

    /** One enrolled, connected agent per test, so the two directions above do not share a session or a red name. */
    private record Enrolled(AgentSessionClient agent, AgentId id) implements AutoCloseable {

        @Override
        public void close() {
            agent.close();
        }
    }

    private Enrolled enrollAndConnect(String name) throws Exception {
        return enrollAndConnect(name, TenantId.STANDALONE);
    }

    private Enrolled enrollAndConnect(String name, TenantId tenant) throws Exception {
        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());
        Instant now = Instant.now();
        String digest = "dd" + UUID.randomUUID().toString().replace("-", "");
        codes.save(new EnrollmentRecord(digest, tenant, name, "operator", now.plusSeconds(300), null));
        AgentId agentId = register.register(digest, publicKey.toHex(), "1.0.0", now)
                .orElseThrow(() -> new AssertionError("enrollment was refused"));
        URI endpoint = URI.create("ws://localhost:" + port + SessionPaths.AGENT_SESSION);
        AgentSessionClient agent =
                new AgentSessionClient(endpoint, name, publicKey, pair.getPrivate(), ExecRootFixture.enforcing());
        agent.connect(Duration.ofSeconds(15));
        return new Enrolled(agent, agentId);
    }

    @Test
    void aKeyNobodyEnrolledIsRefusedBeforeItCanSendAnything() {
        KeyPair stranger = Ed25519.generate();
        URI endpoint = URI.create("ws://localhost:" + port + SessionPaths.AGENT_SESSION);

        try (AgentSessionClient agent = new AgentSessionClient(
                endpoint, "intruder", Ed25519.encode(stranger.getPublic()), stranger.getPrivate())) {

            IllegalStateException failure =
                    assertThrows(IllegalStateException.class, () -> agent.connect(Duration.ofSeconds(10)));

            String trail = failure + " / " + failure.getCause();
            assertTrue(
                    trail.contains("rejected"),
                    "expected the control plane to reject an unenrolled key, got: " + trail);
        }
    }

    /**
     * A reconnecting agent must not enroll twice: identity is the key pair, so the second session
     * resolves the same row. This test runs in its own tenant on purpose, so it cannot disturb the
     * exact audit-chain counts asserted by the slice test above while both share one database file.
     */
    @Test
    void theSameKeyReconnectingResolvesTheSameAgentWithoutEnrollingItAgain() {
        TenantId tenant = new TenantId(UUID.randomUUID());
        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());
        Instant now = Instant.now();
        String digest = "rc" + UUID.randomUUID().toString().replace("-", "");

        codes.save(new EnrollmentRecord(digest, tenant, "web-reconnect", "operator", now.plusSeconds(300), null));
        AgentId agentId =
                register.register(digest, publicKey.toHex(), "1.0.0", now).orElseThrow();

        URI endpoint = URI.create("ws://localhost:" + port + SessionPaths.AGENT_SESSION);
        HelloAck first;
        try (AgentSessionClient agent =
                new AgentSessionClient(endpoint, "web-reconnect", publicKey, pair.getPrivate())) {
            first = agent.connect(Duration.ofSeconds(15));
        }

        HelloAck second;
        try (AgentSessionClient again =
                new AgentSessionClient(endpoint, "web-reconnect", publicKey, pair.getPrivate())) {
            second = again.connect(Duration.ofSeconds(15), 3, ReconnectPolicy.standard());
        }

        assertEquals(agentId.toString(), first.credentialId());
        assertEquals(agentId.toString(), second.credentialId(), "reconnect must land on the same agent");
        assertNotEquals(first.sessionId(), second.sessionId(), "each attempt opens a new session");
        assertEquals(1, agents.list(tenant).size(), "reconnecting must not create a second agent row");
    }
}

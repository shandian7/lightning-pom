package com.lightningpom.controlplane.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.CommandAbortRefusedException;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.CommandAbortStore.Instruction;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.port.RunningCommandStore.Running;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.transfer.TransferReconciler;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.credential.SingleUseNonceStore;
import com.lightningpom.protocol.Challenge;
import com.lightningpom.protocol.ChallengeAnswer;
import com.lightningpom.protocol.CommandAbort;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.Heartbeat;
import com.lightningpom.protocol.Hello;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import com.lightningpom.tck.support.DirectUnitOfWork;
import java.security.KeyPair;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * The delivery half of aborting from any instance: an instruction filed by somebody else has to reach the
 * machine that says it is running the command, once and no more, and the two cases where it must not go out at
 * all have to be refused rather than filed and forgotten.
 *
 * <p>Frames are encoded and decoded by the production codec and routed by the production pump, the same way
 * {@link AgentSessionHeartbeatReconcileTest} drives a beat: what these cases ask about is the wiring as much as
 * the rule, and a test that called the session directly would not see that.
 */
class AgentSessionAbortDeliveryTest {

    private static final FrameCodec CODEC = new FrameCodec();

    @Test
    void aFiledInstructionGoesOutOnTheNextBeatAndIsConsumed() throws Exception {
        Connected peer = connect(List.of("exec", "heartbeat", "command-abort", "running-commands"));
        peer.session.stage("c-filed");
        peer.inbox.request(TenantId.STANDALONE, peer.agentId, "c-filed", "operator elsewhere", Instant.now());

        peer.beat(List.of("c-filed"));

        assertEquals(List.of("c-filed"), abortsSent(peer), "the instruction did not reach the machine");
        assertEquals(
                CommandAbortStore.InstructionState.DELIVERED,
                peer.inbox.find(TenantId.STANDALONE, "c-filed").orElseThrow().state(),
                "the row stays as evidence of the delivery; deleting it made a delivered stop look like an expired"
                        + " one");

        // A second beat naming the same command must not send the stop again: the row is still there, so the
        // filter on pending is what stops the repeat, not the row's absence.
        peer.beat(List.of("c-filed"));
        assertEquals(List.of("c-filed"), abortsSent(peer), "a delivered instruction was sent a second time");
    }

    @Test
    void anInstructionIsDeliveredOnceEvenIfTheBeatKeepsNamingTheCommand() throws Exception {
        Connected peer = connect(List.of("exec", "heartbeat", "command-abort", "running-commands"));
        peer.session.stage("c-filed");
        peer.inbox.request(TenantId.STANDALONE, peer.agentId, "c-filed", "stop", Instant.now());

        peer.beat(List.of("c-filed"));
        peer.beat(List.of("c-filed"));

        assertEquals(
                1,
                abortsSent(peer).size(),
                "a second delivery of one instruction is a second stop asked of the same process");
    }

    /**
     * The case the "already asked" note exists for. Delivering clears the row, so one instruction cannot be
     * delivered twice - what takes two requests is an operator filing again while the machine still reports the
     * command running. Without the note the second beat sends a second frame, the agent answers that it is not
     * running anything by that name, and the platform reads an {@code ERROR} frame on this endpoint as a
     * protocol violation: the session dies over a double click.
     */
    @Test
    void aSecondInstructionForAStillRunningCommandDoesNotAskTheMachineTwice() throws Exception {
        Connected peer = connect(List.of("exec", "heartbeat", "command-abort", "running-commands"));
        peer.session.stage("c-twice");
        peer.inbox.request(TenantId.STANDALONE, peer.agentId, "c-twice", "first", Instant.now());
        peer.beat(List.of("c-twice"));
        peer.inbox.request(TenantId.STANDALONE, peer.agentId, "c-twice", "again", Instant.now());

        peer.beat(List.of("c-twice"));

        assertEquals(1, abortsSent(peer).size(), "the machine was asked twice to stop one running command");
    }

    @Test
    void aCommandTheMachineDoesNotReportGetsNoFrameAndKeepsTheRowForItsOwnInstance() throws Exception {
        Connected peer = connect(List.of("exec", "heartbeat", "command-abort", "running-commands"));
        peer.session.stage("c-mine");
        peer.inbox.request(TenantId.STANDALONE, peer.agentId, "c-other", "stop elsewhere", Instant.now());

        peer.beat(List.of("c-mine"));

        assertEquals(
                List.of(),
                abortsSent(peer),
                "this machine was never told to stop a command it does not report running");
        assertTrue(
                peer.inbox.find(TenantId.STANDALONE, "c-other").isPresent(),
                "an instruction meant for another instance must not be consumed here");
    }

    @Test
    void anAgentThatNeverAdvertisedTheCapabilityIsNeverSentAnInstruction() throws Exception {
        Connected peer = connect(List.of("exec", "heartbeat"));
        peer.session.stage("c-filed");
        peer.inbox.request(TenantId.STANDALONE, peer.agentId, "c-filed", "stop", Instant.now());

        peer.beat(List.of("c-filed"));
        peer.beat(List.of("c-filed"));

        assertEquals(List.of(), abortsSent(peer), "a frame the agent ignores would let silence read as delivery");
        assertTrue(peer.inbox.find(TenantId.STANDALONE, "c-filed").isPresent());
    }

    @Test
    void abortingSomethingTheMachineSaysItIsNotRunningIsRefusedRatherThanFiled() throws Exception {
        Connected peer = connect(List.of("exec", "heartbeat", "command-abort", "running-commands"));
        peer.session.stage("c-running");
        peer.beat(List.of("c-running"));

        CommandAbortRefusedException refusal = assertThrows(
                CommandAbortRefusedException.class,
                () -> peer.gateway.abort(peer.record, "c-long-gone", "stop", Instant.now()));

        assertEquals(
                ErrorCode.CONFLICT,
                refusal.code(),
                "this instance can see the truth, so it owes the caller an answer rather than a row");
        assertEquals(0, peer.inbox.rows(), "the refusal still filed something anyway");
    }

    /**
     * The case the whole slice exists for: the operator's request arrives on an instance that does not hold
     * this machine's session. Nothing here can send a frame, and nothing here knows whether the agent
     * advertised the capability - so the honest answer is that the instruction is filed, not that anything was
     * stopped.
     */
    @Test
    void aMachineWhoseSessionIsHeldElsewhereIsFiledRatherThanRefused() throws Exception {
        Connected peer = connect(List.of("exec", "heartbeat", "command-abort", "running-commands"));

        AgentRecord elsewhere = unconnected(peer.record);

        assertEquals(
                CommandGateway.AbortOutcome.FILED,
                peer.gateway.abort(elsewhere, "c-elsewhere", "stop over there", Instant.now()));

        Instruction filed = peer.inbox.find(TenantId.STANDALONE, "c-elsewhere").orElseThrow();
        assertEquals("stop over there", filed.reason());
        assertEquals(
                elsewhere.id(), filed.agent(), "the row must name the machine to stop, not the instance that answered");
    }

    @Test
    void theInstanceLocalPathStillSendsTheFrameItselfAndFilesNothing() throws Exception {
        Connected peer = connect(List.of("exec", "heartbeat", "command-abort", "running-commands"));
        peer.session.stage("c-here");

        assertEquals(
                CommandGateway.AbortOutcome.SENT,
                peer.gateway.abort(peer.record, "c-here", "operator here", Instant.now()));

        assertEquals(List.of("c-here"), abortsSent(peer));
        assertEquals(0, peer.inbox.rows(), "a path that can deliver has no business leaving a row behind");
    }

    @Test
    void anIdTooLongToBeARowIsRefusedBeforeAnythingIsWritten() throws Exception {
        Connected peer = connect(List.of("exec", "heartbeat", "command-abort", "running-commands"));
        String tooLong = "c".repeat(CommandAbortStore.MAX_COMMAND_ID_CHARS + 1);

        CommandAbortRefusedException refusal = assertThrows(
                CommandAbortRefusedException.class,
                () -> peer.gateway.abort(unconnected(peer.record), tooLong, "stop", Instant.now()));

        assertEquals(
                ErrorCode.INVALID_REQUEST,
                refusal.code(),
                "the caller can act on a length limit; an engine's truncation error is not that");
        assertEquals(0, peer.inbox.rows());
    }

    private static AgentRecord unconnected(AgentRecord shape) {
        Instant now = Instant.now();
        return new AgentRecord(
                AgentId.random(), TenantId.STANDALONE, "no-session-here", shape.publicKey(), "1.0.0", now, now, null);
    }

    private static List<String> abortsSent(Connected peer) {
        List<String> sent = new ArrayList<>();
        for (String payload : peer.frames) {
            DecodedFrame frame = CODEC.decode(payload);
            if (frame.type() == MsgType.COMMAND_ABORT) {
                sent.add(CODEC.body(frame, CommandAbort.class).commandId());
            }
        }
        return sent;
    }

    /** A handler, a transport that records what went out, the inbox the pump reads, and the gateway on top. */
    /**
     * The pruner rides on a beat rather than on a timer, so it needs a witness that it rides, and the first
     * version of this claim was not one: it seeded a stale row for the same agent whose beat was about to
     * arrive, and that row is taken by the set-membership delete, not by the collector - deleting the
     * collector reddened nothing. The row only the pruner can reach belongs to a machine that stopped beating
     * altogether.
     */
    @Test
    void aBeatAlsoAgesTheRowsOfAMachineThatStoppedBeating() throws Exception {
        Connected peer = connect(List.of("exec", "heartbeat", "command-abort", "running-commands"));
        AgentId gone = AgentId.random();
        peer.mirror.report(
                TenantId.STANDALONE,
                gone,
                List.of("c-stale"),
                Instant.now().minus(RunningCommandStore.REPORT_KEEP).minusSeconds(1));

        peer.session.stage("c-live");
        peer.beat(List.of("c-live"));

        assertEquals(
                List.of(),
                peer.mirror.list(TenantId.STANDALONE, gone, 10),
                "a machine that stopped beating keeps its rows, because no beat ever prunes them");
        assertEquals(
                List.of("c-live"),
                peer.mirror.list(TenantId.STANDALONE, peer.agentId, 10).stream()
                        .map(Running::commandId)
                        .toList());
    }

    private static final class Connected {

        /**
         * Both fields are the objects handed to the production collaborators, not copies: a peer that kept its
         * own inbox or its own frame log would read back the fixture's memory instead of the pump's, which is
         * exactly how this class first reported zero deliveries for an instruction it had filed nowhere.
         */
        private final List<String> frames;

        private final InMemoryAbortStore inbox;
        private final InMemoryRunningMirror mirror;
        private final AgentSessionHandler handler;
        private final WebSocketCommandGateway gateway;
        private final WebSocketSession transport;
        private final AgentSession session;
        private final AgentRecord record;
        private final AgentId agentId;

        private Connected(
                List<String> frames,
                InMemoryAbortStore inbox,
                InMemoryRunningMirror mirror,
                AgentSessionHandler handler,
                WebSocketCommandGateway gateway,
                WebSocketSession transport,
                AgentSession session,
                AgentRecord record,
                AgentId agentId) {
            this.frames = frames;
            this.inbox = inbox;
            this.mirror = mirror;
            this.handler = handler;
            this.gateway = gateway;
            this.transport = transport;
            this.session = session;
            this.record = record;
            this.agentId = agentId;
        }

        private void beat(List<String> running) {
            handler.handleTextMessage(
                    transport,
                    new TextMessage(CODEC.encode(
                            ProtocolVersion.CURRENT,
                            MsgType.HEARTBEAT,
                            7,
                            Instant.now(),
                            new Heartbeat(1_000L, ProtocolVersion.CURRENT, running, List.of()))));
        }
    }

    /**
     * The beat writes the mirror before anyone asks, because the question may come to a different instance.
     * These two are the write half of {@code T105}: what a machine reported is readable, and a machine that
     * never learned to report is not silently mirrored as idle.
     */
    @Test
    void aBeatMirrorsWhatTheMachineReportsForOtherInstancesToRead() throws Exception {
        Connected peer = connect(List.of("exec", "heartbeat", "command-abort", "running-commands"));
        peer.session.stage("c-live");

        peer.beat(List.of("c-live"));

        assertEquals(
                List.of("c-live"),
                peer.mirror.list(TenantId.STANDALONE, peer.agentId, 10).stream()
                        .map(Running::commandId)
                        .toList(),
                "the beat did not reach the shared mirror, so a second instance still cannot name this command");
    }

    @Test
    void anAgentThatNeverReportedIsNotMirroredAsIdle() throws Exception {
        Connected peer = connect(List.of("exec", "heartbeat"));
        peer.session.stage("c-live");

        peer.beat(List.of("c-live"));

        assertEquals(
                List.of(),
                peer.mirror.list(TenantId.STANDALONE, peer.agentId, 10),
                "an agent that predates the report was mirrored as running nothing, which is a claim about it"
                        + " that it never made");
    }

    private static Connected connect(List<String> capabilities) throws Exception {
        KeyPair pair = Ed25519.generate();
        AgentId id = AgentId.random();
        Instant now = Instant.now();
        AgentRecord record = new AgentRecord(
                id,
                TenantId.STANDALONE,
                "delivery-test",
                Ed25519.encode(pair.getPublic()).toHex(),
                "1.0.0",
                now,
                now,
                null);
        List<String> frames = Collections.synchronizedList(new ArrayList<>());
        WebSocketSession transport = mock(WebSocketSession.class);
        doAnswer(call -> {
                    frames.add(((TextMessage) call.getArgument(0)).getPayload());
                    return null;
                })
                .when(transport)
                .sendMessage(any());

        InMemoryAbortStore inbox = new InMemoryAbortStore();
        InMemoryRunningMirror mirror = new InMemoryRunningMirror();
        AgentStore agents = agents(record);
        AgentSessionHandler handler = new AgentSessionHandler(
                CODEC,
                agents,
                new SingleUseNonceStore(),
                15_000,
                inbox,
                mirror,
                new TransferReconciler(
                        mock(TransferLedger.class), mock(AuditRecorder.class), DirectUnitOfWork.INSTANCE));
        WebSocketCommandGateway gateway = new WebSocketCommandGateway(handler, inbox);

        pump(
                handler,
                transport,
                MsgType.HELLO,
                new Hello(
                        ProtocolVersion.CURRENT,
                        "delivery-test",
                        Ed25519.encode(pair.getPublic()),
                        "1.0.0",
                        capabilities));
        DecodedFrame challenge = CODEC.decode(frames.get(frames.size() - 1));
        Challenge asked = CODEC.body(challenge, Challenge.class);
        pump(
                handler,
                transport,
                MsgType.CHALLENGE_ANSWER,
                new ChallengeAnswer(
                        asked.sessionId(),
                        Ed25519.sign(pair.getPrivate(), Ed25519.signingInput(asked.sessionId(), asked.nonce()))));

        AgentSession session = handler.sessionFor(id).orElseThrow();
        assertTrue(session.isAuthenticated(), "the handshake did not complete");

        return new Connected(frames, inbox, mirror, handler, gateway, transport, session, record, id);
    }

    private static void pump(AgentSessionHandler handler, WebSocketSession transport, MsgType type, Object body) {
        handler.handleTextMessage(
                transport, new TextMessage(CODEC.encode(ProtocolVersion.CURRENT, type, 1, Instant.now(), body)));
    }

    private static AgentStore agents(AgentRecord record) {
        return new AgentStore() {
            @Override
            public void save(AgentRecord agent) {
                throw new UnsupportedOperationException("this test enrolls nothing");
            }

            @Override
            public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
                return Optional.of(record);
            }

            @Override
            public Optional<AgentRecord> findByName(TenantId tenant, String name) {
                return Optional.of(record);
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
            public void markSeen(TenantId tenant, AgentId id, Instant seenAt) {
                // not what these cases ask about
            }

            @Override
            public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {
                throw new UnsupportedOperationException("this test revokes nothing");
            }

            @Override
            public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {
                // This test does not read the advertisement back.
            }

            @Override
            public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
                return false;
            }

            @Override
            public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
                return publicKeyHex.equals(record.publicKey()) ? Optional.of(record) : Optional.empty();
            }
        };
    }
}

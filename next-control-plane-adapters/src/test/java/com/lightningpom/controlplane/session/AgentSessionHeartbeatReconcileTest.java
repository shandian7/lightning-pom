package com.lightningpom.controlplane.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.TransferLedger.State;
import com.lightningpom.core.port.TransferLedger.Transfer;
import com.lightningpom.core.transfer.TransferReconciler;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.credential.SingleUseNonceStore;
import com.lightningpom.protocol.Challenge;
import com.lightningpom.protocol.ChallengeAnswer;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.FileDirection;
import com.lightningpom.protocol.Heartbeat;
import com.lightningpom.protocol.Hello;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import com.lightningpom.tck.support.DirectUnitOfWork;
import java.io.IOException;
import java.security.KeyPair;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * The heartbeat's running-command list has to reach the consumer through the message pump, not only when a
 * caller hands it over directly.
 *
 * <p>This class exists because of a mutation that came back green: removing the pump's reconcile call left
 * both real-session contract cases passing, because they tell their lie through a seam that calls the session
 * directly. The semantics were witnessed and the wiring was not. Here the frames are encoded, decoded and
 * routed by the production path over a handshake this test really performs, so the call site itself is what
 * the assertion is about.
 */
class AgentSessionHeartbeatReconcileTest {

    private static final FrameCodec CODEC = new FrameCodec();

    @Test
    void aHeartbeatArrivingOnTheWireEndsAWaitForACommandItDoesNotName() throws Exception {
        KeyPair pair = Ed25519.generate();
        AgentId id = AgentId.random();
        AgentRecord record = new AgentRecord(
                id,
                TenantId.STANDALONE,
                "wire-reconcile",
                Ed25519.encode(pair.getPublic()).toHex(),
                "1.0.0",
                Instant.now(),
                Instant.now(),
                null);
        List<String> sent = Collections.synchronizedList(new ArrayList<>());
        WebSocketSession transport = mock(WebSocketSession.class);
        doAnswer(call -> {
                    sent.add(((TextMessage) call.getArgument(0)).getPayload());
                    return null;
                })
                .when(transport)
                .sendMessage(any());

        AgentSessionHandler handler = new AgentSessionHandler(
                CODEC,
                storeFor(record),
                new SingleUseNonceStore(),
                15_000,
                new InMemoryAbortStore(),
                new InMemoryRunningMirror(),
                new TransferReconciler(
                        mock(TransferLedger.class), mock(AuditRecorder.class), DirectUnitOfWork.INSTANCE));
        pump(
                handler,
                transport,
                MsgType.HELLO,
                new Hello(
                        ProtocolVersion.CURRENT,
                        "wire-reconcile",
                        Ed25519.encode(pair.getPublic()),
                        "1.0.0",
                        List.of("exec", "heartbeat", "running-commands")));

        DecodedFrame challenge = CODEC.decode(sent.get(sent.size() - 1));
        Challenge asked = CODEC.body(challenge, Challenge.class);
        OpaqueBytes signature = Ed25519.sign(pair.getPrivate(), Ed25519.signingInput(asked.sessionId(), asked.nonce()));
        pump(handler, transport, MsgType.CHALLENGE_ANSWER, new ChallengeAnswer(asked.sessionId(), signature));

        AgentSession session = handler.sessionFor(id).orElseThrow();
        assertTrue(session.isAuthenticated(), "the handshake did not complete, so nothing below is about a beat");
        CompletableFuture<CommandResult> answer = session.stage("c-wire");

        pump(
                handler,
                transport,
                MsgType.HEARTBEAT,
                new Heartbeat(1_000L, ProtocolVersion.CURRENT, List.of(), List.of()));
        pump(
                handler,
                transport,
                MsgType.HEARTBEAT,
                new Heartbeat(2_000L, ProtocolVersion.CURRENT, List.of(), List.of()));

        ExecutionException failure = assertThrows(ExecutionException.class, () -> answer.get(10, TimeUnit.SECONDS));
        assertInstanceOf(
                CommandResultLostException.class,
                failure.getCause(),
                "two beats crossed the real pump and the parked dispatch was never told: " + failure.getCause());
        assertEquals(
                2_000L,
                CODEC.body(CODEC.decode(sent.get(sent.size() - 1)), Heartbeat.class)
                        .uptimeMillis(),
                "the echo still goes back, so the agent's own liveness check is unaffected");
    }

    @Test
    void aHeartbeatCarryingAPublishedTransferClosesTheRowItsDeadDriverLeft() throws Exception {
        KeyPair pair = Ed25519.generate();
        AgentId id = AgentId.random();
        AgentRecord record = record(id, pair, "wire-transfer");
        List<String> sent = Collections.synchronizedList(new ArrayList<>());
        WebSocketSession transport = sendingTransport(sent);

        TransferLedger ledger = mock(TransferLedger.class);
        when(ledger.find(TenantId.STANDALONE, "t-1"))
                .thenReturn(Optional.of(Transfer.beginning(
                        "t-1",
                        TenantId.STANDALONE,
                        id,
                        FileDirection.PUSH,
                        "apps",
                        "a.jar",
                        4096,
                        "a".repeat(64),
                        Instant.now())));
        when(ledger.finished(
                        eq(TenantId.STANDALONE), eq("t-1"), eq(State.COMPLETED), eq(4096L), any(), anyString(), any()))
                .thenReturn(true);
        AuditRecorder audit = mock(AuditRecorder.class);
        AgentSessionHandler handler = new AgentSessionHandler(
                CODEC,
                storeFor(record),
                new SingleUseNonceStore(),
                15_000,
                new InMemoryAbortStore(),
                new InMemoryRunningMirror(),
                new TransferReconciler(ledger, audit, DirectUnitOfWork.INSTANCE));

        handshake(handler, transport, sent, pair, "wire-transfer", List.of("exec", "heartbeat", "transfer-reconcile"));
        pump(
                handler,
                transport,
                MsgType.HEARTBEAT,
                new Heartbeat(1_000L, ProtocolVersion.CURRENT, List.of(), List.of("t-1")));

        verify(ledger)
                .finished(
                        eq(TenantId.STANDALONE), eq("t-1"), eq(State.COMPLETED), eq(4096L), any(), anyString(), any());
        verify(audit)
                .append(argThat(event -> event.action().equals(TransferReconciler.ACTION)
                        && event.actor().equals("agent:" + id)));
    }

    @Test
    void aReportFromAnAgentThatNeverAdvertisedReconcileClosesNothing() throws Exception {
        KeyPair pair = Ed25519.generate();
        AgentId id = AgentId.random();
        AgentRecord record = record(id, pair, "wire-noreconcile");
        List<String> sent = Collections.synchronizedList(new ArrayList<>());
        WebSocketSession transport = sendingTransport(sent);

        TransferLedger ledger = mock(TransferLedger.class);
        // The row exists, so removing the capability gate really would close it: the assertion below can
        // therefore tell "the gate held" from "there was nothing to close".
        when(ledger.find(TenantId.STANDALONE, "t-1"))
                .thenReturn(Optional.of(Transfer.beginning(
                        "t-1",
                        TenantId.STANDALONE,
                        id,
                        FileDirection.PUSH,
                        "apps",
                        "a.jar",
                        4096,
                        "a".repeat(64),
                        Instant.now())));
        AuditRecorder audit = mock(AuditRecorder.class);
        AgentSessionHandler handler = new AgentSessionHandler(
                CODEC,
                storeFor(record),
                new SingleUseNonceStore(),
                15_000,
                new InMemoryAbortStore(),
                new InMemoryRunningMirror(),
                new TransferReconciler(ledger, audit, DirectUnitOfWork.INSTANCE));

        // The agent does not advertise transfer-reconcile, so even a report naming a transfer is not an
        // answer this platform asked for: the gate keeps an old (or non-participating) peer from closing rows.
        handshake(handler, transport, sent, pair, "wire-noreconcile", List.of("exec", "heartbeat"));
        pump(
                handler,
                transport,
                MsgType.HEARTBEAT,
                new Heartbeat(1_000L, ProtocolVersion.CURRENT, List.of(), List.of("t-1")));

        verify(ledger, never()).finished(any(), anyString(), any(), anyLong(), any(), anyString(), any());
        verify(audit, never()).append(any());
    }

    private static AgentRecord record(AgentId id, KeyPair pair, String name) {
        return new AgentRecord(
                id,
                TenantId.STANDALONE,
                name,
                Ed25519.encode(pair.getPublic()).toHex(),
                "1.0.0",
                Instant.now(),
                Instant.now(),
                null);
    }

    private static WebSocketSession sendingTransport(List<String> sent) throws IOException {
        WebSocketSession transport = mock(WebSocketSession.class);
        doAnswer(call -> {
                    sent.add(((TextMessage) call.getArgument(0)).getPayload());
                    return null;
                })
                .when(transport)
                .sendMessage(any());
        return transport;
    }

    /**
     * The advertisement is persisted at the authenticated handshake, not left on the session: the read that
     * needs it may land on an instance that never held this socket. Both directions are asked, because a
     * writer that fired for every handshake would make "never advertised" indistinguishable again.
     */
    @Test
    void aHandshakeThatAdvertisesTheReportPersistsItAndOneThatDoesNotDoesNot() throws Exception {
        for (boolean advertises : new boolean[] {true, false}) {
            KeyPair pair = Ed25519.generate();
            AgentId id = AgentId.random();
            AgentRecord record = new AgentRecord(
                    id,
                    TenantId.STANDALONE,
                    "wire-advert",
                    Ed25519.encode(pair.getPublic()).toHex(),
                    "1.0.0",
                    Instant.now(),
                    Instant.now(),
                    null);
            AtomicBoolean persisted = new AtomicBoolean();
            List<String> sent = Collections.synchronizedList(new ArrayList<>());
            WebSocketSession transport = mock(WebSocketSession.class);
            doAnswer(call -> {
                        sent.add(((TextMessage) call.getArgument(0)).getPayload());
                        return null;
                    })
                    .when(transport)
                    .sendMessage(any());
            AgentSessionHandler handler = new AgentSessionHandler(
                    CODEC,
                    storeFor(record, persisted),
                    new SingleUseNonceStore(),
                    15_000,
                    new InMemoryAbortStore(),
                    new InMemoryRunningMirror(),
                    new TransferReconciler(
                            mock(TransferLedger.class), mock(AuditRecorder.class), DirectUnitOfWork.INSTANCE));

            handshake(
                    handler,
                    transport,
                    sent,
                    pair,
                    "wire-advert",
                    advertises ? List.of("exec", "heartbeat", "running-commands") : List.of("exec", "heartbeat"));

            assertEquals(
                    advertises,
                    persisted.get(),
                    "the persisted advertisement must follow what this handshake actually promised");
        }
    }

    private static void handshake(
            AgentSessionHandler handler,
            WebSocketSession transport,
            List<String> sent,
            KeyPair pair,
            String name,
            List<String> capabilities) {
        pump(
                handler,
                transport,
                MsgType.HELLO,
                new Hello(ProtocolVersion.CURRENT, name, Ed25519.encode(pair.getPublic()), "1.0.0", capabilities));
        DecodedFrame challenge = CODEC.decode(sent.get(sent.size() - 1));
        Challenge asked = CODEC.body(challenge, Challenge.class);
        OpaqueBytes signature = Ed25519.sign(pair.getPrivate(), Ed25519.signingInput(asked.sessionId(), asked.nonce()));
        pump(handler, transport, MsgType.CHALLENGE_ANSWER, new ChallengeAnswer(asked.sessionId(), signature));
    }

    private static void pump(AgentSessionHandler handler, WebSocketSession transport, MsgType type, Object body) {
        handler.handleTextMessage(
                transport, new TextMessage(CODEC.encode(ProtocolVersion.CURRENT, type, 1, Instant.now(), body)));
    }

    /** Only two reads matter here: which agent owns the presented key, and the last-seen write a beat causes. */
    private static AgentStore storeFor(AgentRecord record) {
        return storeFor(record, new AtomicBoolean());
    }

    /** The same double, with the advertisement write captured so the handshake's persistence can be asked. */
    private static AgentStore storeFor(AgentRecord record, AtomicBoolean advertised) {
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
            public void markSeen(TenantId tenant, AgentId id, Instant seenAt) {
                // liveness bookkeeping is not what this class asks about
            }

            @Override
            public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {
                throw new UnsupportedOperationException("this test revokes nothing");
            }

            @Override
            public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {
                advertised.set(true);
            }

            @Override
            public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
                return false;
            }

            @Override
            public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
                return publicKeyHex.equals(record.publicKey()) ? Optional.of(record) : Optional.empty();
            }

            @Override
            public List<AgentRecord> listRunners(TenantId tenant) {
                return List.of();
            }
        };
    }
}

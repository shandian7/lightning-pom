package com.lightningpom.controlplane.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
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
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.transfer.TransferReconciler;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.credential.SingleUseNonceStore;
import com.lightningpom.protocol.Challenge;
import com.lightningpom.protocol.ChallengeAnswer;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.ErrorFrame;
import com.lightningpom.protocol.Hello;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import com.lightningpom.tck.support.DirectUnitOfWork;
import jakarta.websocket.Session;
import java.io.IOException;
import java.security.KeyPair;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.adapter.NativeWebSocketSession;

/**
 * The handshake is the one surface an unauthenticated peer can drive, so its limits are the difference
 * between "a fleet reconnecting" and "a script full of sockets that never answer". Three shapes are
 * refused here: a second HELLO on a connection that already has a challenge, a challenge store with
 * nothing left to hand out, and more handshakes waiting than a fleet could ever owe.
 *
 * <p>Each case asserts the frame that comes back rather than the exception that used to come out: the
 * agent reads errors, and an internal-error teardown would tell it to give up instead of retry.
 */
class AgentSessionHandshakeLimitTest {

    private static final FrameCodec CODEC = new FrameCodec();

    @Test
    void aSecondHelloOnOneConnectionIsRefusedInsteadOfTakingAnotherNonce() throws Exception {
        KeyPair pair = Ed25519.generate();
        AgentRecord record = record(pair, "double-hello");
        List<String> sent = new ArrayList<>();
        WebSocketSession transport = sendingTransport(sent);
        AgentSessionHandler handler = handler(storeFor(record), new SingleUseNonceStore());

        pump(handler, transport, MsgType.HELLO, hello(pair, "double-hello"));
        assertEquals(
                MsgType.CHALLENGE,
                CODEC.decode(sent.get(sent.size() - 1)).type(),
                "the first hello is the ordinary path and must still be answered");

        pump(handler, transport, MsgType.HELLO, hello(pair, "double-hello"));
        DecodedFrame refusal = CODEC.decode(sent.get(sent.size() - 1));
        assertEquals(MsgType.ERROR, refusal.type());
        assertEquals(
                ErrorCode.INVALID_REQUEST, CODEC.body(refusal, ErrorFrame.class).code());
        verify(transport).close(any(CloseStatus.class));
    }

    @Test
    void aSaturatedChallengeStoreAnswersRateLimitedInsteadOfThrowingTheConnectionAway() throws Exception {
        KeyPair pair = Ed25519.generate();
        AgentRecord record = record(pair, "saturated");
        List<String> sent = new ArrayList<>();
        WebSocketSession transport = sendingTransport(sent);
        SingleUseNonceStore nonces = new SingleUseNonceStore();
        // Filled past its ceiling with challenges nobody will redeem; the ceiling itself is the store's
        // own, spelled out here so this test follows it if the number moves.
        Instant at = Instant.now();
        for (int i = 0; i < 10_000; i++) {
            assertNotNull(nonces.issue("filler-" + i, at));
        }
        AgentSessionHandler handler = handler(storeFor(record), nonces);

        pump(handler, transport, MsgType.HELLO, hello(pair, "saturated"));

        DecodedFrame refusal = CODEC.decode(sent.get(sent.size() - 1));
        assertEquals(MsgType.ERROR, refusal.type());
        assertEquals(
                ErrorCode.RATE_LIMITED, CODEC.body(refusal, ErrorFrame.class).code());
    }

    @Test
    void moreHandshakesWaitingThanTheCapAreRefused() throws Exception {
        KeyPair pair = Ed25519.generate();
        AgentRecord record = record(pair, "capped");
        AgentSessionHandler handler = handler(storeFor(record), new SingleUseNonceStore());

        for (int i = 0; i < AgentSessionHandler.MAX_PENDING_HANDSHAKES; i++) {
            List<String> fillerSent = new ArrayList<>();
            WebSocketSession filler = sendingTransport(fillerSent);
            pump(handler, filler, MsgType.HELLO, hello(pair, "capped"));
            assertEquals(
                    MsgType.CHALLENGE,
                    CODEC.decode(fillerSent.get(fillerSent.size() - 1)).type(),
                    "filler " + i + " never got its challenge, so the cap fired early");
        }

        List<String> sent = new ArrayList<>();
        WebSocketSession transport = sendingTransport(sent);
        pump(handler, transport, MsgType.HELLO, hello(pair, "capped"));

        DecodedFrame refusal = CODEC.decode(sent.get(sent.size() - 1));
        assertEquals(MsgType.ERROR, refusal.type());
        assertEquals(
                ErrorCode.RATE_LIMITED, CODEC.body(refusal, ErrorFrame.class).code());
        verify(transport).close(any(CloseStatus.class));
    }

    /**
     * The pending-handshake cap counts HELLOs; a socket that never sends one is invisible to it. This is the cap
     * on what the process actually holds open, and the close hook is the other half: the slot is returned when a
     * connection ends, so the ceiling is a statement about now rather than about how many peers ever dialled.
     */
    @Test
    void aTransportBeyondTheOpenConnectionCeilingIsRefusedAndTheSlotComesBackOnClose() throws Exception {
        AgentSessionHandler handler = handler(mock(AgentStore.class), new SingleUseNonceStore());
        List<WebSocketSession> admitted = new ArrayList<>();
        for (int index = 0; index < AgentSessionHandler.MAX_OPEN_CONNECTIONS; index++) {
            WebSocketSession transport = mock(WebSocketSession.class);
            admitted.add(transport);
            handler.afterConnectionEstablished(transport);
        }

        WebSocketSession overCap = mock(WebSocketSession.class);
        handler.afterConnectionEstablished(overCap);
        verify(overCap).close(CloseStatus.NOT_ACCEPTABLE);

        handler.afterConnectionClosed(admitted.get(0), CloseStatus.NORMAL);
        WebSocketSession replacement = mock(WebSocketSession.class);
        handler.afterConnectionEstablished(replacement);
        verify(replacement, never()).close(any(CloseStatus.class));
    }

    /**
     * The transport-level idle timeout is the only thing that retires a peer which completes its handshake and
     * then simply stops sending: the pending sweep only reaches sessions that never answered. It starts at the
     * handshake window and is widened to three heartbeats (with a floor) once the signature has proven the peer,
     * because a verified agent is expected to keep beating and a beat is what resets the clock.
     */
    @Test
    void anAuthenticatedTransportGetsAnIdleWindowOfThreeHeartbeats() throws Exception {
        KeyPair pair = Ed25519.generate();
        AgentRecord record = record(pair, "idle-window");
        List<String> sent = new ArrayList<>();
        Session nativeSession = mock(Session.class);
        NativeWebSocketSession transport = mock(NativeWebSocketSession.class);
        when(transport.getNativeSession()).thenReturn(nativeSession);
        when(transport.isOpen()).thenReturn(true);
        doAnswer(call -> {
                    sent.add(((TextMessage) call.getArgument(0)).getPayload());
                    return null;
                })
                .when(transport)
                .sendMessage(any());
        AgentSessionHandler handler = handler(storeFor(record), new SingleUseNonceStore());

        handler.afterConnectionEstablished(transport);
        verify(nativeSession).setMaxIdleTimeout(AgentSessionHandler.PRE_AUTH_IDLE_TIMEOUT_MILLIS);

        pump(handler, transport, MsgType.HELLO, hello(pair, "idle-window"));
        Challenge challenge = CODEC.body(CODEC.decode(sent.get(sent.size() - 1)), Challenge.class);
        OpaqueBytes signature =
                Ed25519.sign(pair.getPrivate(), Ed25519.signingInput(challenge.sessionId(), challenge.nonce()));
        pump(handler, transport, MsgType.CHALLENGE_ANSWER, new ChallengeAnswer(challenge.sessionId(), signature));

        assertEquals(
                MsgType.HELLO_ACK,
                CODEC.decode(sent.get(sent.size() - 1)).type(),
                "the handshake still completes with the idle timeout in play");
        // The handler under this test advertises a 15 s heartbeat: three intervals is 45 s, above the 30 s floor,
        // so a healthy beat every interval resets the clock long before the container would close the socket.
        verify(nativeSession).setMaxIdleTimeout(45_000L);
    }

    private static Hello hello(KeyPair pair, String name) {
        return new Hello(
                ProtocolVersion.CURRENT, name, Ed25519.encode(pair.getPublic()), "1.0.0", List.of("exec", "heartbeat"));
    }

    private static AgentRecord record(KeyPair pair, String name) {
        return new AgentRecord(
                AgentId.random(),
                TenantId.STANDALONE,
                name,
                Ed25519.encode(pair.getPublic()).toHex(),
                "1.0.0",
                Instant.now(),
                Instant.now(),
                null);
    }

    private static AgentSessionHandler handler(AgentStore agents, SingleUseNonceStore nonces) {
        return new AgentSessionHandler(
                CODEC,
                agents,
                nonces,
                15_000,
                new InMemoryAbortStore(),
                new InMemoryRunningMirror(),
                new TransferReconciler(
                        mock(TransferLedger.class), mock(AuditRecorder.class), DirectUnitOfWork.INSTANCE));
    }

    private static WebSocketSession sendingTransport(List<String> sent) throws IOException {
        WebSocketSession transport = mock(WebSocketSession.class);
        when(transport.isOpen()).thenReturn(true);
        doAnswer(call -> {
                    sent.add(((TextMessage) call.getArgument(0)).getPayload());
                    return null;
                })
                .when(transport)
                .sendMessage(any());
        return transport;
    }

    private static void pump(AgentSessionHandler handler, WebSocketSession transport, MsgType type, Object body) {
        handler.handleTextMessage(
                transport, new TextMessage(CODEC.encode(ProtocolVersion.CURRENT, type, 1, Instant.now(), body)));
    }

    private static AgentStore storeFor(AgentRecord record) {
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
                // not what this class asks about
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

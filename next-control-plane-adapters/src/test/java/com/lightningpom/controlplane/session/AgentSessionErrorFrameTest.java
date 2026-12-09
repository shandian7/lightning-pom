package com.lightningpom.controlplane.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
import com.lightningpom.protocol.Heartbeat;
import com.lightningpom.protocol.Hello;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import com.lightningpom.tck.support.DirectUnitOfWork;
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

/**
 * An ERROR frame is a refusal of one request, not a verdict on the connection. The witness is the abort
 * race: the agent answers NOT_FOUND when a stop arrives after the command finished, and the control
 * plane used to treat that as "unknown frame type", answer with its own ERROR and close NOT_ACCEPTABLE -
 * taking every in-flight command, transfer and terminal session on that machine down with a race that
 * had already resolved itself.
 */
class AgentSessionErrorFrameTest {

    private static final FrameCodec CODEC = new FrameCodec();

    @Test
    void anAuthenticatedErrorFrameIsLoggedNotAnsweredAndTheSessionKeepsBeating() throws Exception {
        KeyPair pair = Ed25519.generate();
        AgentRecord record = record(pair, "error-bearer");
        List<String> sent = new ArrayList<>();
        WebSocketSession transport = sendingTransport(sent);
        AgentSessionHandler handler = handler(record);

        handshake(handler, transport, sent, pair, record);
        int before = sent.size();

        pump(
                handler,
                transport,
                MsgType.ERROR,
                new ErrorFrame(ErrorCode.NOT_FOUND, "no running command c-late", "c-late"));

        assertEquals(before, sent.size(), "an ERROR is not a request; answering it starts a loop of refusals");
        verify(transport, never()).close(any(CloseStatus.class));
        verify(transport, never()).close();
        assertTrue(
                handler.sessionFor(record.id()).orElseThrow().isAuthenticated(),
                "the session was closed by a refusal of one command");

        pump(
                handler,
                transport,
                MsgType.HEARTBEAT,
                new Heartbeat(1_000L, ProtocolVersion.CURRENT, List.of(), List.of()));
        assertEquals(
                MsgType.HEARTBEAT,
                CODEC.decode(sent.getLast()).type(),
                "the fleet must still be able to beat after the refusal");
    }

    @Test
    void anErrorFrameBeforeAuthenticationIsStillRefused() throws Exception {
        KeyPair pair = Ed25519.generate();
        AgentRecord record = record(pair, "early-error");
        List<String> sent = new ArrayList<>();
        WebSocketSession transport = sendingTransport(sent);
        AgentSessionHandler handler = handler(record);

        pump(handler, transport, MsgType.ERROR, new ErrorFrame(ErrorCode.INVALID_REQUEST, "I cannot hello", null));

        DecodedFrame refusal = CODEC.decode(sent.getLast());
        assertEquals(MsgType.ERROR, refusal.type());
        assertEquals(
                ErrorCode.INVALID_REQUEST, CODEC.body(refusal, ErrorFrame.class).code());
        verify(transport).close(any(CloseStatus.class));
    }

    /**
     * Codes are append-only, so a frame from a newer peer is skipped rather than misread. The machine's other
     * work must not stop because one frame names a message this build has no branch for.
     */
    @Test
    void anUnknownTypeCodeIsSkippedAndTheAuthenticatedSessionKeepsBeating() throws Exception {
        KeyPair pair = Ed25519.generate();
        AgentRecord record = record(pair, "newer-peer");
        List<String> sent = new ArrayList<>();
        WebSocketSession transport = sendingTransport(sent);
        AgentSessionHandler handler = handler(record);

        handshake(handler, transport, sent, pair, record);
        int before = sent.size();

        pumpRaw(
                handler,
                transport,
                "{\"major\":1,\"minor\":0,\"type\":999,\"seq\":7,\"issuedAt\":"
                        + Instant.now().getEpochSecond() + ",\"body\":{}}");

        assertEquals(before, sent.size(), "an unknown code is not answered; there is no request behind it");
        verify(transport, never()).close(any(CloseStatus.class));
        verify(transport, never()).close();
        assertTrue(
                handler.sessionFor(record.id()).orElseThrow().isAuthenticated(),
                "a newer peer's frame closed the session");

        pump(
                handler,
                transport,
                MsgType.HEARTBEAT,
                new Heartbeat(1_000L, ProtocolVersion.CURRENT, List.of(), List.of()));
        assertEquals(MsgType.HEARTBEAT, CODEC.decode(sent.getLast()).type(), "the session no longer beats");
    }

    /**
     * A reply body that cannot become its record is one frame's problem. Dropping the socket would abort every
     * other command, build, transfer and terminal conversation that machine holds, which is far more damage
     * than the one unreadable answer.
     */
    @Test
    void aMalformedReplyBodyIsDroppedWithoutClosingTheSession() throws Exception {
        KeyPair pair = Ed25519.generate();
        AgentRecord record = record(pair, "bad-result");
        List<String> sent = new ArrayList<>();
        WebSocketSession transport = sendingTransport(sent);
        AgentSessionHandler handler = handler(record);

        handshake(handler, transport, sent, pair, record);
        int before = sent.size();

        pump(handler, transport, MsgType.COMMAND_RESULT, List.of("not a command result"));

        assertEquals(before, sent.size(), "a body that cannot be read is not answered");
        verify(transport, never()).close(any(CloseStatus.class));
        verify(transport, never()).close();
        assertTrue(
                handler.sessionFor(record.id()).orElseThrow().isAuthenticated(),
                "one malformed reply closed the whole session");

        pump(
                handler,
                transport,
                MsgType.HEARTBEAT,
                new Heartbeat(1_001L, ProtocolVersion.CURRENT, List.of(), List.of()));
        assertEquals(MsgType.HEARTBEAT, CODEC.decode(sent.getLast()).type());
    }

    /**
     * A malformed envelope is still a protocol violation: there is no type to skip and no request to answer,
     * so the endpoint refuses it the way it always has.
     */
    @Test
    void aMalformedEnvelopeIsStillRefusedWithAnErrorAndAClose() throws Exception {
        KeyPair pair = Ed25519.generate();
        AgentRecord record = record(pair, "bad-envelope");
        List<String> sent = new ArrayList<>();
        WebSocketSession transport = sendingTransport(sent);
        AgentSessionHandler handler = handler(record);

        pumpRaw(handler, transport, "{\"major\":1,\"type\":1}");

        assertEquals(MsgType.ERROR, CODEC.decode(sent.getLast()).type());
        verify(transport).close(any(CloseStatus.class));
    }

    /**
     * The one code 2.0 removed is not skipped: accepting it would leave a command dispatched nowhere.
     */
    @Test
    void theTypeCodeRemovedByProtocolTwoStillClosesTheSession() throws Exception {
        KeyPair pair = Ed25519.generate();
        AgentRecord record = record(pair, "old-protocol");
        List<String> sent = new ArrayList<>();
        WebSocketSession transport = sendingTransport(sent);
        AgentSessionHandler handler = handler(record);

        pumpRaw(
                handler,
                transport,
                "{\"major\":1,\"minor\":0,\"type\":6,\"seq\":1,\"issuedAt\":"
                        + Instant.now().getEpochSecond() + ",\"body\":{}}");

        assertEquals(MsgType.ERROR, CODEC.decode(sent.getLast()).type());
        verify(transport).close(any(CloseStatus.class));
    }

    private static void handshake(
            AgentSessionHandler handler,
            WebSocketSession transport,
            List<String> sent,
            KeyPair pair,
            AgentRecord record)
            throws Exception {
        pump(
                handler,
                transport,
                MsgType.HELLO,
                new Hello(
                        ProtocolVersion.CURRENT,
                        record.name(),
                        Ed25519.encode(pair.getPublic()),
                        "1.0.0",
                        List.of("exec", "heartbeat")));
        DecodedFrame challengeFrame = CODEC.decode(sent.getLast());
        Challenge asked = CODEC.body(challengeFrame, Challenge.class);
        pump(
                handler,
                transport,
                MsgType.CHALLENGE_ANSWER,
                new ChallengeAnswer(
                        asked.sessionId(),
                        Ed25519.sign(pair.getPrivate(), Ed25519.signingInput(asked.sessionId(), asked.nonce()))));
        assertTrue(
                handler.sessionFor(record.id()).orElseThrow().isAuthenticated(),
                "the handshake did not complete, so the test is not about an authenticated session");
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

    private static AgentSessionHandler handler(AgentRecord record) {
        return new AgentSessionHandler(
                CODEC,
                storeFor(record),
                new SingleUseNonceStore(),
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

    private static void pumpRaw(AgentSessionHandler handler, WebSocketSession transport, String payload) {
        handler.handleTextMessage(transport, new TextMessage(payload));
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
            public List<AgentRecord> listRunners(TenantId tenant) {
                return List.of();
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
        };
    }
}

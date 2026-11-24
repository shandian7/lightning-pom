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
                CODEC.decode(sent.get(sent.size() - 1)).type(),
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

        DecodedFrame refusal = CODEC.decode(sent.get(sent.size() - 1));
        assertEquals(MsgType.ERROR, refusal.type());
        assertEquals(
                ErrorCode.INVALID_REQUEST, CODEC.body(refusal, ErrorFrame.class).code());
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
        DecodedFrame challengeFrame = CODEC.decode(sent.get(sent.size() - 1));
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

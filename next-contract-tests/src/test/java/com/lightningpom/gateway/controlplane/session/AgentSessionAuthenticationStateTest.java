/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.gateway.controlplane.session;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.transfer.TransferReconciler;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.credential.SingleUseNonceStore;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.protocol.Challenge;
import com.lightningpom.protocol.ChallengeAnswer;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.Hello;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.session.FrameCodec;
import java.security.KeyPair;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

class AgentSessionAuthenticationStateTest {

    private static final FrameCodec CODEC = new FrameCodec();

    @Test
    void aBadSignatureNeverWritesTrustedState() throws Exception {
        Rig rig = new Rig();
        Challenge challenge = rig.hello();
        verify(rig.agents, never()).markSeen(any(), any(), any());
        verify(rig.agents, never()).activateIfActive(any(), any(), anyLong(), any(), any(), anyBoolean());

        rig.pump(MsgType.CHALLENGE_ANSWER, new ChallengeAnswer(challenge.sessionId(), OpaqueBytes.of(new byte[64])));

        verify(rig.agents, never()).activateIfActive(any(), any(), anyLong(), any(), any(), anyBoolean());
        assertTrue(rig.handler.sessionFor(rig.record.id()).isEmpty());
    }

    @Test
    void revocationBetweenHelloAndAnswerRefusesActivation() throws Exception {
        Rig rig = new Rig();
        when(rig.agents.activateIfActive(any(), any(), anyLong(), any(), any(), anyBoolean()))
                .thenReturn(false);
        Challenge challenge = rig.hello();

        rig.pump(
                MsgType.CHALLENGE_ANSWER,
                new ChallengeAnswer(
                        challenge.sessionId(),
                        Ed25519.sign(
                                rig.pair.getPrivate(),
                                Ed25519.signingInput(challenge.sessionId(), challenge.nonce()))));

        assertTrue(rig.handler.sessionFor(rig.record.id()).isEmpty());
        assertFalse(rig.handler.sessionsForAgent(rig.record.id()).stream().anyMatch(AgentSession::isAuthenticated));
    }

    @Test
    void revocationClosesAHandshakeThatHasNotAnsweredYet() throws Exception {
        Rig rig = new Rig();
        rig.hello();
        assertFalse(rig.handler.sessionsForAgent(rig.record.id()).isEmpty());

        rig.handler.disconnectLocal(rig.record.id(), "revoked");

        assertTrue(rig.handler.sessionsForAgent(rig.record.id()).isEmpty());
        verify(rig.transport).close(any(org.springframework.web.socket.CloseStatus.class));
    }

    @Test
    void closingASessionFailsEveryCommandFutureImmediately() {
        AgentSession session = new AgentSession(CODEC, "closing", rigRecord(), mock(WebSocketSession.class));
        session.markAuthenticated();
        CompletableFuture<CommandResult> answer = session.stage("c-close");

        session.shutdown();

        ExecutionException failure = assertThrows(ExecutionException.class, answer::get);
        assertInstanceOf(AgentUnreachableException.class, failure.getCause());
        assertFalse(session.isAuthenticated());
    }

    private static AgentRecord rigRecord() {
        Instant now = Instant.now();
        return new AgentRecord(AgentId.random(), TenantId.STANDALONE, "state-test", "key", "1.0.0", now, now, null);
    }

    private static final class Rig {
        private final AgentStore agents = mock(AgentStore.class);
        private final KeyPair pair = Ed25519.generate();
        private final AgentRecord record = new AgentRecord(
                AgentId.random(),
                TenantId.STANDALONE,
                "state-test",
                Ed25519.encode(pair.getPublic()).toHex(),
                "1.0.0",
                Instant.now(),
                Instant.now(),
                null);
        private final WebSocketSession transport = mock(WebSocketSession.class);
        private final List<String> sent = new ArrayList<>();
        private final AgentSessionHandler handler;

        private Rig() throws Exception {
            when(agents.findByPublicKey(record.publicKey())).thenReturn(Optional.of(record));
            when(agents.findById(record.tenant(), record.id())).thenReturn(Optional.of(record));
            when(agents.revocationEpoch(record.tenant(), record.id())).thenReturn(0L);
            when(agents.activateIfActive(any(), any(), anyLong(), any(), any(), anyBoolean()))
                    .thenReturn(true);
            when(transport.isOpen()).thenReturn(true);
            doAnswer(call -> {
                        sent.add(((TextMessage) call.getArgument(0)).getPayload());
                        return null;
                    })
                    .when(transport)
                    .sendMessage(any());
            handler = new AgentSessionHandler(
                    CODEC,
                    agents,
                    new SingleUseNonceStore(),
                    15_000,
                    mock(CommandAbortStore.class),
                    mock(RunningCommandStore.class),
                    mock(TransferReconciler.class),
                    ControlPlaneMetrics.unrecorded(),
                    MetricSampleSink.disabled());
        }

        private Challenge hello() throws Exception {
            pump(
                    MsgType.HELLO,
                    new Hello(
                            ProtocolVersion.CURRENT,
                            record.name(),
                            Ed25519.encode(pair.getPublic()),
                            "1.0.0",
                            List.of("exec", "heartbeat")));
            return CODEC.body(CODEC.decode(sent.getLast()), Challenge.class);
        }

        private void pump(MsgType type, Object body) throws Exception {
            handler.handleTextMessage(
                    transport, new TextMessage(CODEC.encode(ProtocolVersion.CURRENT, type, 1, Instant.now(), body)));
        }
    }
}

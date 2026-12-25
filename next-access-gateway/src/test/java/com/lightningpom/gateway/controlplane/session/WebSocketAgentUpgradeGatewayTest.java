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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.protocol.AgentUpgradeApply;
import com.lightningpom.protocol.AgentUpgradeApplyAck;
import com.lightningpom.protocol.AgentUpgradeOffer;
import com.lightningpom.protocol.AgentUpgradeOfferAck;
import com.lightningpom.protocol.AgentUpgradePhase;
import com.lightningpom.protocol.AgentUpgradeReport;
import com.lightningpom.protocol.FileAck;
import com.lightningpom.protocol.FileChunk;
import com.lightningpom.protocol.FileClose;
import com.lightningpom.protocol.FileDirection;
import com.lightningpom.protocol.FileOpen;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.TransferFrame;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * The upgrade gateway's own work over a live session.
 *
 * <p>Three phases on one session, each with its own frame pair and deadline: the offer is acknowledged, the
 * package rides {@code FILE_OPEN}/{@code FILE_CHUNK}/{@code FILE_CLOSE} under the reserved {@code upgrade}
 * root with the whole-package digest at both ends, and the apply is acknowledged separately - an agent that
 * holds the bytes but was never told to swap them has not upgraded. A phase that never answers abandons the
 * stage instead of leaving it half-open.
 */
class WebSocketAgentUpgradeGatewayTest {

    private static final AgentId AGENT = new AgentId(UUID.randomUUID());

    /** Hex-and-dashes only: the protocol rejects anything else as an upgrade id. */
    private static final String UP_ID = UUID.randomUUID().toString();

    private static final AgentRecord RECORD = new AgentRecord(
            AGENT,
            TenantId.STANDALONE,
            "web-01",
            "00".repeat(32),
            "1.0.0",
            Instant.now(),
            Instant.now(),
            null,
            SubjectKind.AGENT);

    @Test
    void theOfferIsSentAndItsAcknowledgementReturned() {
        Recording recording = recording();
        AgentUpgradeOffer offer = offer();
        when(recording.session.stageUpgradeOffer(UP_ID))
                .thenReturn(CompletableFuture.completedFuture(new AgentUpgradeOfferAck(UP_ID, true, "")));

        assertTrue(recording.gateway.offer(RECORD, offer).accepted());
        verify(recording.session).send(eq(MsgType.AGENT_UPGRADE_OFFER), any(AgentUpgradeOffer.class));
    }

    @Test
    void thePackageRidesThreeFramesWithTheReservedRootAtBothEnds() {
        Recording recording = recording();
        when(recording.session.stageUpgradeReport(UP_ID))
                .thenReturn(
                        CompletableFuture.completedFuture(new AgentUpgradeReport(UP_ID, AgentUpgradePhase.STAGED, "")));
        byte[] bytes = "lightningpom-package".getBytes(StandardCharsets.UTF_8);

        recording.gateway.push(RECORD, offer(), bytes);

        ArgumentCaptor<Object> bodies = ArgumentCaptor.forClass(Object.class);
        verify(recording.session, org.mockito.Mockito.times(3)).send(any(MsgType.class), bodies.capture());
        List<Object> frames = bodies.getAllValues();
        assertTrue(frames.get(0) instanceof FileOpen);
        assertEquals(FileDirection.PUSH, ((FileOpen) frames.get(0)).direction());
        assertEquals("upgrade", ((FileOpen) frames.get(0)).rootId());
        assertTrue(frames.get(1) instanceof FileChunk);
        assertTrue(frames.get(2) instanceof FileClose);
    }

    @Test
    void theApplyIsSentAndItsAcknowledgementReturned() {
        Recording recording = recording();
        when(recording.session.stageUpgradeApply(UP_ID))
                .thenReturn(CompletableFuture.completedFuture(new AgentUpgradeApplyAck(UP_ID, true, "")));

        assertTrue(recording.gateway.apply(RECORD, UP_ID).accepted());
        verify(recording.session).send(eq(MsgType.AGENT_UPGRADE_APPLY), any(AgentUpgradeApply.class));
    }

    /**
     * The window, not the loop, is what keeps a large package inside the session's send budget. With one
     * acknowledgement and then a session that ends, a ten-chunk package must stop after the window closes -
     * eight chunks shipped - rather than pushing all ten and losing the socket to its own backlog.
     */
    @Test
    void aPackageStopsWhenTheAcknowledgementWindowCloses() {
        AgentSessionHandler handler = mock(AgentSessionHandler.class);
        AgentSession session = mock(AgentSession.class);
        when(session.isAuthenticated()).thenReturn(true);
        when(session.supportsUpgrade()).thenReturn(true);
        when(handler.sessionFor(AGENT)).thenReturn(Optional.of(session));
        doNothing().when(session).send(any(MsgType.class), any());
        when(session.stageUpgradeReport(UP_ID)).thenReturn(new CompletableFuture<>());

        BlockingQueue<TransferFrame> replies = new LinkedBlockingQueue<>();
        replies.add(new FileAck("upgrade-transfer", 0, 0));
        replies.add(new AgentSession.SessionGone("upgrade-transfer"));
        when(session.transfersFor(anyString())).thenReturn(replies);
        WebSocketAgentUpgradeGateway gateway = new WebSocketAgentUpgradeGateway(
                handler, Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(5));

        // Ten full chunks: the sender may ship the first window, then must wait for an ack it never gets.
        byte[] packageBytes = new byte[FileOpen.MAX_CHUNK_BYTES * 10];
        assertThrows(AgentUnreachableException.class, () -> gateway.push(RECORD, offer(), packageBytes));

        ArgumentCaptor<Object> bodies = ArgumentCaptor.forClass(Object.class);
        verify(session, org.mockito.Mockito.atMost(9)).send(any(MsgType.class), bodies.capture());
        long chunks = bodies.getAllValues().stream()
                .filter(FileChunk.class::isInstance)
                .count();
        assertTrue(chunks <= 8, "the sender must not ship past a closed window, shipped " + chunks);
    }

    @Test
    void noLiveUpgradeSessionRefusesBeforeAnythingIsSent() {
        AgentSessionHandler handler = mock(AgentSessionHandler.class);
        AgentSession session = mock(AgentSession.class);
        when(session.isAuthenticated()).thenReturn(true);
        when(session.supportsUpgrade()).thenReturn(false);
        when(handler.sessionFor(AGENT)).thenReturn(Optional.of(session));
        WebSocketAgentUpgradeGateway gateway = new WebSocketAgentUpgradeGateway(handler);

        assertThrows(AgentUnreachableException.class, () -> gateway.offer(RECORD, offer()));
        verify(session, never()).send(any(), any());
    }

    @Test
    void aPhaseThatNeverAnswersIsAbandonedAndCalledUnreachable() {
        Recording recording = recording(Duration.ofMillis(20), Duration.ofMillis(20), Duration.ofMillis(20));
        when(recording.session.stageUpgradeReport(UP_ID)).thenReturn(new CompletableFuture<>());

        assertThrows(AgentUnreachableException.class, () -> recording.gateway.push(RECORD, offer(), new byte[8]));
        verify(recording.session).abandonUpgrade(UP_ID);
    }

    private static AgentUpgradeOffer offer() {
        return new AgentUpgradeOffer(
                UP_ID,
                UUID.randomUUID().toString(),
                "lightningpom-runner-0.3.0.tar.gz",
                "0.3.0",
                4L,
                OpaqueBytes.of(new byte[32]),
                OpaqueBytes.of(new byte[64]),
                // the protocol carries a SubjectPublicKeyInfo DER, which is 44 bytes for Ed25519
                OpaqueBytes.of(new byte[44]));
    }

    private static Recording recording() {
        return recording(Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(5));
    }

    private static Recording recording(Duration offer, Duration push, Duration apply) {
        return new Recording(offer, push, apply);
    }

    private static final class Recording {
        private final AgentSession session = mock(AgentSession.class);
        private final AgentSessionHandler handler = mock(AgentSessionHandler.class);
        private final WebSocketAgentUpgradeGateway gateway;

        private Recording(Duration offer, Duration push, Duration apply) {
            when(session.isAuthenticated()).thenReturn(true);
            when(session.supportsUpgrade()).thenReturn(true);
            when(handler.sessionFor(AGENT)).thenReturn(Optional.of(session));
            doNothing().when(session).send(any(MsgType.class), any());
            // The package push waits for FILE_ACK to advance its window; this double answers every poll.
            BlockingQueue<TransferFrame> replies = new LinkedBlockingQueue<>();
            for (int index = 0; index < 4_096; index++) {
                replies.add(new FileAck("upgrade-transfer", index, 0));
            }
            when(session.transfersFor(anyString())).thenReturn(replies);
            gateway = new WebSocketAgentUpgradeGateway(handler, offer, push, apply);
        }
    }
}

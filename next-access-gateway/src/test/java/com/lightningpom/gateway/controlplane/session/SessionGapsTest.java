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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.build.BuildListener;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.protocol.BuildEnd;
import com.lightningpom.protocol.BuildLogChunk;
import com.lightningpom.protocol.BuildLogStream;
import com.lightningpom.protocol.FileCancel;
import com.lightningpom.protocol.MsgType;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Two small pieces that were still at zero: the build waiter's terminal bookkeeping and the file-transfer
 * cancel path.
 *
 * <p>The waiter exists so a chunk that raced an end does not reach the listener after it was told the run
 * finished; the transfer control exists so cancelling wakes the local driver and still tells the peer to
 * stop. Both are state machines with a one-way latch, and the latch is what the cases pin down.
 */
class SessionGapsTest {

    private static final AgentId AGENT = new AgentId(UUID.randomUUID());
    private static final String TRANSFER = UUID.randomUUID().toString();
    private static final String SECOND_TRANSFER = UUID.randomUUID().toString();

    @Test
    void theWaiterStopsForwardingOnceTheBuildTerminated() {
        BuildListener listener = mock(BuildListener.class);
        BuildWaiter waiter = new BuildWaiter(listener);
        BuildLogChunk chunk = new BuildLogChunk("req", 1, BuildLogStream.STDOUT, "a");
        BuildLogChunk late = new BuildLogChunk("req", 2, BuildLogStream.STDOUT, "b");

        waiter.chunk(chunk);
        waiter.ended(end(0));
        waiter.chunk(late);

        verify(listener).chunk(chunk);
        verify(listener, never()).chunk(late);
        verify(listener).ended(0, null, false, "sha", "r1", false);
    }

    @Test
    void aSecondEndOrALostAfterItIsIgnored() {
        BuildListener listener = mock(BuildListener.class);
        BuildWaiter waiter = new BuildWaiter(listener);
        waiter.ended(end(0));
        waiter.ended(end(1));
        waiter.lost("socket gone");

        verify(listener).ended(0, null, false, "sha", "r1", false);
        verify(listener, never()).lost(any());
    }

    @Test
    void lostOnlyFiresIfNoTerminalHadAlreadyArrived() {
        BuildListener listener = mock(BuildListener.class);
        BuildWaiter waiter = new BuildWaiter(listener);
        waiter.lost("socket gone");
        waiter.ended(end(0));

        verify(listener).lost("socket gone");
        verify(listener, never())
                .ended(any(Integer.class), any(), any(Boolean.class), any(), any(), any(Boolean.class));
    }

    @Test
    void cancellingWithoutASessionIsFalseAndSendsNothing() {
        AgentSessionHandler handler = mock(AgentSessionHandler.class);
        when(handler.sessionFor(AGENT)).thenReturn(Optional.empty());
        WebSocketFileTransfers transfers = new WebSocketFileTransfers(handler);

        assertFalse(transfers.cancel(record(), TRANSFER, "operator cancelled"));
    }

    @Test
    void aPeerThatDeclinesTheCancelKeepsTheFalseVerdict() {
        AgentSessionHandler handler = mock(AgentSessionHandler.class);
        AgentSession session = session(true);
        when(session.cancelTransfer(TRANSFER, "operator cancelled")).thenReturn(false);
        when(handler.sessionFor(AGENT)).thenReturn(Optional.of(session));
        WebSocketFileTransfers transfers = new WebSocketFileTransfers(handler);

        assertFalse(transfers.cancel(record(), TRANSFER, "operator cancelled"));
        verify(session, never()).send(any(), any());
    }

    @Test
    void aAcceptedCancelIsSentOnTheWireAndADeadSocketBecomesUnreachable() {
        AgentSessionHandler handler = mock(AgentSessionHandler.class);
        AgentSession declining = session(true);
        when(declining.isAuthenticated()).thenReturn(true);
        when(handler.sessionFor(AGENT)).thenReturn(Optional.of(declining));
        WebSocketFileTransfers transfers = new WebSocketFileTransfers(handler);
        when(declining.cancelTransfer(TRANSFER, "operator cancelled")).thenReturn(true);
        doThrow(new UncheckedIOException(new java.io.IOException("closed")))
                .when(declining)
                .send(eq(MsgType.FILE_CANCEL), any(FileCancel.class));

        assertThrows(AgentUnreachableException.class, () -> transfers.cancel(record(), TRANSFER, "operator cancelled"));

        AgentSession accepting = session(true);
        when(handler.sessionFor(AGENT)).thenReturn(Optional.of(accepting));
        doNothing().when(accepting).send(eq(MsgType.FILE_CANCEL), any(FileCancel.class));
        when(accepting.cancelTransfer(SECOND_TRANSFER, "stop")).thenReturn(true);

        assertTrue(transfers.cancel(record(), SECOND_TRANSFER, "stop"));
        verify(accepting).send(eq(MsgType.FILE_CANCEL), any(FileCancel.class));
    }

    private static BuildEnd end(int exitCode) {
        BuildEnd end = mock(BuildEnd.class);
        when(end.exitCode()).thenReturn(exitCode);
        when(end.failed()).thenReturn(null);
        when(end.logTruncated()).thenReturn(false);
        when(end.commitSha()).thenReturn("sha");
        when(end.sourceRevision()).thenReturn("r1");
        when(end.skipped()).thenReturn(false);
        return end;
    }

    private static AgentSession session(boolean authenticated) {
        AgentSession session = mock(AgentSession.class);
        when(session.isAuthenticated()).thenReturn(authenticated);
        return session;
    }

    private static AgentRecord record() {
        return new AgentRecord(
                AGENT,
                TenantId.STANDALONE,
                "web-01",
                "00".repeat(32),
                "1.0.0",
                Instant.now(),
                Instant.now(),
                null,
                SubjectKind.AGENT);
    }
}

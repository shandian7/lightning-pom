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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.protocol.DockerLogCancel;
import com.lightningpom.protocol.DockerLogChunk;
import com.lightningpom.protocol.DockerLogClose;
import com.lightningpom.protocol.DockerLogCloseReason;
import com.lightningpom.protocol.DockerLogOpen;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * The platform half of container logs: the open frame, the request-id correlation, the handle's cancel, and the
 * ways a stream ends without the agent saying so.
 *
 * <p>The listener is where a half-wired stream would fail silently - an agent can send every chunk and the
 * operator still sees nothing - so every terminal is asserted through the listener, not through the map the
 * session happens to hold.
 */
class WebSocketDockerGatewayLogTest {

    private static final FrameCodec CODEC = new FrameCodec();
    private static final AgentId AGENT_ID = new AgentId(UUID.randomUUID());
    private static final AgentRecord AGENT = new AgentRecord(
            AGENT_ID, TenantId.STANDALONE, "docker-box", "00".repeat(32), "1.0.0", Instant.now(), Instant.now(), null);

    @Test
    void theOpenFrameCarriesTheRequestAndChunksReachTheListenerInOrder() throws Exception {
        Rig rig = new Rig(List.of("docker"));
        RecordingListener listener = new RecordingListener();

        DockerLogStream stream = rig.gateway.openLogs(AGENT, "web-1", 250, false, listener);

        DockerLogOpen open = CODEC.body(rig.await(MsgType.DOCKER_LOG_OPEN), DockerLogOpen.class);
        assertEquals("web-1", open.containerId(), "the machine must be asked for the container the caller named");
        assertEquals(250, open.tail());
        assertFalse(open.follow());
        assertNotNull(open.requestId(), "the control plane owns the request id the answers are correlated by");

        rig.session.deliverDockerLogChunk(new DockerLogChunk(open.requestId(), 1, "one\n"));
        rig.session.deliverDockerLogChunk(new DockerLogChunk(open.requestId(), 2, "two\n"));
        rig.session.deliverDockerLogClose(new DockerLogClose(open.requestId(), DockerLogCloseReason.COMPLETED));

        assertEquals(List.of("one\n", "two\n"), listener.chunks);
        assertEquals(DockerLogCloseReason.COMPLETED, listener.closed.get(5, TimeUnit.SECONDS));
        assertEquals(0, listener.failedCount(), "a completed stream is not a failure");

        stream.close();
        assertEquals(0, rig.count(MsgType.DOCKER_LOG_CANCEL), "closing an already finished stream sends nothing");
    }

    @Test
    void aFailureEndsTheStreamWithTheMachinesReason() throws Exception {
        Rig rig = new Rig(List.of("docker"));
        RecordingListener listener = new RecordingListener();
        DockerLogStream stream = rig.gateway.openLogs(AGENT, "web-1", 10, true, listener);
        String requestId = openRequestId(rig);

        rig.session.failDocker(requestId, "BUSY");

        assertEquals("BUSY", listener.failed.get(5, TimeUnit.SECONDS));
        assertFalse(listener.closed.isDone(), "a refused open never becomes a completed stream");
        stream.close();
        assertEquals(0, rig.count(MsgType.DOCKER_LOG_CANCEL), "the failure already ended the stream");
    }

    @Test
    void closingTheHandleSendsCancelAndSilencesTheListener() throws Exception {
        Rig rig = new Rig(List.of("docker"));
        RecordingListener listener = new RecordingListener();
        DockerLogStream stream = rig.gateway.openLogs(AGENT, "web-1", 10, true, listener);
        String requestId = openRequestId(rig);

        stream.close();

        DockerLogCancel cancel = CODEC.body(rig.await(MsgType.DOCKER_LOG_CANCEL), DockerLogCancel.class);
        assertEquals(requestId, cancel.requestId(), "the machine is told to stop the exact stream the caller closed");

        rig.session.deliverDockerLogChunk(new DockerLogChunk(requestId, 1, "too late"));
        rig.session.deliverDockerLogClose(new DockerLogClose(requestId, DockerLogCloseReason.COMPLETED));
        assertTrue(listener.chunks.isEmpty(), "a cancelled stream may not deliver a chunk after the close");
        assertFalse(listener.closed.isDone(), "the caller closed it; the agent's late close is not news");
        assertFalse(listener.failed.isDone());

        stream.close();
        assertEquals(1, rig.count(MsgType.DOCKER_LOG_CANCEL), "close is idempotent: one cancel for one stream");
    }

    @Test
    void anAgentWithoutDockerIsRefusedBeforeAnyFrameIsSent() {
        Rig rig = new Rig(List.of("exec"));
        RecordingListener listener = new RecordingListener();

        DockerRejectedException refused = assertThrows(
                DockerRejectedException.class, () -> rig.gateway.openLogs(AGENT, "web-1", 10, false, listener));

        assertEquals(DockerRejectedException.Reason.NOT_SUPPORTED, refused.reason());
        assertTrue(rig.sent.isEmpty(), "nothing may be sent to an agent that never advertised docker: " + rig.sent);
        assertTrue(listener.chunks.isEmpty());
        assertFalse(listener.closed.isDone());
        assertFalse(listener.failed.isDone());
    }

    @Test
    void aClosedSessionEndsTheStreamWithSessionGone() throws Exception {
        Rig rig = new Rig(List.of("docker"));
        RecordingListener listener = new RecordingListener();
        rig.gateway.openLogs(AGENT, "web-1", 10, true, listener);
        String requestId = openRequestId(rig);

        rig.session.abandonDocker();

        assertEquals("SESSION_GONE", listener.failed.get(5, TimeUnit.SECONDS));
        rig.session.deliverDockerLogChunk(new DockerLogChunk(requestId, 1, "after the socket"));
        assertTrue(listener.chunks.isEmpty(), "a session that ended has no chunks left to deliver");
    }

    @Test
    void aSnapshotExpiresOnItsOwnDeadlineAndCancelsTheMachine() throws Exception {
        Rig rig = new Rig(List.of("docker"), 100);
        RecordingListener listener = new RecordingListener();
        DockerLogStream stream = rig.gateway.openLogs(AGENT, "web-1", 10, false, listener);
        String requestId = openRequestId(rig);

        assertEquals("TIMED_OUT", listener.failed.get(5, TimeUnit.SECONDS));
        DockerLogCancel cancel = CODEC.body(rig.await(MsgType.DOCKER_LOG_CANCEL), DockerLogCancel.class);
        assertEquals(requestId, cancel.requestId(), "a timed-out snapshot stops the engine work it no longer reads");

        stream.close();
        assertEquals(1, rig.count(MsgType.DOCKER_LOG_CANCEL), "the timeout already closed the stream");
    }

    @Test
    void aFollowedStreamGetsNoSnapshotDeadline() throws Exception {
        Rig rig = new Rig(List.of("docker"), 100);
        RecordingListener listener = new RecordingListener();
        DockerLogStream stream = rig.gateway.openLogs(AGENT, "web-1", 10, true, listener);
        openRequestId(rig);

        Thread.sleep(300);
        assertFalse(listener.failed.isDone(), "a quiet followed stream is healthy, not expired");
        assertFalse(listener.closed.isDone());
        assertTrue(listener.chunks.isEmpty(), "nothing was delivered, so nothing should have been invented");

        stream.close();
        rig.await(MsgType.DOCKER_LOG_CANCEL);
    }

    @Test
    void anUnknownMachineIsUnreachableBeforeAnyFrameIsSent() {
        WebSocketDockerGateway gateway = new WebSocketDockerGateway(id -> Optional.empty());
        RecordingListener listener = new RecordingListener();

        assertThrows(AgentUnreachableException.class, () -> gateway.openLogs(AGENT, "web-1", 10, false, listener));
    }

    private static String openRequestId(Rig rig) {
        return CODEC.body(rig.await(MsgType.DOCKER_LOG_OPEN), DockerLogOpen.class)
                .requestId();
    }

    /** One session on a transport this test reads, and the gateway wired to it. */
    private static final class Rig {

        private final List<String> sent = new CopyOnWriteArrayList<>();
        private final AgentSession session;
        private final WebSocketDockerGateway gateway;

        Rig(List<String> capabilities) {
            this(capabilities, WebSocketDockerGateway.SNAPSHOT_LOG_TIMEOUT_MILLIS);
        }

        Rig(List<String> capabilities, long snapshotTimeoutMillis) {
            WebSocketSession transport = mock(WebSocketSession.class);
            when(transport.isOpen()).thenReturn(true);
            when(transport.getId()).thenReturn("t-" + UUID.randomUUID());
            when(transport.getTextMessageSizeLimit()).thenReturn(8_192);
            try {
                doAnswer(invocation -> {
                            sent.add(((TextMessage) invocation.getArgument(0)).getPayload());
                            return null;
                        })
                        .when(transport)
                        .sendMessage(any());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            session = new AgentSession(CODEC, "s-1", AGENT, transport);
            session.markAuthenticated();
            session.advertise(capabilities);
            gateway = new WebSocketDockerGateway(id -> Optional.of(session), snapshotTimeoutMillis);
        }

        DecodedFrame await(MsgType wanted) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) {
                for (String frame : sent) {
                    DecodedFrame decoded = CODEC.decode(frame);
                    if (decoded.type() == wanted) {
                        return decoded;
                    }
                }
                Thread.onSpinWait();
            }
            throw new AssertionError("no " + wanted + " was sent within 5s; sent=" + sent);
        }

        long count(MsgType type) {
            long count = 0;
            for (String frame : sent) {
                if (CODEC.decode(frame).type() == type) {
                    count++;
                }
            }
            return count;
        }
    }

    private static final class RecordingListener implements DockerLogListener {

        private final List<String> chunks = new CopyOnWriteArrayList<>();
        private final CompletableFuture<DockerLogCloseReason> closed = new CompletableFuture<>();
        private final CompletableFuture<String> failed = new CompletableFuture<>();

        @Override
        public void chunk(String text) {
            chunks.add(text);
        }

        @Override
        public void closed(DockerLogCloseReason reason) {
            closed.complete(reason);
        }

        @Override
        public void failed(String reason) {
            failed.complete(reason);
        }

        int failedCount() {
            return failed.isDone() ? 1 : 0;
        }
    }
}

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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.protocol.DockerLogChunk;
import com.lightningpom.protocol.DockerLogClose;
import com.lightningpom.protocol.DockerLogCloseReason;
import com.lightningpom.session.FrameCodec;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.WebSocketSession;

/**
 * The session's side of a log stream: request-id routing, the one terminal, and what happens when the socket dies.
 *
 * <p>These streams are not futures, so a regression here is not a broken await - it is a listener that never
 * hears the end and a map that keeps the request id. Each test therefore reads the listener, not the map.
 */
class AgentSessionDockerLogTest {

    private static final Instant NOW = Instant.parse("2026-11-13T10:00:00Z");

    @Test
    void chunksArriveInOrderAndTheCloseIsDeliveredOnce() {
        AgentSession session = session();
        RecordingListener listener = new RecordingListener();
        session.stageDockerLog("r-1", listener);

        session.deliverDockerLogChunk(new DockerLogChunk("r-1", 1, "one\n"));
        session.deliverDockerLogChunk(new DockerLogChunk("r-1", 2, "two\n"));
        session.deliverDockerLogClose(new DockerLogClose("r-1", DockerLogCloseReason.COMPLETED));

        assertEquals(List.of("one\n", "two\n"), listener.chunks);
        assertEquals(DockerLogCloseReason.COMPLETED, listener.closed.join());
        assertFalse(listener.failed.isDone(), "one stream has one terminal");

        session.deliverDockerLogChunk(new DockerLogChunk("r-1", 3, "too late"));
        session.deliverDockerLogClose(new DockerLogClose("r-1", DockerLogCloseReason.CANCELLED));
        assertEquals(2, listener.chunks.size(), "a closed stream's late chunk is dropped");
        assertEquals(DockerLogCloseReason.COMPLETED, listener.closed.join(), "and its late close changes nothing");
    }

    @Test
    void aFailedFrameEndsTheStreamWithTheMachinesReason() {
        AgentSession session = session();
        RecordingListener listener = new RecordingListener();
        session.stageDockerLog("r-1", listener);

        session.failDocker("r-1", "BUSY");

        assertEquals("BUSY", listener.failed.join());
        assertFalse(listener.closed.isDone());
    }

    @Test
    void aClosedSessionFailsEveryLogWaiterWithSessionGone() {
        AgentSession session = session();
        RecordingListener first = new RecordingListener();
        RecordingListener second = new RecordingListener();
        session.stageDockerLog("r-1", first);
        session.stageDockerLog("r-2", second);

        session.abandonDocker();

        assertEquals("SESSION_GONE", first.failed.join());
        assertEquals("SESSION_GONE", second.failed.join());
        session.deliverDockerLogChunk(new DockerLogChunk("r-1", 1, "after the socket"));
        assertTrue(first.chunks.isEmpty());
    }

    @Test
    void closingOneStreamLeavesTheOtherAlone() {
        AgentSession session = session();
        RecordingListener first = new RecordingListener();
        RecordingListener second = new RecordingListener();
        session.stageDockerLog("r-1", first);
        session.stageDockerLog("r-2", second);

        session.deliverDockerLogClose(new DockerLogClose("r-1", DockerLogCloseReason.COMPLETED));
        session.deliverDockerLogChunk(new DockerLogChunk("r-2", 1, "still reading"));

        assertEquals(DockerLogCloseReason.COMPLETED, first.closed.join());
        assertEquals(List.of("still reading"), second.chunks);
        assertFalse(second.closed.isDone());
    }

    @Test
    void abandoningOneStreamAnswersNobody() {
        AgentSession session = session();
        RecordingListener listener = new RecordingListener();
        session.stageDockerLog("r-1", listener);

        session.abandonDockerLog("r-1");

        session.deliverDockerLogChunk(new DockerLogChunk("r-1", 1, "late"));
        session.deliverDockerLogClose(new DockerLogClose("r-1", DockerLogCloseReason.COMPLETED));
        assertTrue(listener.chunks.isEmpty());
        assertFalse(listener.closed.isDone());
        assertFalse(listener.failed.isDone(), "the caller closed the handle; the session invents no terminal");
    }

    @Test
    void failDockerStillEndsTheOtherWaiterMaps() {
        AgentSession session = session();
        CompletableFuture<AgentSession.DockerListAnswer> list = session.stageDocker("same-id");

        session.failDocker("same-id", "ENGINE_UNAVAILABLE");

        assertTrue(list.isCompletedExceptionally(), "the log branch must not swallow a failure meant for a listing");
    }

    private static AgentSession session() {
        return new AgentSession(new FrameCodec(), "session-1", agent(), mock(WebSocketSession.class));
    }

    private static AgentRecord agent() {
        return new AgentRecord(
                new AgentId(UUID.fromString("00000000-0000-0000-0000-0000000000d2")),
                TenantId.STANDALONE,
                "docker-box",
                "00".repeat(32),
                "1.0.0",
                NOW,
                NOW,
                null);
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
    }
}

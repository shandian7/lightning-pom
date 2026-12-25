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
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.protocol.DockerExecExit;
import com.lightningpom.protocol.DockerExecOutput;
import com.lightningpom.protocol.DockerExecStream;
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
 * The session's side of an interactive exec: request-id routing, the one terminal, and what happens when the
 * socket dies.
 *
 * <p>An exec session is not a future either, so a regression here is a terminal that never hears the process
 * ended and a map that keeps the control plane's request id. Each test reads the listener, and the last one
 * stages a log stream under the same kind of id to prove the two conversations do not share a map.
 */
class AgentSessionExecTest {

    private static final Instant NOW = Instant.parse("2026-11-13T10:00:00Z");

    @Test
    void outputArrivesInOrderAndTheExitIsDeliveredOnce() {
        AgentSession session = session();
        RecordingExec listener = new RecordingExec();
        session.stageDockerExec("r-1", listener);

        session.deliverDockerExecOutput(new DockerExecOutput("r-1", DockerExecStream.STDOUT, "one\n"));
        session.deliverDockerExecOutput(new DockerExecOutput("r-1", DockerExecStream.STDERR, "two\n"));
        session.deliverDockerExecExit(new DockerExecExit("r-1", 3));

        assertEquals(List.of("STDOUT:one\n", "STDERR:two\n"), listener.output);
        assertEquals(3, listener.exit.join());
        assertFalse(listener.failed.isDone(), "one session has one terminal");

        session.deliverDockerExecOutput(new DockerExecOutput("r-1", DockerExecStream.STDOUT, "too late"));
        session.deliverDockerExecExit(new DockerExecExit("r-1", 9));
        assertEquals(2, listener.output.size(), "an ended session's late output is dropped");
        assertEquals(3, listener.exit.join(), "and its late exit changes nothing");
    }

    @Test
    void aFailedFrameEndsTheSessionWithTheMachinesReason() {
        AgentSession session = session();
        RecordingExec listener = new RecordingExec();
        session.stageDockerExec("r-1", listener);

        session.failDocker("r-1", "BUSY");

        assertEquals("BUSY", listener.failed.join());
        assertFalse(listener.exit.isDone());
    }

    @Test
    void aClosedSessionFailsEveryExecWaiterWithSessionGone() {
        AgentSession session = session();
        RecordingExec first = new RecordingExec();
        RecordingExec second = new RecordingExec();
        session.stageDockerExec("r-1", first);
        session.stageDockerExec("r-2", second);

        session.abandonDocker();

        assertEquals("SESSION_GONE", first.failed.join());
        assertEquals("SESSION_GONE", second.failed.join());
        session.deliverDockerExecOutput(new DockerExecOutput("r-1", DockerExecStream.STDOUT, "after the socket"));
        assertTrue(first.output.isEmpty());
    }

    @Test
    void closingOneSessionLeavesTheOtherAlone() {
        AgentSession session = session();
        RecordingExec first = new RecordingExec();
        RecordingExec second = new RecordingExec();
        session.stageDockerExec("r-1", first);
        session.stageDockerExec("r-2", second);

        session.deliverDockerExecExit(new DockerExecExit("r-1", 0));
        session.deliverDockerExecOutput(new DockerExecOutput("r-2", DockerExecStream.STDOUT, "still reading"));

        assertEquals(0, first.exit.join());
        assertEquals(List.of("STDOUT:still reading"), second.output);
        assertFalse(second.exit.isDone());
    }

    @Test
    void abandoningOneSessionAnswersNobody() {
        AgentSession session = session();
        RecordingExec listener = new RecordingExec();
        session.stageDockerExec("r-1", listener);

        session.abandonDockerExec("r-1");

        session.deliverDockerExecOutput(new DockerExecOutput("r-1", DockerExecStream.STDOUT, "late"));
        session.deliverDockerExecExit(new DockerExecExit("r-1", 0));
        assertTrue(listener.output.isEmpty());
        assertFalse(listener.exit.isDone());
        assertFalse(listener.failed.isDone(), "the caller closed the handle; the session invents no terminal");
    }

    @Test
    void theExecAndLogMapsAreSeparateConversations() {
        AgentSession session = session();
        RecordingExec exec = new RecordingExec();
        RecordingLog log = new RecordingLog();
        session.stageDockerExec("r-1", exec);
        session.stageDockerLog("r-1", log);

        session.deliverDockerExecOutput(new DockerExecOutput("r-1", DockerExecStream.STDOUT, "terminal"));
        session.deliverDockerLogChunk(new DockerLogChunk("r-1", 1, "drawer"));

        assertEquals(List.of("STDOUT:terminal"), exec.output);
        assertEquals(List.of("drawer"), log.chunks, "a shared request id must not deliver output to the log listener");
        session.deliverDockerExecExit(new DockerExecExit("r-1", 0));
        session.deliverDockerLogClose(new DockerLogClose("r-1", DockerLogCloseReason.COMPLETED));
        assertEquals(0, exec.exit.join());
        assertEquals(DockerLogCloseReason.COMPLETED, log.closed.join());
    }

    private static AgentSession session() {
        return new AgentSession(new FrameCodec(), "session-1", agent(), mock(WebSocketSession.class));
    }

    private static AgentRecord agent() {
        return new AgentRecord(
                new AgentId(UUID.fromString("00000000-0000-0000-0000-0000000000e2")),
                TenantId.STANDALONE,
                "docker-box",
                "00".repeat(32),
                "1.0.0",
                NOW,
                NOW,
                null);
    }

    private static final class RecordingExec implements DockerExecListener {

        private final List<String> output = new CopyOnWriteArrayList<>();
        private final CompletableFuture<Integer> exit = new CompletableFuture<>();
        private final CompletableFuture<String> failed = new CompletableFuture<>();

        @Override
        public void output(DockerExecStream stream, String text) {
            output.add(stream + ":" + text);
        }

        @Override
        public void exit(int exitCode) {
            exit.complete(exitCode);
        }

        @Override
        public void failed(String reason) {
            failed.complete(reason);
        }
    }

    private static final class RecordingLog implements DockerLogListener {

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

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
import com.lightningpom.core.port.DockerExec;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.protocol.DockerExecCancel;
import com.lightningpom.protocol.DockerExecClose;
import com.lightningpom.protocol.DockerExecExit;
import com.lightningpom.protocol.DockerExecInput;
import com.lightningpom.protocol.DockerExecOpen;
import com.lightningpom.protocol.DockerExecOutput;
import com.lightningpom.protocol.DockerExecStream;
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
 * The platform half of interactive exec: the open frame, request-id correlation, stdin and its close, the exit,
 * and the ways a session ends without the agent saying so.
 *
 * <p>The listener is where a half-wired session fails silently - the machine can run the process and the operator
 * still sees nothing - so every outcome is asserted through the listener, not through the map the session
 * happens to hold.
 */
class WebSocketDockerGatewayExecTest {

    private static final FrameCodec CODEC = new FrameCodec();
    private static final AgentId AGENT_ID = new AgentId(UUID.randomUUID());
    private static final AgentRecord AGENT = new AgentRecord(
            AGENT_ID, TenantId.STANDALONE, "docker-box", "00".repeat(32), "1.0.0", Instant.now(), Instant.now(), null);

    @Test
    void theOpenFrameCarriesTheRequestAndOutputReachesTheListenerInOrder() throws Exception {
        Rig rig = new Rig(List.of("docker"));
        RecordingListener listener = new RecordingListener();

        DockerExec exec = rig.gateway.openExec(AGENT, "web-1", List.of("sh", "-c", "echo hi"), "root", listener);

        DockerExecOpen open = CODEC.body(rig.await(MsgType.DOCKER_EXEC_OPEN), DockerExecOpen.class);
        assertEquals("web-1", open.containerId(), "the machine must be asked for the container the caller named");
        assertEquals(List.of("sh", "-c", "echo hi"), open.command(), "argv arrives as the caller sent it");
        assertEquals("root", open.user());
        assertNotNull(open.requestId(), "the control plane owns the request id the answers are correlated by");

        rig.session.deliverDockerExecOutput(new DockerExecOutput(open.requestId(), DockerExecStream.STDOUT, "one\n"));
        rig.session.deliverDockerExecOutput(new DockerExecOutput(open.requestId(), DockerExecStream.STDERR, "two\n"));
        rig.session.deliverDockerExecExit(new DockerExecExit(open.requestId(), 7));

        assertEquals(List.of("STDOUT:one\n", "STDERR:two\n"), listener.output);
        assertEquals(7, listener.exit.get(5, TimeUnit.SECONDS));
        assertFalse(listener.failed.isDone(), "a normal exit is not a failure");

        exec.close();
        assertEquals(0, rig.count(MsgType.DOCKER_EXEC_CANCEL), "closing an already finished session sends nothing");
    }

    @Test
    void inputAndCloseInputBecomeFramesForTheSameRequest() throws Exception {
        Rig rig = new Rig(List.of("docker"));
        RecordingListener listener = new RecordingListener();
        DockerExec exec = rig.gateway.openExec(AGENT, "web-1", List.of("sh"), null, listener);
        String requestId = openRequestId(rig);

        exec.input("ls\n");
        exec.closeInput();

        DockerExecInput input = CODEC.body(rig.await(MsgType.DOCKER_EXEC_INPUT), DockerExecInput.class);
        DockerExecClose close = CODEC.body(rig.await(MsgType.DOCKER_EXEC_CLOSE), DockerExecClose.class);
        assertEquals(requestId, input.requestId(), "stdin must reach the process this handle owns");
        assertEquals("ls\n", input.text());
        assertEquals(requestId, close.requestId(), "end-of-input is not the end of the process, and names it too");

        exec.close();
        DockerExecCancel cancel = CODEC.body(rig.await(MsgType.DOCKER_EXEC_CANCEL), DockerExecCancel.class);
        assertEquals(requestId, cancel.requestId(), "the machine is told to stop the exact process the caller closed");
    }

    @Test
    void aFailureEndsTheSessionWithTheMachinesReason() throws Exception {
        Rig rig = new Rig(List.of("docker"));
        RecordingListener listener = new RecordingListener();
        DockerExec exec = rig.gateway.openExec(AGENT, "web-1", List.of("sh"), null, listener);
        String requestId = openRequestId(rig);

        rig.session.failDocker(requestId, "BUSY");

        assertEquals("BUSY", listener.failed.get(5, TimeUnit.SECONDS));
        assertFalse(listener.exit.isDone(), "a refused open never becomes an exit");
        exec.close();
        assertEquals(0, rig.count(MsgType.DOCKER_EXEC_CANCEL), "the failure already ended the session");
    }

    @Test
    void closingTheHandleSendsCancelAndSilencesTheListener() throws Exception {
        Rig rig = new Rig(List.of("docker"));
        RecordingListener listener = new RecordingListener();
        DockerExec exec = rig.gateway.openExec(AGENT, "web-1", List.of("sh"), null, listener);
        String requestId = openRequestId(rig);

        exec.close();

        DockerExecCancel cancel = CODEC.body(rig.await(MsgType.DOCKER_EXEC_CANCEL), DockerExecCancel.class);
        assertEquals(requestId, cancel.requestId());

        rig.session.deliverDockerExecOutput(new DockerExecOutput(requestId, DockerExecStream.STDOUT, "too late"));
        rig.session.deliverDockerExecExit(new DockerExecExit(requestId, 0));
        assertTrue(listener.output.isEmpty(), "a cancelled session may not deliver output after the close");
        assertFalse(listener.exit.isDone(), "the caller closed it; the agent's late exit is not news");
        assertFalse(listener.failed.isDone());

        exec.close();
        assertEquals(1, rig.count(MsgType.DOCKER_EXEC_CANCEL), "close is idempotent: one cancel for one session");
    }

    @Test
    void inputAfterTheSessionEndedSendsNothing() throws Exception {
        Rig rig = new Rig(List.of("docker"));
        RecordingListener listener = new RecordingListener();
        DockerExec exec = rig.gateway.openExec(AGENT, "web-1", List.of("sh"), null, listener);
        String requestId = openRequestId(rig);
        rig.session.deliverDockerExecExit(new DockerExecExit(requestId, 0));
        assertEquals(0, listener.exit.get(5, TimeUnit.SECONDS));

        exec.input("too late");
        exec.closeInput();

        assertEquals(0, rig.count(MsgType.DOCKER_EXEC_INPUT), "stdin for an ended process must not be sent");
        assertEquals(0, rig.count(MsgType.DOCKER_EXEC_CLOSE));
    }

    @Test
    void anAgentWithoutDockerIsRefusedBeforeAnyFrameIsSent() {
        Rig rig = new Rig(List.of("exec"));
        RecordingListener listener = new RecordingListener();

        DockerRejectedException refused = assertThrows(
                DockerRejectedException.class,
                () -> rig.gateway.openExec(AGENT, "web-1", List.of("sh"), null, listener));

        assertEquals(DockerRejectedException.Reason.NOT_SUPPORTED, refused.reason());
        assertTrue(rig.sent.isEmpty(), "nothing may be sent to an agent that never advertised docker: " + rig.sent);
        assertTrue(listener.output.isEmpty());
        assertFalse(listener.exit.isDone());
        assertFalse(listener.failed.isDone());
    }

    @Test
    void aRequestTheRecordRefusesSendsNoFrame() {
        Rig rig = new Rig(List.of("docker"));
        RecordingListener listener = new RecordingListener();

        assertThrows(
                IllegalArgumentException.class, () -> rig.gateway.openExec(AGENT, "web-1", List.of(), null, listener));

        assertTrue(rig.sent.isEmpty(), "a bad argv is the caller's mistake, not a frame for the machine");
    }

    @Test
    void aClosedSessionEndsTheSessionWithSessionGone() throws Exception {
        Rig rig = new Rig(List.of("docker"));
        RecordingListener listener = new RecordingListener();
        DockerExec exec = rig.gateway.openExec(AGENT, "web-1", List.of("sh"), null, listener);
        String requestId = openRequestId(rig);

        rig.session.abandonDocker();

        assertEquals("SESSION_GONE", listener.failed.get(5, TimeUnit.SECONDS));
        rig.session.deliverDockerExecOutput(new DockerExecOutput(requestId, DockerExecStream.STDOUT, "after"));
        assertTrue(listener.output.isEmpty(), "a session that ended has no output left to deliver");

        exec.input("after");
        assertEquals(0, rig.count(MsgType.DOCKER_EXEC_INPUT), "a closed session carries no further stdin");
    }

    @Test
    void anUnknownMachineIsUnreachableBeforeAnyFrameIsSent() {
        WebSocketDockerGateway gateway = new WebSocketDockerGateway(id -> Optional.empty());
        RecordingListener listener = new RecordingListener();

        assertThrows(
                AgentUnreachableException.class, () -> gateway.openExec(AGENT, "web-1", List.of("sh"), null, listener));
    }

    private static String openRequestId(Rig rig) {
        return CODEC.body(rig.await(MsgType.DOCKER_EXEC_OPEN), DockerExecOpen.class)
                .requestId();
    }

    /** One session on a transport this test reads, and the gateway wired to it. */
    private static final class Rig {

        private final List<String> sent = new CopyOnWriteArrayList<>();
        private final AgentSession session;
        private final WebSocketDockerGateway gateway;

        Rig(List<String> capabilities) {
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
            gateway = new WebSocketDockerGateway(id -> Optional.of(session));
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

    private static final class RecordingListener implements DockerExecListener {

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
}

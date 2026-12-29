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
package com.lightningpom.gateway.internal;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.DockerExec;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.protocol.DockerExecStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.json.JsonMapper;

/**
 * The duplex bridge for one interactive Docker exec session, for the asset-operations service.
 *
 * <p>The gateway owns the live agent session, so it runs the raw {@link DockerGateway#openExec} handle; the
 * caller owns the operator-facing registry and drives this socket instead. The first text frame is an
 * {@link OpenFrame}; afterwards the bridge forwards {@code output}/{@code exit}/{@code failed} events and
 * accepts {@code input}/{@code closeInput}/{@code cancel} commands.
 *
 * <p>This is an internal route; the deployment must keep it off the public edge.
 */
@Component
public class DockerExecInternalWebSocketHandler extends TextWebSocketHandler {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final DockerGateway docker;
    private final AgentStore agents;
    private final Map<String, ExecSession> sessions = new ConcurrentHashMap<>();

    public DockerExecInternalWebSocketHandler(DockerGateway docker, AgentStore agents) {
        this.docker = docker;
        this.agents = agents;
    }

    // PMD.CloseResource: the handle snapshot is borrowed from the long-lived ExecSession; only a cancel
    // frame or afterConnectionClosed closes it, not each input frame.
    @SuppressWarnings("PMD.CloseResource")
    @Override
    protected void handleTextMessage(WebSocketSession transport, TextMessage message) {
        ClientFrame frame;
        try {
            frame = JSON.readValue(message.getPayload(), ClientFrame.class);
        } catch (RuntimeException malformed) {
            send(transport, ExecFrame.failed("INVALID_REQUEST"));
            close(transport);
            return;
        }
        ExecSession session = sessions.computeIfAbsent(transport.getId(), id -> new ExecSession());
        if (session.frame == null) {
            if (!"open".equals(frame.type())) {
                send(transport, ExecFrame.failed("INVALID_FRAME"));
                close(transport);
                return;
            }
            open(transport, session, frame);
            return;
        }
        DockerExec handle = session.handle.get();
        if (handle == null) {
            return;
        }
        switch (frame.type() == null ? "" : frame.type()) {
            case "input" -> handle.input(frame.text());
            case "closeInput" -> handle.closeInput();
            case "cancel" -> {
                session.finished.set(true);
                handle.close();
                close(transport);
            }
            default -> send(transport, ExecFrame.failed("INVALID_FRAME"));
        }
    }

    // PMD.CloseResource: the opened handle is stored in the ExecSession, which closes it on cancel/exit or
    // in afterConnectionClosed.
    @SuppressWarnings("PMD.CloseResource")
    private void open(WebSocketSession transport, ExecSession session, ClientFrame frame) {
        session.frame = frame;
        AgentRecord agent;
        try {
            if (frame.agent() == null) {
                throw new IllegalArgumentException("agent is required");
            }
            agent = frame.agent().resolve(agents);
            if (frame.command() == null || frame.command().isEmpty()) {
                throw new IllegalArgumentException("command must name at least one argument");
            }
        } catch (RuntimeException refused) {
            send(transport, ExecFrame.failed(refused.getMessage()));
            close(transport);
            return;
        }
        DockerExecListener listener = new DockerExecListener() {
            @Override
            public void output(DockerExecStream stream, String text) {
                send(transport, ExecFrame.output(stream.name(), text));
            }

            @Override
            public void exit(int exitCode) {
                if (session.finished.compareAndSet(false, true)) {
                    send(transport, ExecFrame.exit(exitCode));
                    close(transport);
                }
            }

            @Override
            public void failed(String reason) {
                if (session.finished.compareAndSet(false, true)) {
                    send(transport, ExecFrame.failed(reason));
                    close(transport);
                }
            }
        };
        try {
            DockerExec handle = docker.openExec(agent, frame.containerId(), frame.command(), frame.user(), listener);
            session.handle.set(handle);
            send(transport, ExecFrame.opened());
            if (session.finished.get()) {
                handle.close();
                return;
            }
        } catch (RuntimeException refused) {
            session.finished.set(true);
            send(transport, ExecFrame.failed(refused.getMessage()));
            close(transport);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession transport, CloseStatus status) {
        ExecSession session = sessions.remove(transport.getId());
        if (session == null) {
            return;
        }
        session.finished.set(true);
        try (DockerExec handle = session.handle.getAndSet(null)) {
            // try-with-resources closes the handle and skips a null reference.
        }
    }

    private static void send(WebSocketSession transport, ExecFrame frame) {
        if (!transport.isOpen()) {
            return;
        }
        synchronized (transport) {
            try {
                transport.sendMessage(new TextMessage(JSON.writeValueAsString(frame)));
            } catch (IOException | RuntimeException ignored) {
                // The peer disconnected; afterConnectionClosed releases the handle.
            }
        }
    }

    private static void close(WebSocketSession transport) {
        try {
            if (transport.isOpen()) {
                transport.close(CloseStatus.NORMAL);
            }
        } catch (IOException | RuntimeException ignored) {
            // Best effort.
        }
    }

    /** One bridge session: the open frame that started it, its handle, and whether a terminal frame passed. */
    private static final class ExecSession {

        private volatile ClientFrame frame;
        private final AtomicReference<DockerExec> handle = new AtomicReference<>();
        private final AtomicBoolean finished = new AtomicBoolean(false);
    }

    /** One frame the caller sends: the open shape, or an input/closeInput/cancel command. */
    public record ClientFrame(
            String type, InternalAgentRef agent, String containerId, List<String> command, String user, String text) {}

    /** One frame the bridge sends back. */
    public record ExecFrame(String type, String stream, String text, Integer exitCode, String reason) {

        static ExecFrame opened() {
            return new ExecFrame("opened", null, null, null, null);
        }

        static ExecFrame output(String stream, String text) {
            return new ExecFrame("output", stream, text, null, null);
        }

        static ExecFrame exit(int exitCode) {
            return new ExecFrame("exit", null, null, exitCode, null);
        }

        static ExecFrame failed(String reason) {
            return new ExecFrame("failed", null, null, null, reason);
        }
    }
}

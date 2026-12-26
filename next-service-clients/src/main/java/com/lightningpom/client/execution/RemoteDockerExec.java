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
package com.lightningpom.client.execution;

import com.lightningpom.core.port.DockerExec;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.protocol.DockerExecStream;
import java.net.http.WebSocket;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import tools.jackson.databind.json.JsonMapper;

/** The duplex WebSocket bridge for one interactive exec session. */
final class RemoteDockerExec extends DockerExec implements WebSocket.Listener {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final DockerExecListener listener;
    private final AtomicReference<WebSocket> socket = new AtomicReference<>();
    private final AtomicBoolean finished = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final StringBuilder partial = new StringBuilder();

    RemoteDockerExec(DockerExecListener listener) {
        this.listener = listener;
    }

    void attach(WebSocket transport, RemoteDockerGateway.ClientFrame open) {
        socket.set(transport);
        if (closed.get()) {
            transport.abort();
            return;
        }
        transport.sendText(JSON.writeValueAsString(open), true).whenComplete((ignored, failure) -> {
            if (failure != null && finished.compareAndSet(false, true)) {
                listener.failed("OPEN_FAILED");
            }
        });
    }

    @Override
    public void input(String text) {
        send(new RemoteDockerGateway.ClientFrame("input", null, null, null, null, text));
    }

    @Override
    public void closeInput() {
        send(new RemoteDockerGateway.ClientFrame("closeInput", null, null, null, null, null));
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        WebSocket transport = socket.get();
        if (transport == null) {
            return;
        }
        if (finished.get()) {
            transport.abort();
            return;
        }
        transport
                .sendText(
                        JSON.writeValueAsString(
                                new RemoteDockerGateway.ClientFrame("cancel", null, null, null, null, null)),
                        true)
                .orTimeout(1, TimeUnit.SECONDS)
                .whenComplete((ignored, failure) -> transport.abort());
    }

    private void send(RemoteDockerGateway.ClientFrame frame) {
        WebSocket transport = socket.get();
        if (transport != null && !closed.get() && !finished.get()) {
            transport.sendText(JSON.writeValueAsString(frame), true);
        }
    }

    @Override
    public void onOpen(WebSocket webSocket) {
        webSocket.request(1);
    }

    @Override
    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        partial.append(data);
        if (last) {
            String text = partial.toString();
            partial.setLength(0);
            receive(text);
        }
        webSocket.request(1);
        return null;
    }

    private void receive(String text) {
        RemoteDockerGateway.ExecFrame frame = JSON.readValue(text, RemoteDockerGateway.ExecFrame.class);
        switch (frame.type() == null ? "" : frame.type()) {
            case "opened" -> {
                // The gateway accepted the open frame; output follows.
            }
            case "output" -> {
                if (!finished.get()) {
                    listener.output(DockerExecStream.valueOf(frame.stream()), frame.text());
                }
            }
            case "exit" -> {
                if (finished.compareAndSet(false, true) && !closed.get() && frame.exitCode() != null) {
                    listener.exit(frame.exitCode());
                }
            }
            case "failed" -> {
                if (finished.compareAndSet(false, true) && !closed.get()) {
                    listener.failed(frame.reason());
                }
            }
            default -> {
                // Unknown frames are ignored so a newer gateway stays compatible.
            }
        }
    }

    @Override
    public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
        if (finished.compareAndSet(false, true) && !closed.get()) {
            listener.failed("SESSION_CLOSED");
        }
        return null;
    }

    @Override
    public void onError(WebSocket webSocket, Throwable error) {
        if (finished.compareAndSet(false, true) && !closed.get()) {
            listener.failed("TRANSPORT_ERROR");
        }
    }
}

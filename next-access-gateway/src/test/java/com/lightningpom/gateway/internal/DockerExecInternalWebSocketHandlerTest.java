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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.port.DockerExec;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.protocol.DockerExecStream;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/** The duplex bridge opens a raw exec handle, forwards its output, and accepts input until the terminal. */
class DockerExecInternalWebSocketHandlerTest {

    private final AgentStore agents = mock(AgentStore.class);
    private final DockerGateway docker = mock(DockerGateway.class);
    private final AgentId agentId = AgentId.random();
    private final AgentRecord agent = new AgentRecord(
            agentId,
            TenantId.STANDALONE,
            "edge-1",
            "00ab",
            "1.0.0",
            Instant.parse("2026-01-01T00:00:00Z"),
            Instant.parse("2026-01-01T00:00:00Z"),
            null,
            SubjectKind.AGENT);

    @Test
    void opensForwardsOutputTakesInputAndReleasesTheHandleOnExit() throws Exception {
        when(agents.findById(TenantId.STANDALONE, agentId)).thenReturn(Optional.of(agent));
        AtomicReference<DockerExecListener> listener = new AtomicReference<>();
        List<String> inputs = new CopyOnWriteArrayList<>();
        AtomicReference<Boolean> closed = new AtomicReference<>(false);
        DockerExec handle = new DockerExec() {
            @Override
            public void input(String text) {
                inputs.add(text);
            }

            @Override
            public void closeInput() {}

            @Override
            public void close() {
                closed.set(true);
            }
        };
        when(docker.openExec(any(), any(), any(), any(), any())).thenAnswer(call -> {
            listener.set(call.getArgument(4));
            return handle;
        });

        WebSocketSession transport = mock(WebSocketSession.class);
        when(transport.getId()).thenReturn("s-1");
        when(transport.isOpen()).thenReturn(true);
        List<String> sent = new CopyOnWriteArrayList<>();
        doAnswer(call -> {
                    sent.add(((TextMessage) call.getArgument(0)).getPayload());
                    return null;
                })
                .when(transport)
                .sendMessage(any());

        DockerExecInternalWebSocketHandler handler = new DockerExecInternalWebSocketHandler(docker, agents);
        String ref = "{\"tenantId\":\"" + TenantId.STANDALONE + "\",\"agentId\":\"" + agentId + "\"}";
        handler.handleMessage(
                transport,
                new TextMessage("{\"type\":\"open\",\"agent\":" + ref
                        + ",\"containerId\":\"c1\",\"command\":[\"sh\"],\"user\":null}"));
        listener.get().output(DockerExecStream.STDOUT, "hello");
        handler.handleMessage(transport, new TextMessage("{\"type\":\"input\",\"text\":\"ls\\n\"}"));
        listener.get().exit(0);

        assertTrue(sent.stream().anyMatch(frame -> frame.contains("\"type\":\"opened\"")));
        assertTrue(sent.stream()
                .anyMatch(frame -> frame.contains("\"type\":\"output\"") && frame.contains("\"text\":\"hello\"")));
        assertTrue(sent.stream().anyMatch(frame -> frame.contains("\"type\":\"exit\"")));
        assertEquals(List.of("ls\n"), inputs);
        verify(transport).close(CloseStatus.NORMAL);
        assertTrue(!closed.get());

        handler.afterConnectionClosed(transport, CloseStatus.NORMAL);
        assertTrue(closed.get());
    }
}

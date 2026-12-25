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
import com.lightningpom.core.service.ServiceLogTail;
import com.lightningpom.core.service.ServiceRejectedException;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ServiceAction;
import com.lightningpom.protocol.ServiceActionResult;
import com.lightningpom.protocol.ServiceDefinitionAck;
import com.lightningpom.protocol.ServiceDefinitionFrame;
import com.lightningpom.protocol.ServiceDefinitionPayload;
import com.lightningpom.protocol.ServiceDesiredStateFrame;
import com.lightningpom.protocol.ServiceLogAction;
import com.lightningpom.protocol.ServiceLogRequest;
import com.lightningpom.protocol.ServiceLogResult;
import com.lightningpom.protocol.ServiceRestartPolicy;
import com.lightningpom.protocol.ServiceRunMode;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * The platform half of the service gateways: which frame is sent, how the agent's ack is read, and what a
 * refusal or a closed socket means. A session built on a transport this test reads is the only way to see the
 * frame that was (or was not) sent.
 */
class WebSocketServiceGatewayTest {

    private static final FrameCodec CODEC = new FrameCodec();
    private static final AgentId AGENT_ID = new AgentId(UUID.randomUUID());
    private static final AgentRecord AGENT = new AgentRecord(
            AGENT_ID, TenantId.STANDALONE, "service-box", "00".repeat(32), "1.0.0", Instant.now(), Instant.now(), null);
    private static final String SERVICE = UUID.randomUUID().toString();

    @Test
    void aDefinitionFrameIsSentWithItsWholePayloadAndTheAckCompletesTheWrite() throws Exception {
        Rig rig = new Rig(List.of("process.run"));
        CompletableFuture<Void> delivering =
                CompletableFuture.runAsync(() -> rig.gateway.deliverDefinition(AGENT, payload(1)));

        ServiceDefinitionFrame frame = CODEC.body(rig.await(MsgType.SERVICE_DEFINITION), ServiceDefinitionFrame.class);
        assertFalse(frame.delete());
        assertEquals(SERVICE, frame.serviceId());
        assertEquals(1, frame.version());
        assertEquals(
                Map.of("SPRING_PROFILES_ACTIVE", "prod"), frame.definition().environment());

        rig.session.deliverServiceDefinition(new ServiceDefinitionAck(frame.requestId(), SERVICE, 1, true, null));
        delivering.get(5, TimeUnit.SECONDS);
    }

    @Test
    void anExplicitNackSurfacesAsARejectionCarryingTheAgentsReason() {
        Rig rig = new Rig(List.of("process.run"));
        CompletableFuture<Void> delivering =
                CompletableFuture.runAsync(() -> rig.gateway.deliverDefinition(AGENT, payload(1)));

        ServiceDefinitionFrame frame = CODEC.body(rig.await(MsgType.SERVICE_DEFINITION), ServiceDefinitionFrame.class);
        rig.session.deliverServiceDefinition(
                new ServiceDefinitionAck(frame.requestId(), SERVICE, 1, false, "STALE_VERSION"));

        ExecutionException thrown = assertThrows(ExecutionException.class, () -> delivering.get(5, TimeUnit.SECONDS));
        assertTrue(
                thrown.getCause() instanceof ServiceRejectedException rejection
                        && rejection.getMessage().contains("STALE_VERSION"),
                "the machine's reason has to reach the operator: " + thrown.getCause());
    }

    @Test
    void anAgentThatNeverAdvertisedProcessRunIsTreatedAsUnreachableAndAskedNothing() {
        Rig rig = new Rig(List.of());

        assertThrows(AgentUnreachableException.class, () -> rig.gateway.deliverDefinition(AGENT, payload(1)));
        assertTrue(rig.sent.isEmpty(), "nothing may be sent to an agent that cannot run processes: " + rig.sent);
    }

    @Test
    void anActionIsAcknowledgedByItsRequestId() throws Exception {
        Rig rig = new Rig(List.of("process.run"));
        CompletableFuture<Void> starting =
                CompletableFuture.runAsync(() -> rig.gateway.control(AGENT, SERVICE, ServiceAction.START));

        ServiceDesiredStateFrame frame =
                CODEC.body(rig.await(MsgType.SERVICE_DESIRED_STATE), ServiceDesiredStateFrame.class);
        assertEquals(ServiceAction.START, frame.action());
        rig.session.deliverServiceAction(new ServiceActionResult(frame.requestId(), SERVICE, true, 4242L, null));

        starting.get(5, TimeUnit.SECONDS);
    }

    @Test
    void aRefusedActionSurfacesAsARejection() {
        Rig rig = new Rig(List.of("process.run"));
        CompletableFuture<Void> stopping =
                CompletableFuture.runAsync(() -> rig.gateway.control(AGENT, SERVICE, ServiceAction.STOP));

        ServiceDesiredStateFrame frame =
                CODEC.body(rig.await(MsgType.SERVICE_DESIRED_STATE), ServiceDesiredStateFrame.class);
        rig.session.deliverServiceAction(
                new ServiceActionResult(frame.requestId(), SERVICE, false, null, "NO_DEFINITION"));

        ExecutionException thrown = assertThrows(ExecutionException.class, () -> stopping.get(5, TimeUnit.SECONDS));
        assertTrue(
                thrown.getCause() instanceof ServiceRejectedException rejection
                        && rejection.getMessage().contains("NO_DEFINITION"),
                "a machine refusal is not a lost session: " + thrown.getCause());
    }

    @Test
    void aDeleteIsBestEffortAndSendsNothingWhenTheMachineIsNotThere() {
        WebSocketServiceGateway offline = new WebSocketServiceGateway(id -> Optional.empty());
        offline.deleteDefinition(AGENT, SERVICE, 2);

        Rig rig = new Rig(List.of());
        rig.gateway.deleteDefinition(AGENT, SERVICE, 2);
        assertTrue(rig.sent.isEmpty(), "a machine that cannot run services has nothing to forget");
    }

    @Test
    void aDeleteFrameCarriesNoDefinitionAndTheNewVersion() throws Exception {
        Rig rig = new Rig(List.of("process.run"));
        CompletableFuture<Void> forgetting =
                CompletableFuture.runAsync(() -> rig.gateway.deleteDefinition(AGENT, SERVICE, 2));

        ServiceDefinitionFrame frame = CODEC.body(rig.await(MsgType.SERVICE_DEFINITION), ServiceDefinitionFrame.class);
        assertTrue(frame.delete());
        assertEquals(2, frame.version());
        rig.session.deliverServiceDefinition(new ServiceDefinitionAck(frame.requestId(), SERVICE, 2, true, null));

        forgetting.get(5, TimeUnit.SECONDS);
    }

    @Test
    void aTailIsSentAndItsAnswerBecomesTheBoundedText() throws Exception {
        Rig rig = new Rig(List.of("process.run"));
        CompletableFuture<ServiceLogTail> reading =
                CompletableFuture.supplyAsync(() -> rig.gateway.tailLogs(AGENT, SERVICE, 20));

        ServiceLogRequest request = CODEC.body(rig.await(MsgType.SERVICE_LOG_REQUEST), ServiceLogRequest.class);
        assertEquals(ServiceLogAction.TAIL, request.action());
        assertEquals(20, request.tailLines());
        rig.session.deliverServiceLog(new ServiceLogResult(
                request.requestId(), SERVICE, ServiceLogAction.TAIL, true, "one\ntwo", true, 2, 0, null));

        ServiceLogTail tail = reading.get(5, TimeUnit.SECONDS);
        assertEquals("one\ntwo", tail.text());
        assertTrue(tail.truncated());
        assertEquals(2, tail.lines());
    }

    @Test
    void aClearIsSentAndItsAnswerCarriesTheFileCount() throws Exception {
        Rig rig = new Rig(List.of("process.run"));
        CompletableFuture<Integer> clearing =
                CompletableFuture.supplyAsync(() -> rig.gateway.clearLogs(AGENT, SERVICE));

        ServiceLogRequest request = CODEC.body(rig.await(MsgType.SERVICE_LOG_REQUEST), ServiceLogRequest.class);
        assertEquals(ServiceLogAction.CLEAR, request.action());
        assertEquals(0, request.tailLines());
        rig.session.deliverServiceLog(new ServiceLogResult(
                request.requestId(), SERVICE, ServiceLogAction.CLEAR, true, null, false, 0, 5, null));

        assertEquals(5, clearing.get(5, TimeUnit.SECONDS));
    }

    @Test
    void aRefusedLogRequestSurfacesTheAgentsReason() {
        Rig rig = new Rig(List.of("process.run"));
        CompletableFuture<?> reading = CompletableFuture.supplyAsync(() -> rig.gateway.tailLogs(AGENT, SERVICE, 20));

        ServiceLogRequest request = CODEC.body(rig.await(MsgType.SERVICE_LOG_REQUEST), ServiceLogRequest.class);
        rig.session.deliverServiceLog(new ServiceLogResult(
                request.requestId(), SERVICE, ServiceLogAction.TAIL, false, null, false, 0, 0, "NO_SERVICE"));

        ExecutionException thrown = assertThrows(ExecutionException.class, () -> reading.get(5, TimeUnit.SECONDS));
        assertTrue(
                thrown.getCause() instanceof ServiceRejectedException rejection
                        && rejection.getMessage().contains("NO_SERVICE"),
                "the machine's refusal reaches the operator: " + thrown.getCause());
    }

    @Test
    void aClosedSessionEndsTheDefinitionAndActionWaiters() {
        Rig rig = new Rig(List.of("process.run"));
        CompletableFuture<Void> delivering =
                CompletableFuture.runAsync(() -> rig.gateway.deliverDefinition(AGENT, payload(1)));
        rig.await(MsgType.SERVICE_DEFINITION);
        rig.session.abandonServices();

        ExecutionException thrown = assertThrows(ExecutionException.class, () -> delivering.get(5, TimeUnit.SECONDS));
        assertTrue(
                thrown.getCause() instanceof AgentUnreachableException,
                "a closed socket is not a slow machine: " + thrown.getCause());
    }

    private static ServiceDefinitionPayload payload(long version) {
        return new ServiceDefinitionPayload(
                SERVICE,
                AGENT_ID.toString(),
                "web",
                ServiceRunMode.JAR,
                "com.acme.Main",
                "-Xmx128m",
                "--port 8080",
                null,
                null,
                "/srv/app",
                Map.of("SPRING_PROFILES_ACTIVE", "prod"),
                ServiceRestartPolicy.ON_FAILURE,
                false,
                10L * 1024 * 1024,
                5,
                version);
    }

    /** One session on a transport this test reads, and the gateway wired to it. */
    private static final class Rig {

        private final List<String> sent = new CopyOnWriteArrayList<>();
        private final AgentSession session;
        private final WebSocketServiceGateway gateway;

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
            gateway = new WebSocketServiceGateway(id -> Optional.of(session));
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
    }
}

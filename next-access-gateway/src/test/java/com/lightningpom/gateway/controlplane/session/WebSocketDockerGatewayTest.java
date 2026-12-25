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
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.protocol.DockerActionRequest;
import com.lightningpom.protocol.DockerActionResult;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerImageRemoveRequest;
import com.lightningpom.protocol.DockerImageRemoveResult;
import com.lightningpom.protocol.DockerListRequest;
import com.lightningpom.protocol.DockerPullProgress;
import com.lightningpom.protocol.DockerPullRequest;
import com.lightningpom.protocol.DockerPullResult;
import com.lightningpom.protocol.DockerResource;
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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * The platform half of the Docker read face: the capability gate, the request id, and the resource check.
 *
 * <p>A session built on a transport this test owns is the only way to see the frame that was (or was not)
 * sent. The HTTP test proves the paths and the statuses; this one proves the gateway does not ask an agent
 * that never promised, and does not hand one operator another operator's list.
 */
class WebSocketDockerGatewayTest {

    private static final FrameCodec CODEC = new FrameCodec();
    private static final AgentId AGENT_ID = new AgentId(UUID.randomUUID());
    private static final AgentRecord AGENT = new AgentRecord(
            AGENT_ID, TenantId.STANDALONE, "docker-box", "00".repeat(32), "1.0.0", Instant.now(), Instant.now(), null);

    @Test
    void anAgentWithoutTheCapabilityIsRefusedBeforeAnyFrameIsSent() {
        Rig rig = new Rig(List.of("exec"));

        DockerRejectedException refused =
                assertThrows(DockerRejectedException.class, () -> rig.gateway.containers(AGENT));

        assertEquals(DockerRejectedException.Reason.NOT_SUPPORTED, refused.reason());
        assertTrue(rig.sent.isEmpty(), "nothing may be sent to an agent that never advertised docker: " + rig.sent);
    }

    @Test
    void anAnswerCarryingTheRequestIdBecomesTheList() throws Exception {
        Rig rig = new Rig(List.of("docker"));
        CompletableFuture<DockerListing<DockerContainersResult.Container>> answer =
                CompletableFuture.supplyAsync(() -> rig.gateway.containers(AGENT));

        DecodedFrame requestFrame = rig.await(MsgType.DOCKER_LIST_REQUEST);
        DockerListRequest request = CODEC.body(requestFrame, DockerListRequest.class);
        assertEquals(DockerResource.CONTAINERS, request.resource());

        rig.session.deliverDocker(new AgentSession.DockerListAnswer(
                request.requestId(),
                DockerResource.CONTAINERS,
                List.of(new DockerContainersResult.Container("c1", "web", "nginx:1.27", "running", "Up"))));

        DockerListing<DockerContainersResult.Container> listing = answer.get(5, TimeUnit.SECONDS);
        assertEquals(1, listing.items().size());
        assertEquals("web", listing.items().getFirst().name());
        assertFalse(listing.truncated(), "an answer the agent did not cut is reported as complete");
    }

    @Test
    void anAnswerForAnotherResourceIsRefusedRatherThanHandedBack() {
        Rig rig = new Rig(List.of("docker"));
        CompletableFuture<DockerListing<DockerContainersResult.Container>> answer =
                CompletableFuture.supplyAsync(() -> rig.gateway.containers(AGENT));

        DecodedFrame requestFrame = rig.await(MsgType.DOCKER_LIST_REQUEST);
        DockerListRequest request = CODEC.body(requestFrame, DockerListRequest.class);
        // Empty on purpose: a non-empty wrong list would be caught by the element cast anyway, and this claim
        // would pass without the resource check. The empty answer is the one only that check can refuse.
        rig.session.deliverDocker(
                new AgentSession.DockerListAnswer(request.requestId(), DockerResource.IMAGES, List.of()));

        ExecutionException failed = assertThrows(ExecutionException.class, () -> answer.get(5, TimeUnit.SECONDS));
        assertTrue(
                failed.getCause() instanceof DockerRejectedException rejected
                        && rejected.reason() == DockerRejectedException.Reason.FAILED,
                "an images answer to a containers request is a failure, not a containers list: " + failed.getCause());
    }

    /**
     * The other three resources go through the same generic listing path, but each is a different request on
     * the wire. Delivering an empty list is enough: the branch that matters is the one that correlates the
     * answer by request id and casts its elements, not the shape of any particular Docker row.
     */
    @Test
    void imagesNetworksAndVolumesEachAskForTheirOwnResource() throws Exception {
        for (DockerResource resource :
                List.of(DockerResource.IMAGES, DockerResource.NETWORKS, DockerResource.VOLUMES)) {
            Rig rig = new Rig(List.of("docker"));
            CompletableFuture<DockerListing<?>> answer = CompletableFuture.supplyAsync(() -> switch (resource) {
                case IMAGES -> rig.gateway.images(AGENT);
                case NETWORKS -> rig.gateway.networks(AGENT);
                case VOLUMES -> rig.gateway.volumes(AGENT);
                default -> throw new AssertionError("not a listing resource: " + resource);
            });

            DecodedFrame frame = rig.await(MsgType.DOCKER_LIST_REQUEST);
            DockerListRequest request = CODEC.body(frame, DockerListRequest.class);
            assertEquals(resource, request.resource());
            rig.session.deliverDocker(new AgentSession.DockerListAnswer(request.requestId(), resource, List.of()));

            assertTrue(answer.get(5, TimeUnit.SECONDS).items().isEmpty(), "resource " + resource);
        }
    }

    @Test
    void anActionIsAcknowledgedByItsRequestIdAndAFailedOneCarriesTheMachineReason() throws Exception {
        Rig accepted = new Rig(List.of("docker"));
        CompletableFuture<Void> action =
                CompletableFuture.runAsync(() -> accepted.gateway.act(AGENT, DockerContainerAction.START, "c1", false));
        DockerActionRequest asked =
                CODEC.body(accepted.await(MsgType.DOCKER_ACTION_REQUEST), DockerActionRequest.class);
        accepted.session.deliverDockerAction(
                new DockerActionResult(asked.requestId(), DockerContainerAction.START, "c1"));
        action.get(5, TimeUnit.SECONDS);

        Rig refused = new Rig(List.of("docker"));
        CompletableFuture<Void> failed =
                CompletableFuture.runAsync(() -> refused.gateway.act(AGENT, DockerContainerAction.STOP, "c1", false));
        DockerActionRequest stop = CODEC.body(refused.await(MsgType.DOCKER_ACTION_REQUEST), DockerActionRequest.class);
        refused.session.failDocker(stop.requestId(), "daemon refused the stop");

        ExecutionException thrown = assertThrows(ExecutionException.class, () -> failed.get(5, TimeUnit.SECONDS));
        assertTrue(
                thrown.getCause() instanceof DockerRejectedException rejected
                        && rejected.reason() == DockerRejectedException.Reason.FAILED,
                "the machine's own refusal must reach the operator: " + thrown.getCause());
    }

    @Test
    void aPullStreamsProgressThenCompletesWithTheResult() throws Exception {
        Rig rig = new Rig(List.of("docker"));
        List<DockerPullProgress> ticks = new CopyOnWriteArrayList<>();
        CompletableFuture<Void> pulling =
                CompletableFuture.runAsync(() -> rig.gateway.pull(AGENT, "nginx:1.27", null, null, ticks::add));

        DockerPullRequest asked = CODEC.body(rig.await(MsgType.DOCKER_PULL_REQUEST), DockerPullRequest.class);
        rig.session.deliverDockerPullProgress(new DockerPullProgress(asked.requestId(), "pulling", 1, 2));
        rig.session.deliverDockerPull(new DockerPullResult(asked.requestId(), "nginx:1.27"));

        pulling.get(5, TimeUnit.SECONDS);
        assertEquals(1, ticks.size(), "the progress sink has to be the one the caller passed in");
        assertEquals("pulling", ticks.getFirst().status());
    }

    @Test
    void anImageRemovalIsAcknowledgedByItsRequestId() throws Exception {
        Rig rig = new Rig(List.of("docker"));
        CompletableFuture<Void> removing =
                CompletableFuture.runAsync(() -> rig.gateway.removeImage(AGENT, "nginx:1.27", false));
        DockerImageRemoveRequest asked =
                CODEC.body(rig.await(MsgType.DOCKER_IMAGE_REMOVE_REQUEST), DockerImageRemoveRequest.class);
        rig.session.deliverDockerImageRemove(new DockerImageRemoveResult(asked.requestId(), "nginx:1.27"));
        removing.get(5, TimeUnit.SECONDS);
    }

    @Test
    void aSessionThatEndsWakesEveryPendingDockerWaiterInsteadOfTimingOut() {
        Rig rig = new Rig(List.of("docker"));
        CompletableFuture<DockerListing<DockerContainersResult.Container>> answer =
                CompletableFuture.supplyAsync(() -> rig.gateway.containers(AGENT));
        rig.await(MsgType.DOCKER_LIST_REQUEST);
        rig.session.abandonDocker();

        ExecutionException thrown = assertThrows(ExecutionException.class, () -> answer.get(5, TimeUnit.SECONDS));
        assertTrue(
                thrown.getCause() instanceof DockerRejectedException rejected
                        && rejected.reason() == DockerRejectedException.Reason.SESSION_GONE,
                "a closed socket is not a slow machine: " + thrown.getCause());
    }

    @Test
    void aMachineWithoutALiveSessionIsUnreachableBeforeAnyFrameIsStaged() {
        WebSocketDockerGateway gateway = new WebSocketDockerGateway(id -> Optional.empty());
        assertThrows(AgentUnreachableException.class, () -> gateway.containers(AGENT));
    }

    /** One session on a transport this test reads, and the gateway wired to it. */
    private static final class Rig {

        private final List<String> sent = new CopyOnWriteArrayList<>();
        private final AgentSession session;
        private final WebSocketDockerGateway gateway;

        @SuppressWarnings("unchecked")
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
    }
}

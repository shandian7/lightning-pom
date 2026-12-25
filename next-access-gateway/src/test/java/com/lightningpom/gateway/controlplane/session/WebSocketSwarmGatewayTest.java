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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.SwarmClusterActionArgs;
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmResource;
import com.lightningpom.protocol.SwarmServiceAction;
import com.lightningpom.protocol.SwarmServiceActionResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * The swarm gateway's own rules, through the session seam its own class comment points at.
 *
 * <p>The listing path has to keep the agent's capability gate and the timeout answer; a service change has to
 * be correlated on the action and id it asked for - an answer about somebody else's change must never read as
 * success. The log stream has to put the open frame on the wire and the cancel frame when the caller closes
 * it, which is the frame pair that keeps a follow stream from outliving its reader.
 */
class WebSocketSwarmGatewayTest {

    private static final AgentId AGENT = new AgentId(UUID.randomUUID());
    private static final AgentRecord RECORD = new AgentRecord(
            AGENT,
            TenantId.STANDALONE,
            "swarm-01",
            "00".repeat(32),
            "1.0.0",
            Instant.now(),
            Instant.now(),
            null,
            SubjectKind.AGENT);

    @Test
    void listingNeedsALiveAuthenticatedSessionThatAdvertisedTheCapability() {
        WebSocketSwarmGateway offline = new WebSocketSwarmGateway(id -> Optional.empty());
        assertThrows(AgentUnreachableException.class, () -> offline.nodes(RECORD));

        AgentSession unauthenticated = session(false, true);
        WebSocketSwarmGateway anonymous = new WebSocketSwarmGateway(id -> Optional.of(unauthenticated));
        assertThrows(AgentUnreachableException.class, () -> anonymous.nodes(RECORD));

        AgentSession noSwarm = session(true, false);
        WebSocketSwarmGateway gitOnly = new WebSocketSwarmGateway(id -> Optional.of(noSwarm));
        DockerRejectedException refusal = assertThrows(DockerRejectedException.class, () -> gitOnly.nodes(RECORD));
        assertEquals(DockerRejectedException.Reason.NOT_SUPPORTED, refusal.reason());
    }

    @Test
    void nodesServicesAndTasksCarryTheAgentsItemsAndTruncation() {
        Recording recording = recording();
        SwarmNodesResult.Node node =
                new SwarmNodesResult.Node("n1", "worker-1", "10.0.0.2", "ready", "worker", "active");
        when(recording.session.stageSwarm(anyString()))
                .thenReturn(CompletableFuture.completedFuture(
                        new AgentSession.SwarmListAnswer("r1", SwarmResource.NODES, List.of(node), true)));

        assertEquals(List.of(node), recording.gateway().nodes(RECORD).items());
        assertTrue(recording.gateway().nodes(RECORD).truncated(), "the truncation marker travels back");

        ArgumentCaptor<Object> bodies = ArgumentCaptor.forClass(Object.class);
        verify(recording.session, org.mockito.Mockito.atLeastOnce())
                .send(org.mockito.ArgumentMatchers.eq(MsgType.SWARM_LIST_REQUEST), bodies.capture());
        assertEquals(SwarmResource.NODES, ((com.lightningpom.protocol.SwarmListRequest) bodies.getValue()).resource());
    }

    @Test
    void aServiceChangeIsOnlySuccessWhenTheAgentAnsweredThatActionForThatService() {
        Recording matching = recording();
        when(matching.session.stageSwarmAction(anyString()))
                .thenReturn(CompletableFuture.completedFuture(
                        new SwarmServiceActionResult("r1", SwarmServiceAction.IMAGE_UPDATE, "svc-1")));
        matching.gateway().changeService(RECORD, SwarmServiceAction.IMAGE_UPDATE, "svc-1", null, "img:2", 3);

        Recording mismatched = recording();
        when(mismatched.session.stageSwarmAction(anyString()))
                .thenReturn(CompletableFuture.completedFuture(
                        new SwarmServiceActionResult("r1", SwarmServiceAction.REMOVE, "other")));
        DockerRejectedException rejection = assertThrows(
                DockerRejectedException.class,
                () -> mismatched
                        .gateway()
                        .changeService(RECORD, SwarmServiceAction.IMAGE_UPDATE, "svc-1", null, "img:2", 3));
        assertEquals(DockerRejectedException.Reason.FAILED, rejection.reason());
    }

    @Test
    void openingALogPutsTheOpenFrameOnTheWireAndClosingItCancels() throws Exception {
        Recording recording = recording();
        doNothing().when(recording.session).stageDockerLog(anyString(), any());
        doNothing().when(recording.session).abandonDockerLog(anyString());

        DockerLogStream stream = recording
                .gateway()
                .openLogs(
                        RECORD,
                        com.lightningpom.protocol.SwarmLogTarget.SERVICE,
                        "svc-1",
                        100,
                        false,
                        mock(DockerLogListener.class));
        ArgumentCaptor<Object> opens = ArgumentCaptor.forClass(Object.class);
        verify(recording.session).send(org.mockito.ArgumentMatchers.eq(MsgType.SWARM_LOG_OPEN), opens.capture());
        assertTrue(opens.getValue() instanceof com.lightningpom.protocol.SwarmLogOpen);

        stream.close();
        verify(recording.session).send(org.mockito.ArgumentMatchers.eq(MsgType.SWARM_LOG_CANCEL), any());
    }

    @Test
    void aClusterChangeCorrelatesOnTheNodeItNamed() {
        Recording recording = recording();
        SwarmClusterActionArgs args = new SwarmClusterActionArgs(
                "node-9", null, null, null, null, null, null, null, "ACTIVE", null, null, null);
        when(recording.session.stageSwarmAction(anyString()))
                .thenReturn(CompletableFuture.completedFuture(
                        new SwarmServiceActionResult("r1", SwarmServiceAction.UPDATE_NODE, null, "node-9")));

        recording.gateway().changeCluster(RECORD, SwarmServiceAction.UPDATE_NODE, args);
    }

    private static Recording recording() {
        return new Recording();
    }

    private static AgentSession session(boolean authenticated, boolean swarm) {
        AgentSession session = mock(AgentSession.class);
        when(session.isAuthenticated()).thenReturn(authenticated);
        when(session.supportsSwarm()).thenReturn(swarm);
        return session;
    }

    private static final class Recording {
        private final AgentSession session = session(true, true);

        private final WebSocketSwarmGateway gateway = new WebSocketSwarmGateway(id -> Optional.of(session));

        WebSocketSwarmGateway gateway() {
            return gateway;
        }

        private Recording() {}
    }
}

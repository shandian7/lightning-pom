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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentNotFoundException;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.AgentUpgradeGateway;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.core.port.DockerSwarmGateway;
import com.lightningpom.core.port.FileBrowseGateway;
import com.lightningpom.core.port.FileDeleteGateway;
import com.lightningpom.core.port.FilePullGateway;
import com.lightningpom.core.port.FilePushGateway;
import com.lightningpom.core.port.FileTransferControl;
import com.lightningpom.core.port.FileWriteGateway;
import com.lightningpom.core.port.ServiceGateway;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.protocol.OpaqueBytes;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

/**
 * The execution doors: each answers the caller's port request through the live-session gateway, and the
 * file transfer doors spool through a temporary file that is removed before the answer returns.
 */
class ExecutionGatewayInternalControllerTest {

    private final AgentStore agents = mock(AgentStore.class);
    private final DockerGateway docker = mock(DockerGateway.class);
    private final DockerSwarmGateway swarm = mock(DockerSwarmGateway.class);
    private final CommandGateway commands = mock(CommandGateway.class);
    private final ServiceGateway services = mock(ServiceGateway.class);
    private final AgentUpgradeGateway upgrades = mock(AgentUpgradeGateway.class);
    private final FileBrowseGateway browse = mock(FileBrowseGateway.class);
    private final FileWriteGateway writes = mock(FileWriteGateway.class);
    private final FileDeleteGateway deletes = mock(FileDeleteGateway.class);
    private final FilePullGateway pulls = mock(FilePullGateway.class);
    private final FilePushGateway pushes = mock(FilePushGateway.class);
    private final FileTransferControl transfers = mock(FileTransferControl.class);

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
    private final InternalAgentRef ref = new InternalAgentRef(TenantId.STANDALONE.toString(), agentId.toString());

    @BeforeEach
    void roster() {
        when(agents.findById(TenantId.STANDALONE, agentId)).thenReturn(Optional.of(agent));
    }

    @Test
    void dockerListingResolvesTheAgentBeforeReachingTheGateway() {
        DockerGatewayInternalController controller =
                new DockerGatewayInternalController(docker, swarm, agents, ControlPlaneMetrics.unrecorded());
        when(docker.containers(agent)).thenReturn(DockerListing.complete(List.of()));

        assertEquals(List.of(), controller.containers(ref).items());
    }

    @Test
    void anUnknownAgentIsRefusedBeforeTheGatewayIsCalled() {
        InternalAgentRef absent = new InternalAgentRef(
                TenantId.STANDALONE.toString(), AgentId.random().toString());

        assertThrows(AgentNotFoundException.class, () -> absent.resolve(agents));
        assertThrows(
                AgentNotFoundException.class,
                () -> new CommandGatewayInternalController(commands, agents)
                        .disconnect(new CommandGatewayInternalController.DisconnectRequest(absent, "revoked")));
    }

    @Test
    void commandAbortPassesTheInstantAndReportsTheOutcome() {
        CommandGatewayInternalController controller = new CommandGatewayInternalController(commands, agents);
        when(commands.abort(agent, "cmd-1", "operator", Instant.ofEpochMilli(42)))
                .thenReturn(CommandGateway.AbortOutcome.FILED);

        CommandGatewayInternalController.AbortResponse answer =
                controller.abort(new CommandGatewayInternalController.AbortRequest(ref, "cmd-1", "operator", 42L));

        assertEquals("FILED", answer.outcome());
    }

    @Test
    void serviceTailAndUpgradeOfferForwardTheirAnswers() {
        ServiceGatewayInternalController serviceController = new ServiceGatewayInternalController(services, agents);
        when(services.tailLogs(agent, "svc-1", 10))
                .thenReturn(new com.lightningpom.core.service.ServiceLogTail("hi", false, 1));
        assertEquals(
                "hi",
                serviceController
                        .tailLogs(new ServiceGatewayInternalController.TailLogsRequest(ref, "svc-1", 10))
                        .text());

        AgentUpgradeGatewayInternalController upgradeController =
                new AgentUpgradeGatewayInternalController(upgrades, agents);
        com.lightningpom.protocol.AgentUpgradeOffer offer = mock(com.lightningpom.protocol.AgentUpgradeOffer.class);
        when(upgrades.offer(agent, offer))
                .thenReturn(new com.lightningpom.protocol.AgentUpgradeOfferAck("up-1", true, null));
        assertEquals(
                true,
                upgradeController
                        .offer(new AgentUpgradeGatewayInternalController.OfferRequest(ref, offer))
                        .accepted());
    }

    @Test
    void filePullAnswersTheBytesAndTheDeclaredDigest() {
        FileGatewayInternalController controller =
                new FileGatewayInternalController(browse, writes, deletes, pulls, pushes, transfers, agents);
        byte[] body = "pulled content".getBytes(StandardCharsets.UTF_8);
        OpaqueBytes digest = OpaqueBytes.of(body);
        when(pulls.pull(any(), any())).thenAnswer(call -> {
            FilePullGateway.FilePull pull = call.getArgument(1);
            Path destination = pull.destination();
            Files.write(destination, body);
            return new FilePullGateway.Pulled(destination, body.length, digest);
        });

        ResponseEntity<byte[]> answer =
                controller.pull(new FileGatewayInternalController.PullRequest(ref, "t-1", "root", "a/b.txt"));

        assertArrayEquals(body, answer.getBody());
        assertEquals(Integer.toString(body.length), answer.getHeaders().getFirst("X-LightningPom-File-Size"));
        assertEquals(digest.toHex(), answer.getHeaders().getFirst("X-LightningPom-File-Sha256"));
    }

    @Test
    void filePushSpoolsTheBytesToATemporaryFileAndReportsWhatWasSent() {
        FileGatewayInternalController controller =
                new FileGatewayInternalController(browse, writes, deletes, pulls, pushes, transfers, agents);
        byte[] body = "push me".getBytes(StandardCharsets.UTF_8);
        OpaqueBytes digest = sha256(body);
        AtomicReference<byte[]> seen = new AtomicReference<>();
        when(pushes.push(any(), any())).thenAnswer(call -> {
            FilePushGateway.FilePush push = call.getArgument(1);
            seen.set(Files.readAllBytes(push.source()));
            return new FilePushGateway.Pushed(push.transferId(), body.length, push.sha256());
        });

        FileGatewayInternalController.PushedView answer = controller.push(new FileGatewayInternalController.PushRequest(
                ref, "t-2", "root", "a/b.txt", body.length, digest.toHex(), false, body));

        assertArrayEquals(body, seen.get());
        assertEquals(body.length, answer.sizeBytes());
        assertEquals(digest.toHex(), answer.sha256Hex());
    }

    @Test
    void fileCancelAnswersWhetherThisInstanceWasDriving() {
        FileGatewayInternalController controller =
                new FileGatewayInternalController(browse, writes, deletes, pulls, pushes, transfers, agents);
        when(transfers.cancel(agent, "t-3", "operator")).thenReturn(true);

        assertEquals(
                true,
                controller
                        .cancel(new FileGatewayInternalController.CancelRequest(ref, "t-3", "operator"))
                        .cancelled());
    }

    @Test
    void theErrorAnswersCarryTheProtocolReason() {
        ExecutionInternalExceptionHandler handler = new ExecutionInternalExceptionHandler();

        assertEquals(
                "AGENT_UNREACHABLE",
                handler.unreachable(new AgentUnreachableException("gone"))
                        .getBody()
                        .code());
        assertEquals(
                "NOT_SUPPORTED",
                handler.dockerRejected(new DockerRejectedException(DockerRejectedException.Reason.NOT_SUPPORTED, "no"))
                        .getBody()
                        .code());
        assertEquals(
                "INVALID_REQUEST",
                handler.badRequest(new IllegalArgumentException("bad"))
                        .getBody()
                        .code());
    }

    private static OpaqueBytes sha256(byte[] body) {
        try {
            return OpaqueBytes.of(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException absent) {
            throw new IllegalStateException(absent);
        }
    }
}

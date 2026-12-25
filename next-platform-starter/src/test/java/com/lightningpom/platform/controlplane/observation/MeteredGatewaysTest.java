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
package com.lightningpom.platform.controlplane.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.port.CommandTimedOutException;
import com.lightningpom.core.port.FilePullGateway;
import com.lightningpom.core.port.FilePushGateway;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.OpaqueBytes;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The decorators that turn gateway outcomes into meters. A fake delegate per port is enough: what is under test
 * is that the call is passed through untouched and that the counter which moved is the one whose name an
 * operator is given.
 *
 * <p>The interesting direction is failure. A meter that only counts successes would report a healthy platform
 * while every dispatch timed out, so each exception type has its own assertion here, and the file decorators
 * are asserted to take the in-flight gauge back out on the throwing path as well.
 */
class MeteredGatewaysTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ControlPlaneMetrics metrics = new ControlPlaneMetrics(registry);
    private final AgentRecord agent = new AgentRecord(
            AgentId.random(),
            TenantId.STANDALONE,
            "metered-box",
            "00".repeat(32),
            "1.0.0",
            Instant.now(),
            Instant.now(),
            null);
    private final CommandExecutionSpec command =
            new CommandExecutionSpec("command-1", List.of("uptime"), null, null, 10_000, Map.of(), List.of(), null);
    private final OpaqueBytes digest = OpaqueBytes.of(new byte[32]);

    @Test
    void theDispatcherCountsTheAttemptAndEveryFailureByName() {
        CommandGateway delegate = mock(CommandGateway.class);
        when(delegate.dispatch(agent, command))
                .thenThrow(new CommandTimedOutException("slow"))
                .thenThrow(new CommandResultLostException("lost"))
                .thenThrow(new AgentUnreachableException("gone"));
        MeteredCommandGateway gateway = new MeteredCommandGateway(delegate, metrics);

        assertThrows(CommandTimedOutException.class, () -> gateway.dispatch(agent, command));
        assertThrows(CommandResultLostException.class, () -> gateway.dispatch(agent, command));
        assertThrows(AgentUnreachableException.class, () -> gateway.dispatch(agent, command));

        assertEquals(3.0, counter(ControlPlaneMetrics.COMMAND_DISPATCH));
        assertEquals(1.0, counter(ControlPlaneMetrics.COMMAND_TIMED_OUT));
        assertEquals(1.0, counter(ControlPlaneMetrics.COMMAND_RESULT_LOST));
        assertEquals(1.0, counter(ControlPlaneMetrics.COMMAND_UNREACHABLE));
    }

    @Test
    void theDispatcherReturnsTheDelegatesResultAndPassesTheOtherTwoMethodsThrough() {
        CommandResult result = new CommandResult(
                "command-1", 0, CommandResult.EMPTY_SHA256, 0, CommandResult.EMPTY_SHA256, 0, false, false, false);
        CommandGateway delegate = mock(CommandGateway.class);
        when(delegate.dispatch(agent, command)).thenReturn(result);
        when(delegate.abort(agent, "command-1", "stop", Instant.EPOCH)).thenReturn(CommandGateway.AbortOutcome.SENT);
        MeteredCommandGateway gateway = new MeteredCommandGateway(delegate, metrics);

        assertSame(result, gateway.dispatch(agent, command));
        assertEquals(CommandGateway.AbortOutcome.SENT, gateway.abort(agent, "command-1", "stop", Instant.EPOCH));
        gateway.disconnect(agent.id(), "revoked");
        verify(delegate).disconnect(agent.id(), "revoked");
        assertEquals(1.0, counter(ControlPlaneMetrics.COMMAND_DISPATCH));
    }

    @Test
    void aPublishedPushCountsAsCompletedAndLeavesTheInFlightGauge() {
        FilePushGateway delegate = mock(FilePushGateway.class);
        FilePushGateway.FilePush push = new FilePushGateway.FilePush(
                "transfer-1", Path.of("/tmp", "source.bin"), "root", "a/b", 4, digest, false);
        FilePushGateway.Pushed published = new FilePushGateway.Pushed("transfer-1", 4, digest);
        when(delegate.push(agent, push)).thenReturn(published);
        MeteredFilePushGateway gateway = new MeteredFilePushGateway(delegate, metrics);

        assertSame(published, gateway.push(agent, push));
        assertEquals(0.0, inFlight("push"));
        assertEquals(1.0, tagged(ControlPlaneMetrics.TRANSFER_COMPLETED, "push"));
        assertEquals(0.0, tagged(ControlPlaneMetrics.TRANSFER_FAILED, "push"));
    }

    @Test
    void aRefusedPushCountsAsFailedAndStillLeavesTheInFlightGauge() {
        FilePushGateway delegate = mock(FilePushGateway.class);
        FilePushGateway.FilePush push = new FilePushGateway.FilePush(
                "transfer-1", Path.of("/tmp", "source.bin"), "root", "a/b", 4, digest, false);
        when(delegate.push(agent, push))
                .thenThrow(new FileTransferRejectedException(ErrorCode.NOT_SUPPORTED, "no files"));
        MeteredFilePushGateway gateway = new MeteredFilePushGateway(delegate, metrics);

        assertThrows(FileTransferRejectedException.class, () -> gateway.push(agent, push));
        assertEquals(0.0, inFlight("push"));
        assertEquals(1.0, tagged(ControlPlaneMetrics.TRANSFER_FAILED, "push"));
        assertEquals(0.0, tagged(ControlPlaneMetrics.TRANSFER_COMPLETED, "push"));
    }

    @Test
    void aPublishedPullCountsAsCompletedAndALostSessionAsFailed() {
        FilePullGateway delegate = mock(FilePullGateway.class);
        FilePullGateway.FilePull pull =
                new FilePullGateway.FilePull("transfer-2", "root", "a/b", Path.of("/tmp", "received.bin"));
        FilePullGateway.Pulled pulled = new FilePullGateway.Pulled(Path.of("/tmp", "received.bin"), 4, digest);
        when(delegate.pull(agent, pull)).thenReturn(pulled).thenThrow(new AgentUnreachableException("session ended"));
        MeteredFilePullGateway gateway = new MeteredFilePullGateway(delegate, metrics);

        assertSame(pulled, gateway.pull(agent, pull));
        assertThrows(AgentUnreachableException.class, () -> gateway.pull(agent, pull));

        assertEquals(0.0, inFlight("pull"));
        assertEquals(1.0, tagged(ControlPlaneMetrics.TRANSFER_COMPLETED, "pull"));
        assertEquals(1.0, tagged(ControlPlaneMetrics.TRANSFER_FAILED, "pull"));
    }

    private double counter(String name) {
        return registry.get(name).counter().count();
    }

    private double tagged(String name, String direction) {
        return registry.get(name).tag("direction", direction).counter().count();
    }

    private double inFlight(String direction) {
        return registry.get(ControlPlaneMetrics.TRANSFER_IN_FLIGHT)
                .tag("direction", direction)
                .gauge()
                .value();
    }
}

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
import static org.mockito.Mockito.mock;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.protocol.DockerActionResult;
import com.lightningpom.protocol.DockerImageRemoveResult;
import com.lightningpom.protocol.DockerPullResult;
import com.lightningpom.session.FrameCodec;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.WebSocketSession;

/**
 * A closed session must end the Docker requests it was carrying.
 *
 * <p>Every one of them waits on a future that only a frame can complete. The socket is gone, so the frame never
 * arrives; without this the pull waiter reports "the machine is slow" for fifteen minutes and the registry keeps
 * answering RUNNING for work nobody is doing.
 */
class AgentSessionDockerAbandonTest {

    private static final Instant NOW = Instant.parse("2026-11-12T10:00:00Z");

    @Test
    void closingTheSessionEndsEveryDockerWaiterWithSessionGone() {
        AgentSession session = new AgentSession(new FrameCodec(), "session-1", agent(), mock(WebSocketSession.class));

        CompletableFuture<AgentSession.DockerListAnswer> list = session.stageDocker("r-list");
        CompletableFuture<DockerActionResult> action = session.stageDockerAction("r-action");
        CompletableFuture<DockerPullResult> pull = session.stageDockerPull("r-pull", tick -> {});
        CompletableFuture<DockerImageRemoveResult> remove = session.stageDockerImageRemove("r-remove");

        session.abandonDocker();

        for (CompletableFuture<?> waiter : List.of(list, action, pull, remove)) {
            ExecutionException failure = assertThrows(ExecutionException.class, waiter::get);
            assertEquals(
                    DockerRejectedException.Reason.SESSION_GONE,
                    ((DockerRejectedException) failure.getCause()).reason(),
                    "the waiter learns the machine is gone now, not after its own deadline");
        }
    }

    private static AgentRecord agent() {
        return new AgentRecord(
                new AgentId(UUID.fromString("00000000-0000-0000-0000-0000000000d1")),
                TenantId.STANDALONE,
                "docker-box",
                "00".repeat(32),
                "1.0.0",
                NOW,
                NOW,
                null);
    }
}

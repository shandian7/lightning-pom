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
package com.lightningpom.asset.controlplane.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lightningpom.asset.core.usecase.PullImageUseCase;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** The pull's second authorization runs on a worker and must still see the request's snapshot. */
class DockerPullServiceAsyncPermissionTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId AGENT = new AgentId(UUID.fromString("00000000-0000-0000-0000-0000000000c1"));
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));

    @Test
    void theWorkerSeesTheSnapshotCapturedAtStart() throws Exception {
        PullImageUseCase pulls = mock(PullImageUseCase.class);
        AgentRecord agent = new AgentRecord(
                AGENT,
                TENANT,
                "edge",
                "00",
                "1.0",
                Instant.parse("2026-11-12T10:00:00Z"),
                Instant.parse("2026-11-12T10:00:00Z"),
                null,
                SubjectKind.AGENT);
        PullImageUseCase.PreparedPull prepared = new PullImageUseCase.PreparedPull(agent, "nginx:1.27", null, null);
        when(pulls.prepare(OPERATOR, TENANT, AGENT, "nginx:1.27", null)).thenReturn(prepared);
        AtomicReference<PermissionSnapshot> seen = new AtomicReference<>();
        CountDownLatch workerRan = new CountDownLatch(1);
        doAnswer(invocation -> {
                    seen.set(PermissionContext.current());
                    workerRan.countDown();
                    return null;
                })
                .when(pulls)
                .pull(any(), any(), any(), any());

        PermissionSnapshot snapshot = new PermissionSnapshot(
                Set.of(Action.MANAGE_DOCKER),
                Set.of(),
                Set.of(),
                Map.of(ResourceType.AGENT, ResolvedScope.all()),
                false,
                List.of());
        try (DockerPullExecutor executor = new DockerPullExecutor()) {
            DockerPullService service = new DockerPullService(pulls, new DockerPullRegistry(), executor);
            PermissionContext.callWith(snapshot, () -> service.start(OPERATOR, TENANT, AGENT, "nginx:1.27", null));
            assertTrue(workerRan.await(5, TimeUnit.SECONDS), "the pull worker never ran");
        }

        assertEquals(snapshot, seen.get(), "a scoped value does not cross threads by itself");
    }
}

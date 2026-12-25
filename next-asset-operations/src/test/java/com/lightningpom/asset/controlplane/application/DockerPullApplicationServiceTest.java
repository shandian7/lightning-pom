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
package com.lightningpom.asset.controlplane.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.asset.controlplane.docker.DockerPullRegistry;
import com.lightningpom.asset.controlplane.docker.DockerPullService;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The pull watch route's application boundary: the adapter's record is translated into a view here, and a
 * malformed id is refused before the registry is asked.
 */
class DockerPullApplicationServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-13T09:00:00Z");

    private static final Principal CALLER = new Principal("account-1", TenantId.STANDALONE, Set.of(Role.OWNER));

    private static final AgentId AGENT = new AgentId(UUID.randomUUID());

    private final DockerPullService pulls = mock(DockerPullService.class);

    private final DockerPullApplicationService service = new DockerPullApplicationService(pulls);

    @Test
    void startingAPullIsHandedToThePullServiceAndItsIdIsTheAnswer() {
        UUID pullId = UUID.randomUUID();
        when(pulls.start(CALLER, TenantId.STANDALONE, AGENT, "nginx:1.27", "registry.example.com"))
                .thenReturn(pullId);

        UUID started = service.start(CALLER, TenantId.STANDALONE, AGENT, "nginx:1.27", "registry.example.com");

        assertEquals(pullId, started);
        verify(pulls).start(CALLER, TenantId.STANDALONE, AGENT, "nginx:1.27", "registry.example.com");
    }

    @Test
    void theWatchRouteAnswersAViewWhoseStateIsTheNameAClientReads() {
        UUID pullId = UUID.randomUUID();
        when(pulls.view(eq(CALLER), eq(TenantId.STANDALONE), eq(AGENT), eq(pullId)))
                .thenReturn(new DockerPullRegistry.PullView(
                        pullId,
                        TenantId.STANDALONE,
                        AGENT,
                        "nginx:1.27",
                        DockerPullRegistry.State.SUCCEEDED,
                        "download complete",
                        12,
                        12,
                        null,
                        NOW));

        DockerPullApplicationService.PullView view =
                service.view(CALLER, TenantId.STANDALONE, AGENT, pullId.toString());

        assertEquals(pullId, view.id());
        assertEquals(TenantId.STANDALONE, view.tenant());
        assertEquals(AGENT, view.agent());
        assertEquals("nginx:1.27", view.image());
        assertEquals("SUCCEEDED", view.state());
        assertEquals("download complete", view.status());
        assertEquals(12, view.current());
        assertEquals(12, view.total());
        assertNull(view.reason());
        assertEquals(NOW, view.updatedAt());
    }

    @Test
    void aMalformedPullIdIsRefusedBeforeTheRegistryIsAsked() {
        assertThrows(
                IllegalArgumentException.class,
                () -> service.view(CALLER, TenantId.STANDALONE, AGENT, "not-a-pull-id"));

        verify(pulls, never()).view(any(), any(), any(), any());
    }
}

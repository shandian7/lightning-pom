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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.lightningpom.asset.core.usecase.PullImageUseCase;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * What a pull entry may answer, and for how long.
 *
 * <p>The registry's own note says it must never answer RUNNING for work no machine is doing. Two ways that used to
 * happen are pinned here: a RUNNING row whose worker died (no terminal write ever came) and a duplicate POST that
 * started a second download instead of observing the first.
 */
class DockerPullRegistryTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId AGENT = new AgentId(UUID.fromString("00000000-0000-0000-0000-0000000000c1"));
    private static final Instant BASE_INSTANT = Instant.parse("2026-11-12T10:00:00Z");

    @Test
    void aRunningEntryThatStoppedTickingIsGoneAfterHalfAnHour() {
        DockerPullRegistry registry = new DockerPullRegistry();
        UUID id = UUID.randomUUID();
        registry.start(id, TENANT, AGENT, "nginx:1.27", BASE_INSTANT);

        assertTrue(registry.find(TENANT, AGENT, id, BASE_INSTANT.plus(Duration.ofMinutes(29)))
                .isPresent());
        assertTrue(
                registry.find(TENANT, AGENT, id, BASE_INSTANT.plus(Duration.ofMinutes(31)))
                        .isEmpty(),
                "a row nothing can move must not answer RUNNING forever");
    }

    @Test
    void aTerminalEntryIsKeptForAnHourAndThenPruned() {
        DockerPullRegistry registry = new DockerPullRegistry();
        UUID id = UUID.randomUUID();
        registry.start(id, TENANT, AGENT, "nginx:1.27", BASE_INSTANT);
        registry.succeed(id, BASE_INSTANT.plusSeconds(30));

        assertTrue(registry.find(TENANT, AGENT, id, BASE_INSTANT.plus(Duration.ofMinutes(30)))
                .isPresent());
        assertTrue(registry.find(TENANT, AGENT, id, BASE_INSTANT.plus(Duration.ofHours(2)))
                .isEmpty());
    }

    @Test
    void theSameImageOnTheSameMachineFindsThePullAlreadyRunning() {
        DockerPullRegistry registry = new DockerPullRegistry();
        UUID first = UUID.randomUUID();
        registry.start(first, TENANT, AGENT, "nginx:1.27", BASE_INSTANT);

        assertEquals(
                first,
                registry.findRunning(TENANT, AGENT, "nginx:1.27", BASE_INSTANT.plusSeconds(1))
                        .orElseThrow()
                        .id());
        assertTrue(
                registry.findRunning(TENANT, AGENT, "redis:7", BASE_INSTANT.plusSeconds(1))
                        .isEmpty(),
                "another image is another pull");
    }

    @Test
    void thePullViewIsBehindTheSameReadGrantAsTheLists() {
        DockerPullRegistry registry = new DockerPullRegistry();
        UUID id = UUID.randomUUID();
        // The service reads the wall clock; an entry seeded at a fixed past instant would be pruned before the
        // grant is even checked, and the test would pass for the wrong reason.
        registry.start(id, TENANT, AGENT, "nginx:1.27", Instant.now());
        DockerPullService service =
                new DockerPullService(mock(PullImageUseCase.class), registry, mock(DockerPullExecutor.class));

        Principal observer = new Principal("u-observer", TENANT, Set.of(Role.OBSERVER));
        assertThrows(
                AuthorizationException.class,
                () -> service.view(observer, TENANT, AGENT, id),
                "an observer may not read a pull just because it knows the uuid");

        Principal operator = new Principal("u-operator", TENANT, Set.of(Role.OPERATOR));
        assertEquals("nginx:1.27", service.view(operator, TENANT, AGENT, id).image());
    }
}

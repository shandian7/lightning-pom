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
package com.lightningpom.observability.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.ListAgentsUseCase;
import com.lightningpom.core.usecase.RevokeAgentUseCase;
import com.lightningpom.observability.core.observation.AgentMetricKind;
import com.lightningpom.observability.core.observation.MetricPoint;
import com.lightningpom.observability.core.usecase.ReadMetricHistoryUseCase;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The history route's mapping: epoch milliseconds in, the wire point shape out. */
class AgentControllerHistoryTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Principal OBSERVER = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));
    private static final Instant FROM = Instant.parse("2026-11-17T08:00:00Z");
    private static final Instant TO = Instant.parse("2026-11-17T09:00:00Z");

    @Test
    void theHistoryRouteEchoesTheWindowAndMapsEveryPoint() {
        ReadMetricHistoryUseCase useCase = mock(ReadMetricHistoryUseCase.class);
        AgentId agent = AgentId.random();
        MetricPoint point = new MetricPoint(
                FROM.toEpochMilli(), List.of(new MetricPoint.MetricValue(AgentMetricKind.CPU, 12.5, 20, 10, 2)));
        when(useCase.read(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new ReadMetricHistoryUseCase.History(agent, "5m", FROM, TO, List.of(point)));
        AgentController controller = new AgentController(
                mock(ListAgentsUseCase.class), mock(RevokeAgentUseCase.class), useCase, Clock.systemUTC());

        AgentController.MetricHistoryView view =
                controller.history(OBSERVER, agent.toString(), FROM.toEpochMilli(), TO.toEpochMilli(), "5m");

        assertEquals(agent.toString(), view.agentId());
        assertEquals("5m", view.step());
        assertEquals(FROM.toEpochMilli(), view.fromEpochMillis());
        assertEquals(TO.toEpochMilli(), view.toEpochMillis());
        assertEquals(1, view.points().size());
        assertEquals(FROM.toEpochMilli(), view.points().getFirst().atEpochMillis());
        assertEquals("CPU", view.points().getFirst().metrics().getFirst().metric());
        assertEquals(12.5, view.points().getFirst().metrics().getFirst().avg());
        assertEquals(2, view.points().getFirst().metrics().getFirst().sampleCount());
    }
}

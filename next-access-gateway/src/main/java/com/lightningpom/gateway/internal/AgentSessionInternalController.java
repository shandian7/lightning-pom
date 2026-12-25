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

import com.lightningpom.core.TenantId;
import com.lightningpom.gateway.controlplane.session.AgentSessionHandler;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Reading the latest host sample per agent, for the service that evaluates alerts about them.
 *
 * <p>The samples come from the live sessions this process holds, so nobody else can answer for them. What crosses
 * is one reading per named agent - the numbers an alert needs to say whether a machine is under pressure - and an
 * agent that never reported is simply absent rather than present with zeroes.
 */
@RestController
@RequestMapping("/internal/agent-session")
public class AgentSessionInternalController {

    private final AgentSessionHandler sessions;

    public AgentSessionInternalController(AgentSessionHandler sessions) {
        this.sessions = sessions;
    }

    @PostMapping("/resources")
    public List<ResourceView> resources(@RequestBody ResourceQuery query) {
        return sessions.agentResources(TenantId.parse(query.tenant()), query.agentIds()).stream()
                .map(sample -> new ResourceView(
                        sample.agentId().toString(),
                        sample.sampledAt().toString(),
                        sample.cpuPercent(),
                        sample.memoryUsedRatio(),
                        sample.diskUsedRatio(),
                        sample.load1(),
                        sample.processCount()))
                .toList();
    }

    public record ResourceQuery(String tenant, List<UUID> agentIds) {}

    /** The wire shape of one sample; instants as text because a JSON reader has no platform types. */
    public record ResourceView(
            String agentId,
            String sampledAt,
            double cpuPercent,
            double memoryUsedRatio,
            double diskUsedRatio,
            double load1,
            int processCount) {}
}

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
package com.lightningpom.observability.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.observability.core.alert.AlertSnapshot.AgentResource;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * The latest host sample per agent, read from the access gateway that holds the sessions.
 *
 * <p>Only the readings cross; an agent that never reported is absent, which the alert rule reads as UNKNOWN rather
 * than healthy - "no reading" and "a reading of zero" stay different facts across the boundary too.
 */
@Component
public final class RemoteAgentSessionHandler implements AgentSessionHandler {

    private static final String SERVICE = "access-gateway";

    private final RestClient http;

    public RemoteAgentSessionHandler(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.access-gateway.url:http://127.0.0.1:18081}") String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public List<AgentResource> agentResources(TenantId tenant, List<UUID> agentIds) {
        ResourceView[] answer = http.post()
                .uri("/internal/agent-session/resources")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ResourceQuery(tenant.value().toString(), agentIds))
                .retrieve()
                .body(ResourceView[].class);
        if (answer == null) {
            throw new IllegalStateException(SERVICE + " answered an agent resource read with nothing");
        }
        return java.util.Arrays.stream(answer)
                .map(view -> new AgentResource(
                        UUID.fromString(view.agentId()),
                        Instant.parse(view.sampledAt()),
                        view.cpuPercent(),
                        view.memoryUsedRatio(),
                        view.diskUsedRatio(),
                        view.load1(),
                        view.processCount()))
                .toList();
    }

    public record ResourceQuery(String tenant, List<UUID> agentIds) {}

    public record ResourceView(
            String agentId,
            String sampledAt,
            double cpuPercent,
            double memoryUsedRatio,
            double diskUsedRatio,
            double load1,
            int processCount) {}
}

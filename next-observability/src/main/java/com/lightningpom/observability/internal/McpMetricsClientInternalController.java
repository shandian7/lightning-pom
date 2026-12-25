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
package com.lightningpom.observability.internal;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.observation.MetricStep;
import com.lightningpom.core.security.Principal;
import com.lightningpom.observability.core.usecase.ReadMetricHistoryUseCase;
import com.lightningpom.platform.controlplane.security.InternalCallers;
import java.time.Clock;
import java.time.Instant;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The agent metric history the MCP tool exposes on this service's behalf.
 *
 * <p>The answer is the same record the console route returns, because the tool surface stays independent of
 * how the rows are stored. The caller's identity travels in headers, because this service is the one that
 * authorizes the read.
 */
@RestController
@RequestMapping("/internal/mcp-metrics-client")
public class McpMetricsClientInternalController {

    private final ReadMetricHistoryUseCase metrics;
    private final Clock clock;

    public McpMetricsClientInternalController(ReadMetricHistoryUseCase metrics, Clock clock) {
        this.metrics = metrics;
        this.clock = clock;
    }

    /** One agent's metric history over a window. */
    @PostMapping("/read-history")
    public ReadMetricHistoryUseCase.History readHistory(
            @RequestHeader HttpHeaders headers, @RequestBody ReadHistoryRequest request) {
        Principal caller = InternalCallers.principal(headers);
        return InternalCallers.authorized(
                caller,
                () -> metrics.read(
                        caller,
                        caller.tenant(),
                        new AgentId(InternalCallers.uuid(request.agentId(), "agentId")),
                        Instant.parse(request.from()),
                        Instant.parse(request.to()),
                        MetricStep.parse(request.step()),
                        request.now() == null ? clock.instant() : Instant.parse(request.now())));
    }

    public record ReadHistoryRequest(String agentId, String from, String to, String step, String now) {}
}

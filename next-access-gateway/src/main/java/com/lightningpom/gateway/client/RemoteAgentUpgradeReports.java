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
package com.lightningpom.gateway.client;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.AgentUpgradeReports;
import com.lightningpom.protocol.AgentUpgradeProgress;
import com.lightningpom.protocol.AgentUpgradeReport;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * The upgrade ledger, reached over HTTP in the service that keeps it.
 *
 * <p>The gateway is the one that sees the report arrive on the socket, and the asset service is the one
 * that owns the attempt it belongs to. So the report travels, and the ledger stays where the state and
 * its audit line are written together.
 *
 * <p>A refused call and a transport failure are the same thing here: the report was not recorded, and
 * the reason is in the cause.
 */
public final class RemoteAgentUpgradeReports implements AgentUpgradeReports {

    /** The service that owns the ledger. */
    private static final String SERVICE = "asset-operations";

    private final RestClient http;

    public RemoteAgentUpgradeReports(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public void report(AgentRecord agent, AgentUpgradeReport report) {
        call(
                "AgentUpgradeReports.report",
                () -> http.post()
                        .uri("/internal/agent-upgrade-reports/report")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new ReportRequest(
                                agent.tenant().toString(), agent.id().value().toString(), report))
                        .retrieve()
                        .toBodilessEntity());
    }

    @Override
    public void progress(AgentRecord agent, AgentUpgradeProgress progress) {
        call(
                "AgentUpgradeReports.progress",
                () -> http.post()
                        .uri("/internal/agent-upgrade-reports/progress")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new ProgressRequest(
                                agent.tenant().toString(), agent.id().value().toString(), progress))
                        .retrieve()
                        .toBodilessEntity());
    }

    @Override
    public void versionSeen(AgentRecord agent, String version) {
        call(
                "AgentUpgradeReports.versionSeen",
                () -> http.post()
                        .uri("/internal/agent-upgrade-reports/version-seen")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new VersionSeenRequest(
                                agent.tenant().toString(), agent.id().value().toString(), version))
                        .retrieve()
                        .toBodilessEntity());
    }

    private static void call(String operation, Runnable call) {
        try {
            call.run();
        } catch (RestClientException refused) {
            throw new IllegalStateException(
                    "the " + SERVICE + " service refused " + operation + ": " + refused.getMessage(), refused);
        }
    }

    /** The attempt outcome, and the machine it happened on. */
    public record ReportRequest(String tenantId, String agentId, AgentUpgradeReport report) {}

    /** The progress inside one attempt, and the machine it happened on. */
    public record ProgressRequest(String tenantId, String agentId, AgentUpgradeProgress progress) {}

    /** The version a machine just said it runs, and the machine that said it. */
    public record VersionSeenRequest(String tenantId, String agentId, String version) {}
}

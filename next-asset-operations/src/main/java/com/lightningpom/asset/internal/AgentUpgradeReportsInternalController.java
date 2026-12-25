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
package com.lightningpom.asset.internal;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.AgentUpgradeReports;
import com.lightningpom.protocol.AgentUpgradeProgress;
import com.lightningpom.protocol.AgentUpgradeReport;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The upgrade reports a gateway hands over, as the service that keeps the ledger answers them.
 *
 * <p>The gateway is the one that sees an upgrade report arrive on the socket, but the rows it belongs to
 * are the asset service's: the attempt, its state and the job the upgrade runs under are all written
 * there, and the audit line has to land in the same transaction as the state it describes. So the gateway
 * reports and this side records.
 *
 * <p>These calls carry no operator: a report is about a machine the caller holds the session for, not
 * about a person acting in a tenant. The routes are internal, inside the cluster's own network.
 */
@RestController
@RequestMapping("/internal/agent-upgrade-reports")
public class AgentUpgradeReportsInternalController {

    private final AgentUpgradeReports reports;
    private final AgentStore agents;

    public AgentUpgradeReportsInternalController(AgentUpgradeReports reports, AgentStore agents) {
        this.reports = reports;
        this.agents = agents;
    }

    /** The attempt reached a phase: applied, failed or rolled back. */
    @PostMapping("/report")
    public void report(@RequestBody ReportRequest request) {
        reports.report(agent(request.tenantId(), request.agentId()), request.report());
    }

    /** Byte-level progress inside one attempt; folded into the job shell, never into the ledger's state. */
    @PostMapping("/progress")
    public void progress(@RequestBody ProgressRequest request) {
        reports.progress(agent(request.tenantId(), request.agentId()), request.progress());
    }

    /** Called on HELLO: a machine that reconnects at the target version has completed the upgrade. */
    @PostMapping("/version-seen")
    public void versionSeen(@RequestBody VersionSeenRequest request) {
        reports.versionSeen(agent(request.tenantId(), request.agentId()), request.version());
    }

    /**
     * The machine the report is about, read from the roster this service keeps. A report about a machine
     * this tenant does not hold is refused rather than recorded against somebody else's row.
     */
    private AgentRecord agent(String tenantId, String agentId) {
        TenantId tenant = TenantId.parse(tenantId);
        return agents.findById(tenant, new AgentId(UUID.fromString(agentId)))
                .orElseThrow(() ->
                        new ResponseStatusException(HttpStatus.NOT_FOUND, "no agent " + agentId + " in this tenant"));
    }

    /** The attempt outcome, and the machine it happened on. */
    public record ReportRequest(String tenantId, String agentId, AgentUpgradeReport report) {}

    /** The progress inside one attempt, and the machine it happened on. */
    public record ProgressRequest(String tenantId, String agentId, AgentUpgradeProgress progress) {}

    /** The version a machine just said it runs, and the machine that said it. */
    public record VersionSeenRequest(String tenantId, String agentId, String version) {}
}

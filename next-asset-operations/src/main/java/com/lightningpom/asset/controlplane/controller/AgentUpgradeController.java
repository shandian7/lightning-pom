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
package com.lightningpom.asset.controlplane.controller;

import com.lightningpom.asset.core.agent.AgentUpgradeRecord;
import com.lightningpom.asset.core.usecase.AgentUpgradePrecheckUseCase;
import com.lightningpom.asset.core.usecase.AgentUpgradeStartUseCase;
import com.lightningpom.asset.core.usecase.AgentUpgradeTargetUseCase;
import com.lightningpom.asset.core.usecase.ListAgentUpgradesUseCase;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ListFleetAgentsUseCase;
import com.lightningpom.platform.controlplane.controller.ViewTimes;
import java.time.Clock;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Signed agent upgrades: precheck, start, and the read faces over the ledger. */
@RestController
@RequestMapping("/api/v1")
public class AgentUpgradeController {

    private final AgentUpgradePrecheckUseCase precheck;
    private final AgentUpgradeStartUseCase start;
    private final AgentUpgradeTargetUseCase target;
    private final ListAgentUpgradesUseCase list;
    private final ListFleetAgentsUseCase fleet;
    private final Clock clock;

    public AgentUpgradeController(
            AgentUpgradePrecheckUseCase precheck,
            AgentUpgradeStartUseCase start,
            AgentUpgradeTargetUseCase target,
            ListAgentUpgradesUseCase list,
            ListFleetAgentsUseCase fleet,
            Clock clock) {
        this.precheck = precheck;
        this.start = start;
        this.target = target;
        this.list = list;
        this.fleet = fleet;
        this.clock = clock;
    }

    /** The target version is the channel's newest agent release; the request carries no version to type. */
    @PostMapping("/agents/{agentId}/upgrade/precheck")
    public UpgradeView precheck(@AuthenticationPrincipal Principal caller, @PathVariable String agentId) {
        return UpgradeView.of(precheck.precheck(caller, caller.tenant(), AgentId.parse(agentId), clock.instant()));
    }

    /** The read behind 当前 → 目标: the channel's newest agent release for this machine. */
    @GetMapping("/agents/{agentId}/upgrade/target")
    public AgentUpgradeTargetView target(@AuthenticationPrincipal Principal caller, @PathVariable String agentId) {
        AgentUpgradeTargetUseCase.Target target = this.target.target(caller, caller.tenant(), AgentId.parse(agentId));
        return new AgentUpgradeTargetView(target.version(), target.packageName());
    }

    @PostMapping("/agents/{agentId}/upgrade")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public UpgradeView start(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @RequestBody AgentUpgradeStartBody body) {
        return UpgradeView.of(start.start(caller, caller.tenant(), body.upgradeId(), clock.instant()));
    }

    @GetMapping("/agents/{agentId}/upgrades")
    public List<UpgradeView> forAgent(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @RequestParam(defaultValue = "30") int limit) {
        return list.forAgent(caller, caller.tenant(), AgentId.parse(agentId), limit).stream()
                .map(UpgradeView::of)
                .toList();
    }

    /**
     * The platform administrator's history across every tenant. An {@code agentId} narrows it to
     * one machine wherever that machine lives, which is what makes an attempt followable across tenants.
     */
    @GetMapping("/ops/upgrades")
    public List<UpgradeView> recent(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(required = false) String agentId,
            @RequestParam(defaultValue = "50") int limit) {
        return list.fleet(caller, limit, agentId == null || agentId.isBlank() ? null : AgentId.parse(agentId)).stream()
                .map(UpgradeView::of)
                .toList();
    }

    /**
     * The same history as a page, for a fleet whose attempts do not fit in one answer.
     */
    @GetMapping("/ops/upgrades/page")
    public PageResult<UpgradeView> recentPage(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(required = false) String agentId,
            @RequestParam(required = false) Integer current,
            @RequestParam(required = false) Integer size) {
        PageRequest request = PageRequest.of(current, size);
        return list.fleetPage(caller, agentId == null || agentId.isBlank() ? null : AgentId.parse(agentId), request)
                .map(UpgradeView::of);
    }

    /**
     * The fleet picker for the system page: every tenant's machines, platform administrators only. Names
     * and versions only, never a public key. The ceiling is a picker bound, not a page - a fleet that
     * outgrows it has outgrown driving upgrades one machine at a time too.
     */
    @GetMapping("/ops/agents")
    public List<OpsAgentView> opsAgents(@AuthenticationPrincipal Principal caller) {
        return fleet.fleet(caller, 200).stream().map(OpsAgentView::of).toList();
    }

    /**
     * The same picker as a page. A fleet of more than two hundred machines could not be reached at all
     * through the list above - the machines that were out of reach were exactly the ones nobody upgraded.
     */
    @GetMapping("/ops/agents/page")
    public PageResult<OpsAgentView> opsAgentsPage(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(required = false) Integer current,
            @RequestParam(required = false) Integer size) {
        PageRequest request = PageRequest.of(current, size);
        return fleet.fleetPage(caller, request).map(OpsAgentView::of);
    }

    public record AgentUpgradeStartBody(String upgradeId) {}

    public record AgentUpgradeTargetView(String version, String packageName) {}

    public record OpsAgentView(String id, String name, String agentVersion, Long lastSeenAtEpochMillis) {

        static OpsAgentView of(AgentRecord agent) {
            return new OpsAgentView(
                    agent.id().toString(),
                    agent.name(),
                    agent.agentVersion(),
                    ViewTimes.epochMilli(agent.lastSeenAt()));
        }
    }

    public record UpgradeView(
            String id,
            String agentId,
            String packageName,
            String fromVersion,
            String toVersion,
            String status,
            String detail,
            long createdAtEpochMillis,
            long updatedAtEpochMillis) {

        static UpgradeView of(AgentUpgradeRecord record) {
            return new UpgradeView(
                    record.id(),
                    record.agentId().toString(),
                    record.packageName(),
                    record.fromVersion(),
                    record.toVersion(),
                    record.status().name(),
                    record.detail(),
                    record.createdAt().toEpochMilli(),
                    record.updatedAt().toEpochMilli());
        }
    }
}

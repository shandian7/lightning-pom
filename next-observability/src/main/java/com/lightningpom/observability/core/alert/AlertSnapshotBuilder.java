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
package com.lightningpom.observability.core.alert;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.service.ServiceRuntime;
import com.lightningpom.core.service.ServiceRuntimeStore;
import com.lightningpom.observability.client.BuildConfig;
import com.lightningpom.observability.client.BuildConfigStore;
import com.lightningpom.observability.client.BuildReleaseStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads the facts for one tenant once, with explicit caps. The caps are the evaluator's honesty: when a scan
 * hits one, {@link AlertSnapshot#completeFor} is false and a missing target is UNKNOWN rather than resolved.
 */
public final class AlertSnapshotBuilder implements AlertSnapshotSource {

    static final int WINDOW = 200;
    static final int MAX_CONFIGS = 200;
    static final int MAX_SERVICES = 200;

    private final AgentStore agents;
    private final TransferLedger transfers;
    private final BuildConfigStore configs;
    private final BuildRunStore runs;
    private final BuildReleaseStore releases;
    private final AgentResourceSource resources;
    private final ServiceRuntimeStore services;

    public AlertSnapshotBuilder(
            AgentStore agents,
            TransferLedger transfers,
            BuildConfigStore configs,
            BuildRunStore runs,
            BuildReleaseStore releases,
            AgentResourceSource resources,
            ServiceRuntimeStore services) {
        this.agents = agents;
        this.transfers = transfers;
        this.configs = configs;
        this.runs = runs;
        this.releases = releases;
        this.resources = resources;
        this.services = services;
    }

    @Override
    public AlertSnapshot build(TenantId tenant, Instant now) {
        List<AgentRecord> agentsList = agents.list(tenant);
        List<TransferLedger.RecentTransfer> transfersList = new ArrayList<>();
        boolean transfersComplete = true;
        for (TransferLedger.AgentWindow window : transfers.recentForAgents(
                tenant, agentsList.stream().map(AgentRecord::id).toList(), WINDOW)) {
            if (window.rows().size() >= WINDOW) {
                transfersComplete = false;
            }
            transfersList.addAll(window.rows());
        }

        List<BuildConfig> allConfigs = configs.list(tenant);
        boolean configsComplete = allConfigs.size() <= MAX_CONFIGS;
        List<BuildConfig> visibleConfigs = allConfigs.subList(0, Math.min(allConfigs.size(), MAX_CONFIGS));
        List<BuildRun> runsList = new ArrayList<>();
        List<BuildReleaseBatch> releasesList = new ArrayList<>();
        boolean runsComplete = configsComplete;
        boolean releasesComplete = configsComplete;
        for (BuildConfig config : visibleConfigs) {
            List<BuildRun> recentRuns = runs.recent(tenant, config.id(), WINDOW);
            if (recentRuns.size() >= WINDOW) {
                runsComplete = false;
            }
            runsList.addAll(recentRuns);
            List<BuildReleaseBatch> recentReleases = releases.recentForConfig(tenant, config.id(), WINDOW);
            if (recentReleases.size() >= WINDOW) {
                releasesComplete = false;
            }
            releasesList.addAll(recentReleases);
        }
        List<ServiceRuntime> allServices = services.list(tenant);
        boolean servicesComplete = allServices.size() <= MAX_SERVICES;
        List<ServiceRuntime> visibleServices = allServices.subList(0, Math.min(allServices.size(), MAX_SERVICES));

        return new AlertSnapshot(
                tenant,
                now,
                agentsList,
                transfersList,
                transfersComplete,
                visibleConfigs,
                runsList,
                runsComplete,
                releasesList,
                releasesComplete,
                resources.samples(
                        tenant,
                        agentsList.stream()
                                .map(AgentRecord::id)
                                .map(id -> id.value())
                                .toList()),
                visibleServices,
                servicesComplete);
    }
}

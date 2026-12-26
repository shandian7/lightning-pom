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
package com.lightningpom.asset.controlplane.config;

import com.lightningpom.asset.client.UpgradePackage;
import com.lightningpom.asset.controlplane.application.AgentUpgradeExpiryScheduler;
import com.lightningpom.asset.controlplane.application.ChannelAgentUpgradePackage;
import com.lightningpom.asset.core.agent.AgentUpgradeStore;
import com.lightningpom.asset.core.agent.UpgradeCohort;
import com.lightningpom.asset.core.agent.UpgradeRolloutPolicy;
import com.lightningpom.asset.core.usecase.AgentUpgradePrecheckUseCase;
import com.lightningpom.asset.core.usecase.AgentUpgradeStartUseCase;
import com.lightningpom.asset.core.usecase.AgentUpgradeTargetUseCase;
import com.lightningpom.asset.core.usecase.ExpireStaleAgentUpgradesUseCase;
import com.lightningpom.asset.core.usecase.ListAgentUpgradesUseCase;
import com.lightningpom.core.agent.AgentLabelStore;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.AgentUpgradeGateway;
import com.lightningpom.core.port.AgentUpgradePackageSource;
import com.lightningpom.core.port.ReleasePackageStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.system.ReleaseChannel;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class AgentUpgradeConfiguration {

    /**
     * The agent package now comes from the same release channel as the platform's own upgrade: the newest
     * agent release supplies version, bytes and signature. There is no configured package path any more -
     * the operator checks for updates and starts one, never points at a file.
     */
    @Bean
    public AgentUpgradePackageSource agentUpgradePackages(
            ReleaseChannel channel,
            ReleasePackageStore packages,
            @Value("${lightningpom.agent.upgrade-public-key:}") String publicKey,
            @Value("${lightningpom.agent.min-version:}") String minVersion,
            @Value("${lightningpom.transfer.spool:}") String spool) {
        Path spoolDirectory = spool.isBlank()
                ? Path.of(System.getProperty("java.io.tmpdir"), "lightningpom-agent-upgrade")
                : Path.of(spool).resolve("agent-upgrade");
        return new ChannelAgentUpgradePackage(
                channel, packages, spoolDirectory, UpgradePackage.parseTrust(publicKey), minVersion);
    }

    @Bean
    AgentUpgradeExpiryScheduler agentUpgradeExpiryScheduler(
            ExpireStaleAgentUpgradesUseCase expirer,
            Duration agentUpgradeObservationWindow,
            Clock clock,
            ControlPlaneMetrics metrics) {
        return new AgentUpgradeExpiryScheduler(expirer, agentUpgradeObservationWindow, clock, metrics);
    }

    @Bean
    ExpireStaleAgentUpgradesUseCase expireStaleAgentUpgradesUseCase(AgentUpgradeStore upgrades, TenantStore tenants) {
        return new ExpireStaleAgentUpgradesUseCase(upgrades, tenants);
    }

    @Bean
    AgentUpgradePrecheckUseCase agentUpgradePrecheckUseCase(
            AgentStore agents,
            AgentUpgradeStore upgrades,
            AgentUpgradePackageSource packages,
            TenantStore tenants,
            PlatformAdminStore platformAdmins,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            @Value("${lightningpom.upgrade.agent.max-failure-rate:0.5}") double maxFailureRate,
            @Value("${lightningpom.upgrade.agent.min-sample:5}") int minSample,
            @Value("${lightningpom.upgrade.agent.cohort-label:}") String cohortLabel,
            AgentLabelStore labels) {
        return new AgentUpgradePrecheckUseCase(
                agents,
                upgrades,
                packages,
                tenants,
                platformAdmins,
                audit,
                unitOfWork,
                new UpgradeRolloutPolicy(maxFailureRate, minSample),
                UpgradeCohort.parse(cohortLabel),
                labels);
    }

    @Bean
    AgentUpgradeTargetUseCase agentUpgradeTargetUseCase(
            AgentStore agents,
            AgentUpgradePackageSource packages,
            TenantStore tenants,
            PlatformAdminStore platformAdmins) {
        return new AgentUpgradeTargetUseCase(agents, packages, tenants, platformAdmins);
    }

    @Bean
    AgentUpgradeStartUseCase agentUpgradeStartUseCase(
            AgentStore agents,
            AgentUpgradeStore upgrades,
            AgentUpgradePackageSource packages,
            TenantStore tenants,
            PlatformAdminStore platformAdmins,
            AgentUpgradeGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter gaps) {
        return new AgentUpgradeStartUseCase(
                agents, upgrades, packages, tenants, platformAdmins, gateway, audit, unitOfWork, gaps);
    }

    @Bean
    ListAgentUpgradesUseCase listAgentUpgradesUseCase(
            AgentUpgradeStore upgrades, TenantStore tenants, PlatformAdminStore platformAdmins) {
        return new ListAgentUpgradesUseCase(upgrades, tenants, platformAdmins);
    }
}

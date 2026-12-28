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

import com.lightningpom.asset.client.UpgradeJobService;
import com.lightningpom.asset.controlplane.application.AgentUpgradeObserver;
import com.lightningpom.asset.core.agent.AgentUpgradeStore;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.AgentUpgradeReports;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.system.UpgradeJobStore;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class AgentUpgradeObserverConfiguration {

    @Bean
    AgentUpgradeReports agentUpgradeReports(
            AgentStore agents,
            AgentUpgradeStore upgrades,
            UpgradeJobStore jobs,
            UpgradeJobService jobService,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Clock clock) {
        return new AgentUpgradeObserver(agents::findById, upgrades, jobs, jobService, audit, unitOfWork, clock);
    }
}

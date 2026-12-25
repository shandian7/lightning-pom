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

import com.lightningpom.core.agent.AgentLabelStore;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.usecase.DeleteAgentLabelUseCase;
import com.lightningpom.core.usecase.ListAgentLabelsUseCase;
import com.lightningpom.core.usecase.ListFleetAgentsUseCase;
import com.lightningpom.core.usecase.SetAgentLabelUseCase;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class AgentUpgradeConfiguration {

    @Bean
    ListFleetAgentsUseCase listFleetAgentsUseCase(
            AgentStore agents, TenantStore tenants, PlatformAdminStore platformAdmins) {
        return new ListFleetAgentsUseCase(agents, tenants, platformAdmins);
    }

    @Bean
    ListAgentLabelsUseCase listAgentLabelsUseCase(AgentStore agents, AgentLabelStore labels) {
        return new ListAgentLabelsUseCase(agents, labels);
    }

    @Bean
    SetAgentLabelUseCase setAgentLabelUseCase(AgentStore agents, AgentLabelStore labels) {
        return new SetAgentLabelUseCase(agents, labels);
    }

    @Bean
    DeleteAgentLabelUseCase deleteAgentLabelUseCase(AgentStore agents, AgentLabelStore labels) {
        return new DeleteAgentLabelUseCase(agents, labels);
    }
}

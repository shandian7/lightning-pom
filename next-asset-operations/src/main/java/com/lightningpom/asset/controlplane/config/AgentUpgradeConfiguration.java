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

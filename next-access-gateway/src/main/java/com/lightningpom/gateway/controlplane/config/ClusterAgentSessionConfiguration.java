package com.lightningpom.gateway.controlplane.config;

import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.platform.controlplane.observation.MeteredCommandGateway;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("cluster")
public class ClusterAgentSessionConfiguration {

    @Bean("agentClusterInstanceId")
    String agentClusterInstanceId(@Value("${lightningpom.agent.cluster.instance-id:}") String configured) {
        return configured == null || configured.isBlank() ? UUID.randomUUID().toString() : configured;
    }

    @Bean
    CommandGateway commandGateway(ClusteredAgentCommandTransport clustered, ControlPlaneMetrics metrics) {
        return new MeteredCommandGateway(clustered.gateway(), metrics);
    }
}

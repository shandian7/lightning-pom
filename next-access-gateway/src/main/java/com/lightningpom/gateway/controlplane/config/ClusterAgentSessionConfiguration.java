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
package com.lightningpom.gateway.controlplane.config;

import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.observation.ExpiredInstructionCounter;
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.core.port.AgentSessionTaskCipher;
import com.lightningpom.core.port.AgentSessionTaskStore;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.gateway.controlplane.application.AgentSessionTaskDispatcher;
import com.lightningpom.gateway.controlplane.crypto.AesGcmAgentSessionTaskCipher;
import com.lightningpom.gateway.controlplane.session.AgentSessionHandler;
import com.lightningpom.gateway.controlplane.session.ClusteredCommandGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketCommandGateway;
import com.lightningpom.gateway.infra.jdbc.session.JdbcAgentSessionRegistry;
import com.lightningpom.gateway.infra.jdbc.session.JdbcAgentSessionTaskStore;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.platform.controlplane.observation.MeteredCommandGateway;
import java.time.Clock;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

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

    @Bean
    AgentSessionTaskStore agentSessionTaskStore(JdbcTemplate jdbc) {
        return new JdbcAgentSessionTaskStore(jdbc);
    }

    @Bean
    AgentSessionTaskCipher agentSessionTaskCipher(CredentialKeyring keys) {
        return new AesGcmAgentSessionTaskCipher(keys);
    }

    @Bean
    AgentSessionRegistry agentSessionRegistry(
            JdbcTemplate jdbc,
            AgentSessionTaskStore tasks,
            AgentSessionTaskCipher cipher,
            UnitOfWork unitOfWork,
            @Qualifier("agentClusterInstanceId") String instanceId) {
        return new JdbcAgentSessionRegistry(jdbc, tasks, cipher, unitOfWork, instanceId);
    }

    @Bean
    LocalAgentCommandTransport localAgentCommandTransport(
            AgentSessionHandler handler, CommandAbortStore aborts, ExpiredInstructionCounter expiredInstructions) {
        return new LocalAgentCommandTransport(new WebSocketCommandGateway(handler, aborts, expiredInstructions));
    }

    @Bean
    ClusteredAgentCommandTransport clusteredAgentCommandTransport(
            LocalAgentCommandTransport transport,
            AgentSessionHandler sessions,
            AgentSessionRegistry registry,
            AgentSessionTaskStore tasks,
            AgentSessionTaskCipher cipher,
            Clock clock,
            @Qualifier("agentClusterInstanceId") String instanceId,
            @Value("${lightningpom.agent.cluster.max-pending-commands:256}") int maxPending) {
        return new ClusteredAgentCommandTransport(new ClusteredCommandGateway(
                transport.gateway(), sessions, registry, tasks, cipher, clock, instanceId, maxPending));
    }

    @Bean(destroyMethod = "close")
    AgentSessionTaskDispatcher agentSessionTaskDispatcher(
            AgentSessionTaskStore tasks,
            AgentSessionRegistry registry,
            AgentSessionTaskCipher cipher,
            AgentStore agents,
            AgentSessionHandler sessions,
            LocalAgentCommandTransport transport,
            ClusteredAgentCommandTransport origin,
            Clock clock,
            @Qualifier("agentClusterInstanceId") String instanceId,
            @Value("${lightningpom.agent.cluster.task-claim-limit:32}") int claimLimit,
            @Value("${lightningpom.agent.cluster.task-workers:64}") int maxWorkers,
            @Value("${lightningpom.agent.cluster.task-lease-millis:30000}") long leaseMillis,
            @Value("${lightningpom.agent.cluster.task-retention-millis:86400000}") long retentionMillis,
            ControlPlaneMetrics metrics) {
        return new AgentSessionTaskDispatcher(
                tasks,
                registry,
                cipher,
                agents,
                sessions,
                transport.gateway(),
                origin.gateway(),
                clock,
                instanceId,
                claimLimit,
                maxWorkers,
                leaseMillis,
                retentionMillis,
                metrics);
    }
}

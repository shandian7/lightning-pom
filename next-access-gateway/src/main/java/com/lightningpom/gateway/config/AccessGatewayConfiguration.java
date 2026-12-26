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
package com.lightningpom.gateway.config;

import com.lightningpom.controlplane.application.UsageStatsService;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.ExpiredInstructionCounter;
import com.lightningpom.core.port.AgentSessionCloser;
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.core.port.AgentUpgradeGateway;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.DockerSwarmGateway;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.port.ServiceGateway;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.system.UsageStatsStore;
import com.lightningpom.core.transfer.TransferReconciler;
import com.lightningpom.core.usecase.ReadOpsSummaryUseCase;
import com.lightningpom.credential.SingleUseNonceStore;
import com.lightningpom.gateway.controlplane.config.AgentSessionConfiguration;
import com.lightningpom.gateway.controlplane.session.AgentSessionHandler;
import com.lightningpom.gateway.controlplane.session.LocalAgentSessionRegistry;
import com.lightningpom.gateway.controlplane.session.MetricSampleSink;
import com.lightningpom.gateway.controlplane.session.WebSocketAgentUpgradeGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketBuildGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketCommandGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketDockerGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketServiceGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketSwarmGateway;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.platform.controlplane.observation.MeteredCommandGateway;
import com.lightningpom.session.FrameCodec;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
public class AccessGatewayConfiguration {

    @Bean
    ServiceGateway serviceGateway(AgentSessionHandler sessions) {
        return new WebSocketServiceGateway(sessions);
    }

    @Bean
    AgentUpgradeGateway agentUpgradeGateway(AgentSessionHandler handler, Duration agentUpgradeObservationWindow) {
        return new WebSocketAgentUpgradeGateway(
                handler, Duration.ofSeconds(30), agentUpgradeObservationWindow, Duration.ofSeconds(30));
    }

    @Bean
    BuildGateway buildGateway(AgentStore agents, AgentSessionHandler sessions, ApplicationEventPublisher events) {
        return new WebSocketBuildGateway(agents, sessions, events);
    }

    @Bean
    @Profile("!cluster")
    AgentSessionRegistry localAgentSessionRegistry(AgentStore agents) {
        return new LocalAgentSessionRegistry(agents);
    }

    /**
     * The metric samples arrive on the socket this service holds, but the rows that keep them belong to
     * the observability service. A deployment with no observability service beside it keeps no history:
     * the port says so itself, and the live session still reports its latest value.
     */
    @Bean
    @ConditionalOnMissingBean
    MetricSampleSink metricSampleSink() {
        return MetricSampleSink.disabled();
    }

    /**
     * The platform read about itself: the roster, the transfers and the audit gaps in one call. The
     * counters are the instance-wide ones, so the page reports the same number the dispatch path ticks.
     */
    @Bean
    ReadOpsSummaryUseCase readOpsSummaryUseCase(
            UserStore users,
            AgentStore agents,
            TransferLedger ledger,
            ExpiredInstructionCounter expiredInstructions,
            AuditGapCounter auditGaps) {
        return new ReadOpsSummaryUseCase(users, agents, ledger, expiredInstructions, auditGaps);
    }

    /** The daily usage timeline the operations page reads. */
    @Bean
    UsageStatsService usageStatsService(UsageStatsStore usageStats) {
        return new UsageStatsService(usageStats);
    }

    @Bean
    AgentSessionHandler agentSessionHandler(
            FrameCodec codec,
            AgentStore agents,
            SingleUseNonceStore nonces,
            @Value("${lightningpom.agent.heartbeat-interval-millis:15000}") long heartbeatIntervalMillis,
            CommandAbortStore aborts,
            RunningCommandStore running,
            TransferReconciler transferReconciler,
            ControlPlaneMetrics metrics,
            MetricSampleSink metricHistory,
            AgentSessionRegistry registry) {
        return new AgentSessionHandler(
                codec,
                agents,
                nonces,
                heartbeatIntervalMillis,
                aborts,
                running,
                transferReconciler,
                metrics,
                metricHistory,
                registry);
    }

    @Bean
    InitializingBean buildCancellationAckWiring(AgentSessionHandler handler, BuildRunStore runs, Clock clock) {
        return () -> handler.stageExitAcks((agent, ack) -> {
            try {
                runs.acknowledgeCancel(
                        agent.tenant(),
                        UUID.fromString(ack.runId()),
                        ack.ackToken(),
                        ack.result(),
                        ack.descendantsExited(),
                        clock.instant());
            } catch (IllegalArgumentException bestEffortFailure) {
                // Pipeline runs have their own stage-run acknowledgement consumer.

                System.getLogger(AgentSessionConfiguration.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
            }
        });
    }

    /**
     * The socket gateway with the outcome counters around it. The decorator is what the bean graph sees; the
     * delivery suites still construct the raw gateway, because its wire behaviour is what they are about.
     */
    @Bean
    @Profile("!cluster")
    CommandGateway commandGateway(
            AgentSessionHandler handler,
            CommandAbortStore aborts,
            ExpiredInstructionCounter expiredInstructions,
            ControlPlaneMetrics metrics) {
        return new MeteredCommandGateway(new WebSocketCommandGateway(handler, aborts, expiredInstructions), metrics);
    }

    @Bean
    DockerGateway dockerGateway(AgentSessionHandler handler) {
        return new WebSocketDockerGateway(handler);
    }

    @Bean
    DockerSwarmGateway dockerSwarmGateway(AgentSessionHandler handler) {
        return new WebSocketSwarmGateway(handler);
    }

    /** Ends the live agent command sockets of a suspended tenant; see {@link SetTenantStatusUseCase}. */
    @Bean
    AgentSessionCloser agentSessionCloser(AgentSessionHandler handler) {
        return handler::closeTenant;
    }

    @Bean
    MeterBinder agentSessionGauges(AgentSessionHandler handler) {
        return registry -> {
            Gauge.builder(ControlPlaneMetrics.AGENT_SESSIONS_ACTIVE, handler, AgentSessionHandler::activeSessionCount)
                    .description("authenticated agent sessions this instance holds")
                    .register(registry);
            Gauge.builder(ControlPlaneMetrics.AGENT_CONNECTIONS_OPEN, handler, AgentSessionHandler::openConnectionCount)
                    .description("agent-endpoint transports open right now, handshaking included")
                    .register(registry);
            Gauge.builder(ControlPlaneMetrics.AGENT_CPU_PERCENT, handler, AgentSessionHandler::averageCpuPercent)
                    .description("average CPU percent across agents that sent a sample")
                    .register(registry);
            Gauge.builder(
                            ControlPlaneMetrics.AGENT_MEMORY_USED_RATIO,
                            handler,
                            AgentSessionHandler::averageMemoryUsedRatio)
                    .description("average used-memory ratio across agents that sent a sample")
                    .register(registry);
            Gauge.builder(ControlPlaneMetrics.AGENT_DISK_USED_RATIO, handler, AgentSessionHandler::averageDiskUsedRatio)
                    .description("average used-disk ratio across agents that sent a sample")
                    .register(registry);
            Gauge.builder(ControlPlaneMetrics.AGENT_LOAD1, handler, AgentSessionHandler::averageLoad1)
                    .description("average one-minute load across agents that sent a sample")
                    .register(registry);
            Gauge.builder(ControlPlaneMetrics.AGENT_PROCESSES, handler, AgentSessionHandler::averageProcessCount)
                    .description("average process count across agents that sent a sample")
                    .register(registry);
            Gauge.builder(ControlPlaneMetrics.AGENT_METRICS_SAMPLES, handler, AgentSessionHandler::metricsSamples)
                    .description("agent sessions that have sent at least one host sample")
                    .register(registry);
        };
    }
}

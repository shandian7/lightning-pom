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
import com.lightningpom.controlplane.session.ProgressWatch;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.ExpiredInstructionCounter;
import com.lightningpom.core.port.AgentSessionCloser;
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.core.port.AgentSessionTaskCipher;
import com.lightningpom.core.port.AgentSessionTaskStore;
import com.lightningpom.core.port.AgentUpgradeGateway;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.DockerSwarmGateway;
import com.lightningpom.core.port.FileBrowseGateway;
import com.lightningpom.core.port.FileDeleteGateway;
import com.lightningpom.core.port.FilePullGateway;
import com.lightningpom.core.port.FilePushGateway;
import com.lightningpom.core.port.FileTransferControl;
import com.lightningpom.core.port.FileWriteGateway;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.port.ServiceGateway;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.system.UsageStatsStore;
import com.lightningpom.core.transfer.TransferReconciler;
import com.lightningpom.core.usecase.ReadOpsSummaryUseCase;
import com.lightningpom.credential.SingleUseNonceStore;
import com.lightningpom.gateway.controlplane.application.AgentSessionTaskDispatcher;
import com.lightningpom.gateway.controlplane.config.AgentSessionConfiguration;
import com.lightningpom.gateway.controlplane.config.ClusteredAgentCommandTransport;
import com.lightningpom.gateway.controlplane.config.LocalAgentCommandTransport;
import com.lightningpom.gateway.controlplane.crypto.AesGcmAgentSessionTaskCipher;
import com.lightningpom.gateway.controlplane.session.AgentSessionHandler;
import com.lightningpom.gateway.controlplane.session.CancelWatch;
import com.lightningpom.gateway.controlplane.session.ClusteredCommandGateway;
import com.lightningpom.gateway.controlplane.session.LocalAgentSessionRegistry;
import com.lightningpom.gateway.controlplane.session.MetricSampleSink;
import com.lightningpom.gateway.controlplane.session.TransferSpool;
import com.lightningpom.gateway.controlplane.session.WebSocketAgentUpgradeGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketBuildGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketCommandGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketDockerGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketFileBrowseGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketFileDeleteGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketFilePullGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketFilePushGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketFileTransfers;
import com.lightningpom.gateway.controlplane.session.WebSocketFileWriteGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketServiceGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketSwarmGateway;
import com.lightningpom.gateway.infra.jdbc.session.JdbcAgentSessionRegistry;
import com.lightningpom.gateway.infra.jdbc.session.JdbcAgentSessionTaskStore;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.platform.controlplane.observation.MeteredCommandGateway;
import com.lightningpom.platform.controlplane.observation.MeteredFilePullGateway;
import com.lightningpom.platform.controlplane.observation.MeteredFilePushGateway;
import com.lightningpom.protocol.FileOpen;
import com.lightningpom.session.FrameCodec;
import com.lightningpom.session.transfer.PartialTransfer;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
public class AccessGatewayConfiguration {

    @Bean
    CancelWatch cancelWatch(TransferLedger ledger) {
        // Both deliveries wire this, and only cluster needs it: a standalone box drives every transfer it
        // has recorded an instruction for, so the read always finds nothing and costs one tick. Sharing the
        // driver code is worth the idle read — the alternative is two gateway implementations that differ
        // exactly where a cancel is concerned.
        return new CancelWatch(ledger);
    }

    /**
     * The push sender's block size is bounded by the protocol: anything larger could not fit one frame, so
     * a mistyped property is a startup failure rather than a transfer that dies on its third block.
     */
    @Bean
    FilePushGateway filePushGateway(
            AgentSessionHandler handler,
            CancelWatch cancels,
            ProgressWatch progress,
            @Value("${lightningpom.transfer.chunk-bytes:131072}") int chunkBytes,
            @Value("${lightningpom.transfer.expiry-hours:4}") long expiryHours,
            ControlPlaneMetrics metrics) {
        if (chunkBytes < PartialTransfer.MIN_CHUNK_BYTES || chunkBytes > FileOpen.MAX_CHUNK_BYTES) {
            throw new IllegalArgumentException("lightningpom.transfer.chunk-bytes must be between "
                    + PartialTransfer.MIN_CHUNK_BYTES + " and "
                    + FileOpen.MAX_CHUNK_BYTES + ", got " + chunkBytes);
        }
        if (expiryHours <= 0) {
            throw new IllegalArgumentException("lightningpom.transfer.expiry-hours must be positive");
        }
        return new MeteredFilePushGateway(
                new WebSocketFilePushGateway(handler, cancels, progress, chunkBytes, Duration.ofHours(expiryHours)),
                metrics);
    }

    /**
     * A pull is received on the control plane, so it needs somewhere to hold the blocks until the whole
     * file verifies. That directory is machine state, not user data, and it defaults out of the way of the
     * SQLite file and the deployment directory.
     */
    @Bean
    TransferSpool transferSpool(@Value("${lightningpom.transfer.spool-directory:}") String spool) {
        return new TransferSpool(spoolDirectory(spool));
    }

    private static java.nio.file.Path spoolDirectory(String configured) {
        return configured == null || configured.isBlank()
                ? java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "lightningpom-file-spool")
                : java.nio.file.Path.of(configured);
    }

    @Bean
    FilePullGateway filePullGateway(
            AgentSessionHandler handler,
            TransferSpool spool,
            CancelWatch cancels,
            ProgressWatch progress,
            @Value("${lightningpom.transfer.chunk-bytes:131072}") int chunkBytes,
            @Value("${lightningpom.transfer.expiry-hours:4}") long expiryHours,
            @Value("${lightningpom.transfer.reply-timeout-millis:30000}") long replyTimeoutMillis,
            @Value("${lightningpom.transfer.max-file-bytes:268435456}") long maxFileBytes,
            ControlPlaneMetrics metrics) {
        // The spool object rather than its path: the gateway now also has to be able to take back what an
        // interrupted download left in it, and that rule belongs to the spool, not to the session driver.
        // The byte ceiling is passed as well as owned by the spool: a pull's size is not known until the agent
        // answers with its own declaration, so only this driver can refuse it before a partial exists.
        return new MeteredFilePullGateway(
                new WebSocketFilePullGateway(
                        handler,
                        spool,
                        cancels,
                        progress,
                        chunkBytes,
                        Duration.ofHours(expiryHours),
                        Duration.ofMillis(replyTimeoutMillis),
                        maxFileBytes),
                metrics);
    }

    /**
     * The third door of the file channel: taking a file back off a machine.
     *
     * <p>A release can put a file on a machine and a rollback has to be able to take it away again, so the
     * deletion travels over the same session the transfer did. It carries no meters of its own: one unlink
     * is not a byte flow, and the audit the rollback writes is the record that matters.
     */
    @Bean
    FileDeleteGateway fileDeleteGateway(AgentSessionHandler handler) {
        return new WebSocketFileDeleteGateway(handler);
    }

    /** Read-only browsing of an agent's roots; it has its own deadline because no bytes stream. */
    @Bean
    FileBrowseGateway fileBrowseGateway(AgentSessionHandler handler) {
        return new WebSocketFileBrowseGateway(handler);
    }

    @Bean
    FileWriteGateway fileWriteGateway(AgentSessionHandler handler) {
        return new WebSocketFileWriteGateway(handler);
    }

    /**
     * The cancel travels on the same session the transfer is using, which is why it can only reach a transfer
     * this instance is driving: there is no second channel, and no pretending one instance can stop a socket
     * it does not hold.
     */
    @Bean
    FileTransferControl fileTransferControl(AgentSessionHandler handler) {
        return new WebSocketFileTransfers(handler);
    }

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
    @Profile("cluster")
    AgentSessionTaskStore agentSessionTaskStore(JdbcTemplate jdbc) {
        return new JdbcAgentSessionTaskStore(jdbc);
    }

    @Bean
    @Profile("cluster")
    AgentSessionTaskCipher agentSessionTaskCipher(CredentialKeyring keys) {
        return new AesGcmAgentSessionTaskCipher(keys);
    }

    @Bean
    @Profile("cluster")
    AgentSessionRegistry agentSessionRegistry(
            JdbcTemplate jdbc,
            AgentSessionTaskStore tasks,
            AgentSessionTaskCipher cipher,
            UnitOfWork unitOfWork,
            @Qualifier("agentClusterInstanceId") String instanceId) {
        return new JdbcAgentSessionRegistry(jdbc, tasks, cipher, unitOfWork, instanceId);
    }

    @Bean
    @Profile("cluster")
    LocalAgentCommandTransport localAgentCommandTransport(
            AgentSessionHandler handler, CommandAbortStore aborts, ExpiredInstructionCounter expiredInstructions) {
        return new LocalAgentCommandTransport(new WebSocketCommandGateway(handler, aborts, expiredInstructions));
    }

    @Bean
    @Profile("cluster")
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
    @Profile("cluster")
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

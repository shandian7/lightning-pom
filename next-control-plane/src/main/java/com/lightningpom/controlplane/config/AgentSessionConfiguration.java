package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.application.VirtualThreadCommandRunExecutor;
import com.lightningpom.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.controlplane.observation.MeteredCommandGateway;
import com.lightningpom.controlplane.session.AgentSessionHandler;
import com.lightningpom.controlplane.session.LocalAgentSessionRegistry;
import com.lightningpom.controlplane.session.WebSocketCommandGateway;
import com.lightningpom.controlplane.session.WebSocketDockerGateway;
import com.lightningpom.controlplane.session.WebSocketSwarmGateway;
import com.lightningpom.core.agent.AgentLabelStore;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.command.CommandRunExecutor;
import com.lightningpom.core.command.CommandRunStore;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.enroll.RegisterAgentUseCase;
import com.lightningpom.core.enroll.RegisterRunnerUseCase;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.ExpiredInstructionCounter;
import com.lightningpom.core.port.AgentSessionCloser;
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.DockerSwarmGateway;
import com.lightningpom.core.port.MetricHistoryStore;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.CommandGuardPolicy;
import com.lightningpom.core.transfer.TransferReconciler;
import com.lightningpom.core.usecase.AbortCommandUseCase;
import com.lightningpom.core.usecase.ChangeContainerStateUseCase;
import com.lightningpom.core.usecase.ChangeSwarmClusterUseCase;
import com.lightningpom.core.usecase.ChangeSwarmServiceUseCase;
import com.lightningpom.core.usecase.CreateEnrollmentCodeUseCase;
import com.lightningpom.core.usecase.DeleteAgentLabelUseCase;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.core.usecase.ListAgentLabelsUseCase;
import com.lightningpom.core.usecase.ListAgentsUseCase;
import com.lightningpom.core.usecase.ListDockerContainersUseCase;
import com.lightningpom.core.usecase.ListDockerImagesUseCase;
import com.lightningpom.core.usecase.ListDockerNetworksUseCase;
import com.lightningpom.core.usecase.ListDockerVolumesUseCase;
import com.lightningpom.core.usecase.ListRunningCommandsUseCase;
import com.lightningpom.core.usecase.ListSwarmNodesUseCase;
import com.lightningpom.core.usecase.ListSwarmServicesUseCase;
import com.lightningpom.core.usecase.ListSwarmTasksUseCase;
import com.lightningpom.core.usecase.OpenDockerExecUseCase;
import com.lightningpom.core.usecase.OpenDockerLogsUseCase;
import com.lightningpom.core.usecase.OpenSwarmLogsUseCase;
import com.lightningpom.core.usecase.ReadFiledAbortUseCase;
import com.lightningpom.core.usecase.RevokeAgentUseCase;
import com.lightningpom.core.usecase.SetAgentLabelUseCase;
import com.lightningpom.core.usecase.StartCommandRunUseCase;
import com.lightningpom.core.usecase.UpsertSwarmServiceUseCase;
import com.lightningpom.core.usecase.ViewCommandRunUseCase;
import com.lightningpom.credential.SingleUseNonceStore;
import com.lightningpom.infra.jdbc.DatabaseVendor;
import com.lightningpom.infra.jdbc.agent.JdbcAgentLabelStore;
import com.lightningpom.session.FrameCodec;
import java.time.Clock;
import java.util.Arrays;
import java.util.UUID;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The machines and their session: the wire codec both sides of the socket share, the challenge
 * material an agent's identity stands on, the handler that holds each outbound connection, and the
 * use cases that enroll a machine, command it, or take it back.
 */
@Configuration(proxyBeanMethods = false)
public class AgentSessionConfiguration {

    @Bean
    FrameCodec frameCodec() {
        return new FrameCodec();
    }

    @Bean
    SingleUseNonceStore singleUseNonceStore() {
        return new SingleUseNonceStore();
    }

    @Bean
    @Profile("!cluster")
    AgentSessionRegistry localAgentSessionRegistry(AgentStore agents) {
        return new LocalAgentSessionRegistry(agents);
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
            MetricHistoryStore metricHistory,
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

    @Bean
    TransferReconciler transferReconciler(TransferLedger ledger, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new TransferReconciler(ledger, audit, unitOfWork);
    }

    @Bean
    ExpiredInstructionCounter expiredInstructionCounter() {
        return new ExpiredInstructionCounter();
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

    @Bean
    ListSwarmNodesUseCase listSwarmNodesUseCase(AgentStore agents, DockerSwarmGateway swarm) {
        return new ListSwarmNodesUseCase(agents, swarm);
    }

    @Bean
    ListSwarmServicesUseCase listSwarmServicesUseCase(AgentStore agents, DockerSwarmGateway swarm) {
        return new ListSwarmServicesUseCase(agents, swarm);
    }

    @Bean
    ListSwarmTasksUseCase listSwarmTasksUseCase(AgentStore agents, DockerSwarmGateway swarm) {
        return new ListSwarmTasksUseCase(agents, swarm);
    }

    @Bean
    ChangeContainerStateUseCase changeContainerStateUseCase(
            AgentStore agents,
            DockerGateway docker,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new ChangeContainerStateUseCase(agents, docker, audit, unitOfWork, auditGaps);
    }

    @Bean
    ChangeSwarmServiceUseCase changeSwarmServiceUseCase(
            AgentStore agents,
            DockerSwarmGateway swarm,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new ChangeSwarmServiceUseCase(agents, swarm, audit, unitOfWork, auditGaps);
    }

    @Bean
    OpenSwarmLogsUseCase openSwarmLogsUseCase(AgentStore agents, DockerSwarmGateway swarm) {
        return new OpenSwarmLogsUseCase(agents, swarm);
    }

    @Bean
    ChangeSwarmClusterUseCase changeSwarmClusterUseCase(
            AgentStore agents,
            DockerSwarmGateway swarm,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new ChangeSwarmClusterUseCase(agents, swarm, audit, unitOfWork, auditGaps);
    }

    @Bean
    UpsertSwarmServiceUseCase upsertSwarmServiceUseCase(
            AgentStore agents,
            DockerSwarmGateway swarm,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new UpsertSwarmServiceUseCase(agents, swarm, audit, unitOfWork, auditGaps);
    }

    @Bean
    ListDockerContainersUseCase listDockerContainersUseCase(AgentStore agents, DockerGateway docker) {
        return new ListDockerContainersUseCase(agents, docker);
    }

    @Bean
    ListDockerImagesUseCase listDockerImagesUseCase(AgentStore agents, DockerGateway docker) {
        return new ListDockerImagesUseCase(agents, docker);
    }

    @Bean
    ListDockerNetworksUseCase listDockerNetworksUseCase(AgentStore agents, DockerGateway docker) {
        return new ListDockerNetworksUseCase(agents, docker);
    }

    @Bean
    ListDockerVolumesUseCase listDockerVolumesUseCase(AgentStore agents, DockerGateway docker) {
        return new ListDockerVolumesUseCase(agents, docker);
    }

    @Bean
    OpenDockerLogsUseCase openDockerLogsUseCase(AgentStore agents, DockerGateway docker) {
        return new OpenDockerLogsUseCase(agents, docker);
    }

    @Bean
    OpenDockerExecUseCase openDockerExecUseCase(
            AgentStore agents, DockerGateway docker, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new OpenDockerExecUseCase(agents, docker, audit, unitOfWork);
    }

    @Bean
    ReadFiledAbortUseCase readFiledAbortUseCase(CommandAbortStore aborts) {
        return new ReadFiledAbortUseCase(aborts);
    }

    @Bean
    ListRunningCommandsUseCase listRunningCommandsUseCase(RunningCommandStore running, AgentStore agents) {
        return new ListRunningCommandsUseCase(running, agents);
    }

    @Bean
    AbortCommandUseCase abortCommandUseCase(
            AgentStore agents,
            CommandGateway commands,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new AbortCommandUseCase(agents, commands, audit, unitOfWork, auditGaps);
    }

    /**
     * The deployment's optional deny policy (P2#15). Off by default: an empty list means no argv is refused.
     * A comma-separated list opts in to a speed bump against a mistyped dangerous literal - explicitly not a
     * security boundary, since anything with a shell can reconstitute a denied command.
     */
    @Bean
    CommandGuardPolicy commandGuardPolicy(
            @Value("${lightningpom.command.guard-enabled:false}") boolean enabled,
            @Value("${lightningpom.command.denied-argv:}") String deniedArgv) {
        return new CommandGuardPolicy(
                enabled,
                Arrays.stream(deniedArgv.split(","))
                        .map(String::trim)
                        .filter(entry -> !entry.isEmpty())
                        .toList());
    }

    @Bean
    DispatchCommandUseCase dispatchCommandUseCase(
            AgentStore agents,
            CommandGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps,
            CommandGuardPolicy commandGuardPolicy) {
        return new DispatchCommandUseCase(agents, gateway, audit, unitOfWork, auditGaps, commandGuardPolicy);
    }

    /** One virtual thread per run: the wait is on a socket, not on a platform thread. A semaphore caps how
     * many run at once so a large fleet cannot open unbounded concurrent socket waits. */
    @Bean(destroyMethod = "close")
    CommandRunExecutor commandRunExecutor(@Value("${lightningpom.command.max-running:256}") int maxRunning) {
        return new VirtualThreadCommandRunExecutor(maxRunning);
    }

    @Bean
    StartCommandRunUseCase startCommandRunUseCase(
            AgentStore agents,
            DispatchCommandUseCase dispatch,
            CommandRunStore runs,
            CommandRunExecutor executor,
            Clock clock) {
        return new StartCommandRunUseCase(agents, dispatch, runs, executor, clock);
    }

    @Bean
    ViewCommandRunUseCase viewCommandRunUseCase(CommandRunStore runs) {
        return new ViewCommandRunUseCase(runs);
    }

    @Bean
    RegisterAgentUseCase registerAgentUseCase(
            EnrollmentCodeStore codes, AgentStore agents, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new RegisterAgentUseCase(codes, agents, audit, unitOfWork);
    }

    @Bean
    RegisterRunnerUseCase registerRunnerUseCase(
            EnrollmentCodeStore codes, AgentStore agents, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new RegisterRunnerUseCase(codes, agents, audit, unitOfWork);
    }

    @Bean
    CreateEnrollmentCodeUseCase createEnrollmentCodeUseCase(
            EnrollmentCodeStore codes, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new CreateEnrollmentCodeUseCase(codes, audit, unitOfWork);
    }

    @Bean
    ListAgentsUseCase listAgentsUseCase(AgentStore agents) {
        return new ListAgentsUseCase(agents);
    }

    @Bean
    AgentLabelStore agentLabelStore(JdbcTemplate jdbc, DatabaseVendor vendor) {
        return new JdbcAgentLabelStore(jdbc, vendor == DatabaseVendor.MYSQL);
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

    /** Ends the live agent command sockets of a suspended tenant; see {@link SetTenantStatusUseCase}. */
    @Bean
    AgentSessionCloser agentSessionCloser(AgentSessionHandler handler) {
        return handler::closeTenant;
    }

    @Bean
    RevokeAgentUseCase revokeAgentUseCase(
            AgentStore agents,
            CommandGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AgentSessionRegistry registry) {
        return new RevokeAgentUseCase(agents, gateway, audit, unitOfWork, registry);
    }
}

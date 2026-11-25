package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.pipeline.PipelineCancellationAudit;
import com.lightningpom.controlplane.pipeline.PipelineReconciler;
import com.lightningpom.controlplane.session.AgentSessionHandler;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildConfigStore;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.pipeline.PipelineValidator;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptStore;
import com.lightningpom.core.usecase.ManagePipelinesUseCase;
import com.lightningpom.core.usecase.RunPipelineUseCase;
import com.lightningpom.core.usecase.ViewPipelineUseCase;
import com.lightningpom.infra.jdbc.DatabaseVendor;
import com.lightningpom.infra.jdbc.pipeline.JdbcPipelineStore;
import java.time.Duration;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** Phase-one pipeline persistence, validation and use-case wiring. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineConfiguration {

    @Bean
    PipelineStore pipelineStore(
            JdbcTemplate jdbc, DatabaseVendor vendor, PlatformTransactionManager transactionManager) {
        return new JdbcPipelineStore(jdbc, vendor, transactionManager);
    }

    @Bean
    PipelineValidator pipelineValidator(
            BuildConfigStore builds,
            GitRepositoryStore repositories,
            ScriptStore scripts,
            AlertChannelStore channels,
            AgentStore agents,
            AssetStore assets) {
        return new PipelineValidator(builds, repositories, scripts, channels, agents, assets);
    }

    @Bean
    ManagePipelinesUseCase managePipelinesUseCase(
            PipelineStore store, PipelineValidator validator, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new ManagePipelinesUseCase(store, validator, audit, unitOfWork);
    }

    @Bean
    RunPipelineUseCase runPipelineUseCase(
            PipelineStore store,
            PipelineValidator validator,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            @Value("${lightningpom.pipeline.queue-lease-seconds:60}") Duration queueLease,
            @Value("${lightningpom.pipeline.cancel-ack-timeout-seconds:60}") Duration cancelAckTimeout,
            @Value("${lightningpom.pipeline.notify.delivery-failure-affects-run:false}")
                    boolean deliveryFailureAffectsRun) {
        return new RunPipelineUseCase(
                store, validator, audit, unitOfWork, queueLease, cancelAckTimeout, deliveryFailureAffectsRun);
    }

    @Bean
    ViewPipelineUseCase viewPipelineUseCase(PipelineStore store) {
        return new ViewPipelineUseCase(store);
    }

    @Bean
    InitializingBean pipelineStageExitAckWiring(AgentSessionHandler handler, PipelineCancellationAudit cancellations) {
        return () -> handler.stageExitAcks(cancellations::acknowledge);
    }

    @Bean
    InitializingBean pipelineAgentReconnectWiring(AgentSessionHandler handler, PipelineReconciler reconciler) {
        return () -> handler.agentReconnects(reconciler::reconcileAgent);
    }

    /** The runner's own report of what it still runs; the other half of the reconnect reconciliation. */
    @Bean
    InitializingBean pipelineStageActivityWiring(AgentSessionHandler handler, PipelineReconciler reconciler) {
        return () -> handler.stageActivities(reconciler::reconcileActivity);
    }
}

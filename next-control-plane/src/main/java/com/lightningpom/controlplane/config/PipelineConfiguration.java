package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.pipeline.PipelineCancellationAudit;
import com.lightningpom.controlplane.pipeline.PipelineCronScheduler;
import com.lightningpom.controlplane.pipeline.PipelineReconciler;
import com.lightningpom.controlplane.pipeline.StorePipelineTemplateBindingCatalog;
import com.lightningpom.controlplane.session.AgentSessionHandler;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildConfigStore;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.invite.CrossTenantInviteStore;
import com.lightningpom.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.core.pipeline.PipelineApprovalStore;
import com.lightningpom.core.pipeline.PipelineArtifactStore;
import com.lightningpom.core.pipeline.PipelineChainEnqueuer;
import com.lightningpom.core.pipeline.PipelineChainStore;
import com.lightningpom.core.pipeline.PipelineCrossTenantArtifactLinkStore;
import com.lightningpom.core.pipeline.PipelineCrossTenantRunLinkStore;
import com.lightningpom.core.pipeline.PipelineDefinitionQueries;
import com.lightningpom.core.pipeline.PipelineDefinitionRevisionStore;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.core.pipeline.PipelineGraphValidator;
import com.lightningpom.core.pipeline.PipelineLogStore;
import com.lightningpom.core.pipeline.PipelineRunQueries;
import com.lightningpom.core.pipeline.PipelineRunStore;
import com.lightningpom.core.pipeline.PipelineSimulationStore;
import com.lightningpom.core.pipeline.PipelineStageQueries;
import com.lightningpom.core.pipeline.PipelineStageStore;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.pipeline.PipelineSubPipelineCallResolver;
import com.lightningpom.core.pipeline.PipelineSubRunEventStore;
import com.lightningpom.core.pipeline.PipelineTemplateBindingCatalog;
import com.lightningpom.core.pipeline.PipelineTemplateShareStore;
import com.lightningpom.core.pipeline.PipelineTemplateStore;
import com.lightningpom.core.pipeline.PipelineTriggerStore;
import com.lightningpom.core.pipeline.PipelineValidator;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptStore;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.usecase.DecidePipelineApprovalUseCase;
import com.lightningpom.core.usecase.ManageCrossTenantInvitesUseCase;
import com.lightningpom.core.usecase.ManagePipelineChainsUseCase;
import com.lightningpom.core.usecase.ManagePipelineGrantsUseCase;
import com.lightningpom.core.usecase.ManagePipelineQuotaUseCase;
import com.lightningpom.core.usecase.ManagePipelineTemplateSharesUseCase;
import com.lightningpom.core.usecase.ManagePipelineTemplatesUseCase;
import com.lightningpom.core.usecase.ManagePipelineTriggersUseCase;
import com.lightningpom.core.usecase.ManagePipelinesUseCase;
import com.lightningpom.core.usecase.ReadPipelineRerunSourceUseCase;
import com.lightningpom.core.usecase.ReceivePipelineHookUseCase;
import com.lightningpom.core.usecase.RetryPipelineStageUseCase;
import com.lightningpom.core.usecase.RunPipelineDeps;
import com.lightningpom.core.usecase.RunPipelineUseCase;
import com.lightningpom.core.usecase.SimulatePipelineUseCase;
import com.lightningpom.core.usecase.ViewPipelineUseCase;
import com.lightningpom.infra.jdbc.DatabaseVendor;
import com.lightningpom.infra.jdbc.invite.JdbcCrossTenantInviteStore;
import com.lightningpom.infra.jdbc.pipeline.JdbcPipelineAdmissionStore;
import com.lightningpom.infra.jdbc.pipeline.JdbcPipelineApprovalStore;
import com.lightningpom.infra.jdbc.pipeline.JdbcPipelineChainStore;
import com.lightningpom.infra.jdbc.pipeline.JdbcPipelineCrossTenantArtifactLinkStore;
import com.lightningpom.infra.jdbc.pipeline.JdbcPipelineCrossTenantRunLinkStore;
import com.lightningpom.infra.jdbc.pipeline.JdbcPipelineDefinitionRevisionStore;
import com.lightningpom.infra.jdbc.pipeline.JdbcPipelineGrantStore;
import com.lightningpom.infra.jdbc.pipeline.JdbcPipelineSimulationStore;
import com.lightningpom.infra.jdbc.pipeline.JdbcPipelineStore;
import com.lightningpom.infra.jdbc.pipeline.JdbcPipelineSubRunEventStore;
import com.lightningpom.infra.jdbc.pipeline.JdbcPipelineTemplateShareStore;
import com.lightningpom.infra.jdbc.pipeline.JdbcPipelineTemplateStore;
import com.lightningpom.infra.jdbc.pipeline.JdbcPipelineTriggerStore;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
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
    PipelineTemplateStore pipelineTemplateStore(JdbcTemplate jdbc) {
        return new JdbcPipelineTemplateStore(jdbc);
    }

    @Bean
    PipelineAdmissionStore pipelineAdmissionStore(JdbcTemplate jdbc, DatabaseVendor vendor) {
        return new JdbcPipelineAdmissionStore(jdbc, vendor);
    }

    @Bean
    PipelineApprovalStore pipelineApprovalStore(JdbcTemplate jdbc, DatabaseVendor vendor) {
        return new JdbcPipelineApprovalStore(jdbc, vendor);
    }

    @Bean
    PipelineDefinitionRevisionStore pipelineDefinitionRevisionStore(JdbcTemplate jdbc, DatabaseVendor vendor) {
        return new JdbcPipelineDefinitionRevisionStore(jdbc, vendor);
    }

    @Bean
    PipelineChainStore pipelineChainStore(
            JdbcTemplate jdbc, DatabaseVendor vendor, PlatformTransactionManager transactionManager) {
        return new JdbcPipelineChainStore(jdbc, vendor, transactionManager);
    }

    @Bean
    PipelineGrantStore pipelineGrantStore(JdbcTemplate jdbc, DatabaseVendor vendor) {
        return new JdbcPipelineGrantStore(jdbc, vendor);
    }

    @Bean
    PipelineTemplateShareStore pipelineTemplateShareStore(JdbcTemplate jdbc) {
        return new JdbcPipelineTemplateShareStore(jdbc);
    }

    @Bean
    CrossTenantInviteStore crossTenantInviteStore(JdbcTemplate jdbc) {
        return new JdbcCrossTenantInviteStore(jdbc);
    }

    @Bean
    ManageCrossTenantInvitesUseCase manageCrossTenantInvitesUseCase(
            CrossTenantInviteStore invites,
            ManagePipelineGrantsUseCase grants,
            PipelineStore definitions,
            PipelineTemplateShareStore shares,
            PipelineTemplateStore templates,
            PipelineFeatures features,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new ManageCrossTenantInvitesUseCase(
                invites, grants, definitions, shares, templates, features, audit, unitOfWork);
    }

    @Bean
    ReadPipelineRerunSourceUseCase readPipelineRerunSourceUseCase(PipelineStore store) {
        return new ReadPipelineRerunSourceUseCase(store);
    }

    @Bean
    ManagePipelineChainsUseCase managePipelineChainsUseCase(
            PipelineChainStore chains,
            PipelineDefinitionQueries definitions,
            PipelineRunQueries runs,
            PipelineDefinitionRevisionStore revisions,
            PipelineGrantStore grants,
            PipelineFeatures features,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new ManagePipelineChainsUseCase(
                chains, definitions, runs, revisions, grants, features, audit, unitOfWork);
    }

    @Bean
    ManagePipelineQuotaUseCase managePipelineQuotaUseCase(
            PipelineAdmissionStore admission,
            PlatformAdminStore platformAdmins,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new ManagePipelineQuotaUseCase(admission, platformAdmins, audit, unitOfWork);
    }

    @Bean
    ManagePipelineGrantsUseCase managePipelineGrantsUseCase(
            PipelineGrantStore grants,
            PipelineStore definitions,
            TenantStore tenants,
            PipelineFeatures features,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new ManagePipelineGrantsUseCase(grants, definitions, tenants, features, audit, unitOfWork);
    }

    @Bean
    PipelineTemplateBindingCatalog pipelineTemplateBindingCatalog(
            BuildConfigStore builds,
            ScriptStore scripts,
            AlertChannelStore channels,
            AgentStore agents,
            AssetStore assets) {
        return new StorePipelineTemplateBindingCatalog(builds, scripts, channels, agents, assets);
    }

    @Bean
    ManagePipelineTemplateSharesUseCase managePipelineTemplateSharesUseCase(
            PipelineTemplateShareStore shares,
            PipelineTemplateStore templates,
            TenantStore tenants,
            PipelineTemplateBindingCatalog catalog,
            ManagePipelinesUseCase pipelines,
            PipelineFeatures features,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new ManagePipelineTemplateSharesUseCase(
                shares, templates, tenants, catalog, pipelines::createFromTemplate, features, audit, unitOfWork);
    }

    @Bean
    PipelineSubRunEventStore pipelineSubRunEventStore(JdbcTemplate jdbc) {
        return new JdbcPipelineSubRunEventStore(jdbc);
    }

    @Bean
    PipelineCrossTenantRunLinkStore pipelineCrossTenantRunLinkStore(JdbcTemplate jdbc) {
        return new JdbcPipelineCrossTenantRunLinkStore(jdbc);
    }

    @Bean
    PipelineCrossTenantArtifactLinkStore pipelineCrossTenantArtifactLinkStore(JdbcTemplate jdbc) {
        return new JdbcPipelineCrossTenantArtifactLinkStore(jdbc);
    }

    @Bean
    PipelineSimulationStore pipelineSimulationStore(JdbcTemplate jdbc) {
        return new JdbcPipelineSimulationStore(jdbc);
    }

    @Bean
    DecidePipelineApprovalUseCase decidePipelineApprovalUseCase(
            PipelineApprovalStore approvals,
            PipelineStageStore stages,
            PipelineRunStore runs,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            @Value("${lightningpom.pipeline.lease-seconds:90}") Duration lease,
            PipelineChainEnqueuer chainEnqueuer) {
        return new DecidePipelineApprovalUseCase(approvals, stages, runs, audit, unitOfWork, lease, chainEnqueuer);
    }

    @Bean
    PipelineTriggerStore pipelineTriggerStore(JdbcTemplate jdbc) {
        return new JdbcPipelineTriggerStore(jdbc);
    }

    @Bean
    ManagePipelineTriggersUseCase managePipelineTriggersUseCase(
            PipelineTriggerStore triggers,
            PipelineStore definitions,
            BuildHookCipher cipher,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new ManagePipelineTriggersUseCase(triggers, definitions, cipher, audit, unitOfWork);
    }

    @Bean
    ReceivePipelineHookUseCase receivePipelineHookUseCase(
            PipelineTriggerStore triggers, BuildHookCipher cipher, TenantStore tenants, RunPipelineUseCase runs) {
        return new ReceivePipelineHookUseCase(triggers, cipher, tenants, runs);
    }

    @Bean
    PipelineCronScheduler pipelineCronScheduler(
            PipelineTriggerStore triggers,
            RunPipelineUseCase runs,
            TenantStore tenants,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Clock clock,
            @Value("${lightningpom.pipeline.trigger.misfire-grace-seconds:60}") Duration misfireGrace,
            com.lightningpom.controlplane.observation.ControlPlaneMetrics metrics) {
        return new PipelineCronScheduler(triggers, runs, tenants, audit, unitOfWork, clock, misfireGrace, metrics);
    }

    @Bean
    ManagePipelineTemplatesUseCase managePipelineTemplatesUseCase(
            PipelineTemplateStore templates,
            ManagePipelinesUseCase definitions,
            PipelineValidator validator,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new ManagePipelineTemplatesUseCase(templates, definitions, validator, audit, unitOfWork);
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
    PipelineFeatures pipelineFeatures(Environment environment) {
        return new PipelineFeatures(
                enabled(environment, "orchestration"),
                enabled(environment, "dag"),
                enabled(environment, "joins"),
                enabled(environment, "conditions"),
                enabled(environment, "matrix"),
                enabled(environment, "loops"),
                enabled(environment, "subpipelines"),
                enabled(environment, "chains"),
                enabled(environment, "cross-tenant"),
                enabled(environment, "cross-tenant.templates"),
                enabled(environment, "graph-editor"));
    }

    @Bean
    PipelineGraphValidator pipelineGraphValidator(
            PipelineValidator validator,
            PipelineStore store,
            PipelineDefinitionRevisionStore revisionStore,
            PipelineGrantStore grants,
            PipelineFeatures features,
            Clock clock) {
        return new PipelineGraphValidator(validator, store, revisionStore, grants, features, clock);
    }

    @Bean
    PipelineSubPipelineCallResolver pipelineSubPipelineCallResolver(
            PipelineStore store,
            PipelineDefinitionRevisionStore revisionStore,
            PipelineGrantStore grants,
            PipelineFeatures features,
            Clock clock) {
        return new PipelineSubPipelineCallResolver(store, revisionStore, grants, features, clock);
    }

    @Bean
    ManagePipelinesUseCase managePipelinesUseCase(
            PipelineStore store,
            PipelineValidator validator,
            PipelineGraphValidator graphValidator,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            PipelineFeatures features,
            PipelineDefinitionRevisionStore revisionStore) {
        return new ManagePipelinesUseCase(
                store, store, validator, graphValidator, audit, unitOfWork, features, revisionStore);
    }

    private static boolean enabled(Environment environment, String capability) {
        return Boolean.parseBoolean(
                environment.getProperty("lightningpom.pipeline." + capability + ".enabled", "false"));
    }

    @Bean
    RunPipelineUseCase runPipelineUseCase(
            PipelineDefinitionQueries definitions,
            PipelineRunStore runs,
            PipelineStageStore stages,
            PipelineValidator validator,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            @Value("${lightningpom.pipeline.queue-lease-seconds:60}") Duration queueLease,
            @Value("${lightningpom.pipeline.cancel-ack-timeout-seconds:60}") Duration cancelAckTimeout,
            @Value("${lightningpom.pipeline.notify.delivery-failure-affects-run:false}")
                    boolean deliveryFailureAffectsRun,
            PipelineFeatures features,
            PipelineAdmissionStore admission,
            @Value("${lightningpom.pipeline.queue.max-depth:1000}") int maxQueueDepth,
            PipelineGrantStore grants,
            PipelineCrossTenantRunLinkStore crossTenantRuns) {
        return new RunPipelineUseCase(new RunPipelineDeps(
                definitions,
                runs,
                stages,
                validator,
                audit,
                unitOfWork,
                queueLease,
                cancelAckTimeout,
                deliveryFailureAffectsRun,
                features,
                admission,
                maxQueueDepth,
                grants,
                crossTenantRuns));
    }

    @Bean
    RetryPipelineStageUseCase retryPipelineStageUseCase(
            PipelineRunStore runs,
            PipelineStageStore stages,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            @Value("${lightningpom.pipeline.lease-seconds:90}") Duration lease) {
        return new RetryPipelineStageUseCase(runs, stages, audit, unitOfWork, lease);
    }

    @Bean
    SimulatePipelineUseCase simulatePipelineUseCase(
            PipelineStore store,
            PipelineGraphValidator graphValidator,
            PipelineValidator validator,
            PipelineSimulationStore simulations,
            PipelineFeatures features,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new SimulatePipelineUseCase(store, graphValidator, validator, simulations, features, audit, unitOfWork);
    }

    @Bean
    ViewPipelineUseCase viewPipelineUseCase(
            PipelineRunQueries runs,
            PipelineStageQueries stages,
            PipelineArtifactStore artifacts,
            PipelineLogStore logs,
            PipelineGrantStore grants,
            PipelineFeatures features,
            AuditRecorder audit,
            Clock clock,
            PipelineCrossTenantRunLinkStore crossTenantRuns,
            UnitOfWork unitOfWork) {
        return new ViewPipelineUseCase(
                runs, stages, artifacts, logs, grants, features, audit, clock, crossTenantRuns, unitOfWork);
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

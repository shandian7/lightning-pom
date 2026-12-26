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
package com.lightningpom.pipeline.config;

import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.enroll.RegisterAgentUseCase;
import com.lightningpom.core.enroll.RegisterRunnerUseCase;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.core.pipeline.PipelineTemplateShareStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.pipeline.client.AgentSessionHandler;
import com.lightningpom.pipeline.client.ScriptStore;
import com.lightningpom.pipeline.controlplane.pipeline.PipelineCancellationAudit;
import com.lightningpom.pipeline.controlplane.pipeline.PipelineReconciler;
import com.lightningpom.pipeline.controlplane.pipeline.StorePipelineTemplateBindingCatalog;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactStore;
import com.lightningpom.pipeline.core.pipeline.PipelineChainStore;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevisionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineGraphValidator;
import com.lightningpom.pipeline.core.pipeline.PipelineLogStore;
import com.lightningpom.pipeline.core.pipeline.PipelineRunQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineRunStore;
import com.lightningpom.pipeline.core.pipeline.PipelineSimulationStore;
import com.lightningpom.pipeline.core.pipeline.PipelineStageQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStore;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineSubPipelineCallResolver;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplateBindingCatalog;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplateStore;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerStore;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import com.lightningpom.pipeline.core.usecase.CreateEnrollmentCodeUseCase;
import com.lightningpom.pipeline.core.usecase.ManagePipelineChainsUseCase;
import com.lightningpom.pipeline.core.usecase.ManagePipelineGrantsUseCase;
import com.lightningpom.pipeline.core.usecase.ManagePipelineQuotaUseCase;
import com.lightningpom.pipeline.core.usecase.ManagePipelineTemplateSharesUseCase;
import com.lightningpom.pipeline.core.usecase.ManagePipelineTriggersUseCase;
import com.lightningpom.pipeline.core.usecase.ManagePipelinesUseCase;
import com.lightningpom.pipeline.core.usecase.ReadPipelineRerunSourceUseCase;
import com.lightningpom.pipeline.core.usecase.RetryPipelineStageUseCase;
import com.lightningpom.pipeline.core.usecase.RunPipelineDeps;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import com.lightningpom.pipeline.core.usecase.SimulatePipelineUseCase;
import com.lightningpom.pipeline.core.usecase.ViewPipelineUseCase;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineStore;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
public class PipelineExecutionConfiguration {

    @Bean
    PipelineStore pipelineStore(
            JdbcTemplate jdbc, DatabaseVendor vendor, PlatformTransactionManager transactionManager) {
        return new JdbcPipelineStore(jdbc, vendor, transactionManager);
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

    // Subscribing is real work against a running gateway; the web-slice suites boot this process alone, so
    // they switch the subscription off rather than pretending to hold an agent socket. Production leaves it on.
    @Bean
    @ConditionalOnProperty(
            name = "lightningpom.pipeline.gateway-events.enabled",
            havingValue = "true",
            matchIfMissing = true)
    InitializingBean pipelineStageExitAckWiring(AgentSessionHandler handler, PipelineCancellationAudit cancellations) {
        return () -> handler.stageExitAcks(cancellations::acknowledge);
    }

    // Subscribing is real work against a running gateway; the web-slice suites boot this process alone, so
    // they switch the subscription off rather than pretending to hold an agent socket. Production leaves it on.
    @Bean
    @ConditionalOnProperty(
            name = "lightningpom.pipeline.gateway-events.enabled",
            havingValue = "true",
            matchIfMissing = true)
    InitializingBean pipelineAgentReconnectWiring(AgentSessionHandler handler, PipelineReconciler reconciler) {
        return () -> handler.agentReconnects(reconciler::reconcileAgent);
    }

    /** The runner's own report of what it still runs; the other half of the reconnect reconciliation. */
    // Subscribing is real work against a running gateway; the web-slice suites boot this process alone, so
    // they switch the subscription off rather than pretending to hold an agent socket. Production leaves it on.
    @Bean
    @ConditionalOnProperty(
            name = "lightningpom.pipeline.gateway-events.enabled",
            havingValue = "true",
            matchIfMissing = true)
    InitializingBean pipelineStageActivityWiring(AgentSessionHandler handler, PipelineReconciler reconciler) {
        return () -> handler.stageActivities(reconciler::reconcileActivity);
    }

    @Bean
    ReadPipelineRerunSourceUseCase readPipelineRerunSourceUseCase(PipelineRunQueries store) {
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
            PipelineDefinitionQueries definitions,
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
    CreateEnrollmentCodeUseCase createEnrollmentCodeUseCase(
            EnrollmentCodeStore codes, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new CreateEnrollmentCodeUseCase(codes, audit, unitOfWork);
    }

    /** Redeeming an enrollment code is this service's door too: the machine joins through the pipeline's own
     * route, so the same store the codes were minted from answers it. */
    @Bean
    RegisterAgentUseCase registerAgentUseCase(
            EnrollmentCodeStore codes, AgentStore agents, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new RegisterAgentUseCase(codes, agents, audit, unitOfWork);
    }

    /** The runner's own join door, on the same store as every other enrollment code. */
    @Bean
    RegisterRunnerUseCase registerRunnerUseCase(
            EnrollmentCodeStore codes, AgentStore agents, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new RegisterRunnerUseCase(codes, agents, audit, unitOfWork);
    }
}

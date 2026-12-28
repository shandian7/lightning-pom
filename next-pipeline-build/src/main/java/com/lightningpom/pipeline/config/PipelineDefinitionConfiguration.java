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
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.core.pipeline.PipelineTemplateShareStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.client.ScriptStore;
import com.lightningpom.pipeline.controlplane.pipeline.PipelineCronScheduler;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore;
import com.lightningpom.pipeline.core.pipeline.PipelineChainEnqueuer;
import com.lightningpom.pipeline.core.pipeline.PipelineChainStore;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantArtifactLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevisionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineRunStore;
import com.lightningpom.pipeline.core.pipeline.PipelineSimulationStore;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStore;
import com.lightningpom.pipeline.core.pipeline.PipelineSubRunEventStore;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplateStore;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerStore;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import com.lightningpom.pipeline.core.usecase.DecidePipelineApprovalUseCase;
import com.lightningpom.pipeline.core.usecase.ManagePipelineTemplatesUseCase;
import com.lightningpom.pipeline.core.usecase.ManagePipelinesUseCase;
import com.lightningpom.pipeline.core.usecase.ReceivePipelineHookUseCase;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineAdmissionStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineApprovalStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineChainStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineCrossTenantArtifactLinkStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineCrossTenantRunLinkStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineDefinitionRevisionStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineGrantStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineSimulationStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineSubRunEventStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineTemplateShareStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineTemplateStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineTriggerStore;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
public class PipelineDefinitionConfiguration {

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
            com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics metrics) {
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
}

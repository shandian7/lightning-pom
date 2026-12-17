package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.pipeline.StorePipelineTemplateBindingCatalog;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildConfigStore;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.invite.CrossTenantInviteStore;
import com.lightningpom.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.core.pipeline.PipelineChainStore;
import com.lightningpom.core.pipeline.PipelineDefinitionQueries;
import com.lightningpom.core.pipeline.PipelineDefinitionRevisionStore;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.core.pipeline.PipelineRunQueries;
import com.lightningpom.core.pipeline.PipelineTemplateBindingCatalog;
import com.lightningpom.core.pipeline.PipelineTemplateShareStore;
import com.lightningpom.core.pipeline.PipelineTemplateStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptStore;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.usecase.ManageCrossTenantInvitesUseCase;
import com.lightningpom.core.usecase.ManagePipelineChainsUseCase;
import com.lightningpom.core.usecase.ManagePipelineGrantsUseCase;
import com.lightningpom.core.usecase.ManagePipelineQuotaUseCase;
import com.lightningpom.core.usecase.ManagePipelineTemplateSharesUseCase;
import com.lightningpom.core.usecase.ManagePipelinesUseCase;
import com.lightningpom.core.usecase.ReadPipelineRerunSourceUseCase;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Pipeline management, grant, template-share and cross-tenant invitation use-case wiring. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineManagementConfiguration {

    @Bean
    ManageCrossTenantInvitesUseCase manageCrossTenantInvitesUseCase(
            CrossTenantInviteStore invites,
            ManagePipelineGrantsUseCase grants,
            PipelineDefinitionQueries definitions,
            PipelineTemplateShareStore shares,
            PipelineTemplateStore templates,
            PipelineFeatures features,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new ManageCrossTenantInvitesUseCase(
                invites, grants, definitions, shares, templates, features, audit, unitOfWork);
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
}

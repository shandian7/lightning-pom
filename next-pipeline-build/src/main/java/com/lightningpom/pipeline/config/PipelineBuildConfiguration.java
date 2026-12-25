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

import com.lightningpom.controlplane.crypto.AesGcmAlertChannelCipher;
import com.lightningpom.controlplane.crypto.AesGcmDockerRegistryCipher;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.build.BuildHookStore;
import com.lightningpom.core.build.BuildReleaseRollbackStore;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.build.BuildScheduleStore;
import com.lightningpom.core.build.BuildTriggerStore;
import com.lightningpom.core.build.GitRepositoryCipher;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.docker.DockerRegistryCipher;
import com.lightningpom.core.docker.DockerRegistryStore;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.enroll.RegisterAgentUseCase;
import com.lightningpom.core.enroll.RegisterRunnerUseCase;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.core.pipeline.PipelineTemplateShareStore;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.ReleaseBackupStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptTriggerStore;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.variable.TenantVariableResolver;
import com.lightningpom.pipeline.client.AgentSessionHandler;
import com.lightningpom.pipeline.client.RunScriptUseCase;
import com.lightningpom.pipeline.client.ScriptStore;
import com.lightningpom.pipeline.controlplane.application.BuildCronScheduler;
import com.lightningpom.pipeline.controlplane.build.AesGcmBuildHookCipher;
import com.lightningpom.pipeline.controlplane.build.AesGcmGitRepositoryCipher;
import com.lightningpom.pipeline.controlplane.pipeline.PipelineCancellationAudit;
import com.lightningpom.pipeline.controlplane.pipeline.PipelineCronScheduler;
import com.lightningpom.pipeline.controlplane.pipeline.PipelineReconciler;
import com.lightningpom.pipeline.controlplane.pipeline.StorePipelineTemplateBindingCatalog;
import com.lightningpom.pipeline.controlplane.transfer.PipelineReleaseBackupStore;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildReleaseDriver;
import com.lightningpom.pipeline.core.build.BuildReleaseFileStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStepStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactStore;
import com.lightningpom.pipeline.core.pipeline.PipelineChainEnqueuer;
import com.lightningpom.pipeline.core.pipeline.PipelineChainStore;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantArtifactLinkStore;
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
import com.lightningpom.pipeline.core.pipeline.PipelineSubRunEventStore;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplateBindingCatalog;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplateStore;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerStore;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import com.lightningpom.pipeline.core.usecase.CancelBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.CancelBuildRunUseCase;
import com.lightningpom.pipeline.core.usecase.ConfigureBuildHookUseCase;
import com.lightningpom.pipeline.core.usecase.CreateBuildConfigUseCase;
import com.lightningpom.pipeline.core.usecase.CreateBuildTriggerUseCase;
import com.lightningpom.pipeline.core.usecase.CreateEnrollmentCodeUseCase;
import com.lightningpom.pipeline.core.usecase.DecidePipelineApprovalUseCase;
import com.lightningpom.pipeline.core.usecase.DeleteBuildConfigUseCase;
import com.lightningpom.pipeline.core.usecase.DeleteGitRepositoryUseCase;
import com.lightningpom.pipeline.core.usecase.FinishBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.ListBuildConfigsUseCase;
import com.lightningpom.pipeline.core.usecase.ListBuildReleasesUseCase;
import com.lightningpom.pipeline.core.usecase.ListBuildRunsUseCase;
import com.lightningpom.pipeline.core.usecase.ListBuildTriggersUseCase;
import com.lightningpom.pipeline.core.usecase.ManagePipelineChainsUseCase;
import com.lightningpom.pipeline.core.usecase.ManagePipelineGrantsUseCase;
import com.lightningpom.pipeline.core.usecase.ManagePipelineQuotaUseCase;
import com.lightningpom.pipeline.core.usecase.ManagePipelineTemplateSharesUseCase;
import com.lightningpom.pipeline.core.usecase.ManagePipelineTemplatesUseCase;
import com.lightningpom.pipeline.core.usecase.ManagePipelineTriggersUseCase;
import com.lightningpom.pipeline.core.usecase.ManagePipelinesUseCase;
import com.lightningpom.pipeline.core.usecase.ReadPipelineRerunSourceUseCase;
import com.lightningpom.pipeline.core.usecase.ReceivePipelineHookUseCase;
import com.lightningpom.pipeline.core.usecase.RetryPipelineStageUseCase;
import com.lightningpom.pipeline.core.usecase.RevokeBuildTriggerUseCase;
import com.lightningpom.pipeline.core.usecase.RollbackBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.RunBuildTriggerUseCase;
import com.lightningpom.pipeline.core.usecase.RunPipelineDeps;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import com.lightningpom.pipeline.core.usecase.RunScriptTriggerUseCase;
import com.lightningpom.pipeline.core.usecase.SimulatePipelineUseCase;
import com.lightningpom.pipeline.core.usecase.StartBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.StartBuildRunUseCase;
import com.lightningpom.pipeline.core.usecase.UpdateBuildConfigUseCase;
import com.lightningpom.pipeline.core.usecase.ViewBuildReleaseStepsUseCase;
import com.lightningpom.pipeline.core.usecase.ViewBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.ViewBuildRunUseCase;
import com.lightningpom.pipeline.core.usecase.ViewPipelineUseCase;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildConfigStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildHookStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildReleaseFileStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildReleaseRollbackStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildReleaseStepStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildReleaseStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildScheduleStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildTriggerStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcGitRepositoryStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineAdmissionStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineApprovalStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineChainStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineCrossTenantArtifactLinkStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineCrossTenantRunLinkStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineDefinitionRevisionStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineGrantStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineSimulationStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineSubRunEventStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineTemplateShareStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineTemplateStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineTriggerStore;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
public class PipelineBuildConfiguration {

    /**
     * The public door's use case. It is the only caller of {@code RunScriptUseCase.start} that has no
     * session: the token names the row, and the row names the account whose permissions are reloaded.
     */
    @Bean
    RunScriptTriggerUseCase runScriptTriggerUseCase(
            ScriptTriggerStore triggers,
            ScriptStore scripts,
            PermissionResolver permissions,
            UserStore users,
            TenantStore tenants,
            RunScriptUseCase runScript,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new RunScriptTriggerUseCase(
                triggers, scripts, permissions, users, tenants, runScript, audit, unitOfWork, auditGaps);
    }

    @Bean
    GitRepositoryStore gitRepositoryStore(JdbcTemplate jdbc) {
        return new JdbcGitRepositoryStore(jdbc);
    }

    @Bean
    BuildConfigStore buildConfigStore(JdbcTemplate jdbc) {
        return new JdbcBuildConfigStore(jdbc);
    }

    @Bean
    BuildScheduleStore buildScheduleStore(JdbcTemplate jdbc) {
        return new JdbcBuildScheduleStore(jdbc);
    }

    @Bean
    BuildHookStore buildHookStore(JdbcTemplate jdbc) {
        return new JdbcBuildHookStore(jdbc);
    }

    /** The bearer-token build trigger's rows (P2#17). */
    @Bean
    BuildTriggerStore buildTriggerStore(JdbcTemplate jdbc) {
        return new JdbcBuildTriggerStore(jdbc);
    }

    @Bean
    BuildReleaseStore buildReleaseStore(JdbcTemplate jdbc, TransactionTemplate transactions) {
        return new JdbcBuildReleaseStore(jdbc, transactions);
    }

    @Bean
    BuildReleaseStepStore buildReleaseStepStore(JdbcTemplate jdbc) {
        return new JdbcBuildReleaseStepStore(jdbc);
    }

    /**
     * The captured files of a release: what it changed on each machine and where the old content is kept.
     */
    @Bean
    BuildReleaseFileStore buildReleaseFileStore(JdbcTemplate jdbc, TransactionTemplate transactions) {
        return new JdbcBuildReleaseFileStore(jdbc, transactions);
    }

    /** The rollback rows: one row per operator's attempt to take a release's files back. */
    @Bean
    BuildReleaseRollbackStore buildReleaseRollbackStore(JdbcTemplate jdbc, TransactionTemplate transactions) {
        return new JdbcBuildReleaseRollbackStore(jdbc, transactions);
    }

    /**
     * The ground a release's old content is kept on while it can still be rolled back.
     *
     * <p>Kept on this process's own disk rather than borrowed from asset-operations: the contract is shared but
     * the ground is not, because a {@code Path} cannot cross an HTTP hop - and a release runs and rolls back in
     * this service anyway. The byte budget is the one that answers "is there room", so it has to be set here.
     */
    @Bean
    ReleaseBackupStore releaseBackupStore(
            @Value("${lightningpom.release-backup.directory:}") String configured,
            @Value("${lightningpom.release-backup.max-total-bytes:2147483648}") long maxTotalBytes) {
        Path directory = configured.isBlank()
                ? Path.of(System.getProperty("java.io.tmpdir"), "lightningpom-release-backups")
                : Path.of(configured);
        return new PipelineReleaseBackupStore(directory, maxTotalBytes);
    }

    @Bean
    GitRepositoryCipher gitRepositoryCipher(CredentialKeyring keyring) {
        return new AesGcmGitRepositoryCipher(keyring);
    }

    /** A stage's notify channel: the executor opens the sealed config to send it, under the same envelope. */
    @Bean
    AlertChannelCipher alertChannelCipher(CredentialKeyring keyring) {
        return new AesGcmAlertChannelCipher(keyring);
    }

    /** The registry credentials a build pulls its base image with; same envelope format the recording side uses. */
    @Bean
    DockerRegistryCipher dockerRegistryCipher(CredentialKeyring keyring) {
        return new AesGcmDockerRegistryCipher(keyring);
    }

    @Bean
    DeleteGitRepositoryUseCase deleteGitRepositoryUseCase(
            GitRepositoryStore repositories, BuildConfigStore configs, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new DeleteGitRepositoryUseCase(repositories, configs, audit, unitOfWork);
    }

    @Bean
    CreateBuildConfigUseCase createBuildConfigUseCase(
            BuildConfigStore configs,
            GitRepositoryStore repositories,
            BuildScheduleStore schedules,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new CreateBuildConfigUseCase(configs, repositories, schedules, audit, unitOfWork);
    }

    @Bean
    ListBuildConfigsUseCase listBuildConfigsUseCase(BuildConfigStore configs) {
        return new ListBuildConfigsUseCase(configs);
    }

    @Bean
    UpdateBuildConfigUseCase updateBuildConfigUseCase(
            BuildConfigStore configs,
            GitRepositoryStore repositories,
            BuildScheduleStore schedules,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new UpdateBuildConfigUseCase(configs, repositories, schedules, audit, unitOfWork);
    }

    @Bean
    BuildHookCipher buildHookCipher(CredentialKeyring keyring) {
        return new AesGcmBuildHookCipher(keyring);
    }

    @Bean
    ConfigureBuildHookUseCase configureBuildHookUseCase(
            BuildConfigStore configs,
            BuildHookStore hooks,
            BuildHookCipher cipher,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new ConfigureBuildHookUseCase(configs, hooks, cipher, audit, unitOfWork);
    }

    /** The console's half of the bearer-token build trigger (P2#17). */
    @Bean
    CreateBuildTriggerUseCase createBuildTriggerUseCase(BuildConfigStore configs, BuildTriggerStore triggers) {
        return new CreateBuildTriggerUseCase(configs, triggers);
    }

    @Bean
    ListBuildTriggersUseCase listBuildTriggersUseCase(BuildConfigStore configs, BuildTriggerStore triggers) {
        return new ListBuildTriggersUseCase(configs, triggers);
    }

    @Bean
    RevokeBuildTriggerUseCase revokeBuildTriggerUseCase(BuildConfigStore configs, BuildTriggerStore triggers) {
        return new RevokeBuildTriggerUseCase(configs, triggers);
    }

    /** The public door's use case: token in, one run out; every call re-reads the creator's rights. */
    @Bean
    RunBuildTriggerUseCase runBuildTriggerUseCase(
            BuildTriggerStore triggers,
            PermissionResolver permissions,
            UserStore users,
            TenantStore tenants,
            StartBuildRunUseCase runs) {
        return new RunBuildTriggerUseCase(triggers, permissions, users, tenants, runs);
    }

    @Bean
    StartBuildRunUseCase startBuildRunUseCase(
            BuildConfigStore configs,
            GitRepositoryStore repositories,
            GitRepositoryCipher cipher,
            DockerRegistryStore registries,
            DockerRegistryCipher registryCipher,
            BuildRunStore runs,
            BuildGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps,
            TenantVariableResolver tenantVariables) {
        return new StartBuildRunUseCase(
                configs,
                repositories,
                cipher,
                registries,
                registryCipher,
                runs,
                gateway,
                audit,
                unitOfWork,
                auditGaps,
                tenantVariables);
    }

    @Bean
    CancelBuildRunUseCase cancelBuildRunUseCase(
            BuildRunStore runs,
            BuildConfigStore configs,
            BuildGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new CancelBuildRunUseCase(runs, configs, gateway, audit, unitOfWork, auditGaps);
    }

    @Bean
    ViewBuildRunUseCase viewBuildRunUseCase(BuildRunStore runs, BuildConfigStore configs, BuildGateway gateway) {
        return new ViewBuildRunUseCase(runs, configs, gateway);
    }

    @Bean
    ListBuildRunsUseCase listBuildRunsUseCase(BuildConfigStore configs, BuildRunStore runs) {
        return new ListBuildRunsUseCase(configs, runs);
    }

    @Bean
    StartBuildReleaseUseCase startBuildReleaseUseCase(
            BuildConfigStore configs,
            BuildRunStore runs,
            BuildReleaseStore releases,
            AgentStore agents,
            ScriptStore scripts,
            BuildReleaseDriver driver,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new StartBuildReleaseUseCase(
                configs, runs, releases, agents, scripts, driver, audit, unitOfWork, auditGaps);
    }

    @Bean
    FinishBuildReleaseUseCase finishBuildReleaseUseCase(
            BuildReleaseStore releases, AuditRecorder audit, UnitOfWork unitOfWork, AuditGapCounter auditGaps) {
        return new FinishBuildReleaseUseCase(releases, audit, unitOfWork, auditGaps);
    }

    @Bean
    RollbackBuildReleaseUseCase rollbackBuildReleaseUseCase(
            BuildReleaseStore releases,
            BuildReleaseFileStore files,
            BuildReleaseRollbackStore rollbacks,
            ReleaseBackupStore backups,
            BuildConfigStore configs,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new RollbackBuildReleaseUseCase(releases, files, rollbacks, backups, configs, audit, unitOfWork);
    }

    @Bean
    CancelBuildReleaseUseCase cancelBuildReleaseUseCase(
            BuildReleaseStore releases, BuildConfigStore configs, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new CancelBuildReleaseUseCase(releases, configs, audit, unitOfWork);
    }

    @Bean
    ViewBuildReleaseUseCase viewBuildReleaseUseCase(BuildReleaseStore releases, BuildConfigStore configs) {
        return new ViewBuildReleaseUseCase(releases, configs);
    }

    @Bean
    ListBuildReleasesUseCase listBuildReleasesUseCase(
            BuildConfigStore configs, BuildRunStore runs, BuildReleaseStore releases) {
        return new ListBuildReleasesUseCase(configs, runs, releases);
    }

    @Bean
    ViewBuildReleaseStepsUseCase viewBuildReleaseStepsUseCase(
            BuildReleaseStore releases, BuildConfigStore configs, BuildReleaseStepStore steps) {
        return new ViewBuildReleaseStepsUseCase(releases, configs, steps);
    }

    @Bean
    BuildCronScheduler buildCronScheduler(
            BuildConfigStore configs,
            BuildScheduleStore schedules,
            StartBuildRunUseCase start,
            GitRepositoryStore repositories,
            GitRepositoryCipher cipher,
            BuildRunStore runs,
            BuildGateway gateway,
            com.lightningpom.core.identity.TenantStore tenants,
            com.lightningpom.core.build.BuildHookStore hooks,
            Clock clock,
            com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics metrics) {
        return new BuildCronScheduler(
                configs, schedules, start, repositories, cipher, runs, gateway, tenants, hooks, clock, metrics);
    }

    @Bean
    DeleteBuildConfigUseCase deleteBuildConfigUseCase(
            BuildConfigStore configs, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new DeleteBuildConfigUseCase(configs, audit, unitOfWork);
    }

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

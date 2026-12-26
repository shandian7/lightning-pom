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
import com.lightningpom.core.alert.AlertChannelCipher;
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
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.ReleaseBackupStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptTriggerStore;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.variable.TenantVariableResolver;
import com.lightningpom.pipeline.client.RunScriptUseCase;
import com.lightningpom.pipeline.client.ScriptStore;
import com.lightningpom.pipeline.controlplane.build.AesGcmBuildHookCipher;
import com.lightningpom.pipeline.controlplane.build.AesGcmGitRepositoryCipher;
import com.lightningpom.pipeline.controlplane.transfer.PipelineReleaseBackupStore;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildReleaseFileStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStepStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.core.usecase.CancelBuildRunUseCase;
import com.lightningpom.pipeline.core.usecase.ConfigureBuildHookUseCase;
import com.lightningpom.pipeline.core.usecase.CreateBuildConfigUseCase;
import com.lightningpom.pipeline.core.usecase.CreateBuildTriggerUseCase;
import com.lightningpom.pipeline.core.usecase.DeleteGitRepositoryUseCase;
import com.lightningpom.pipeline.core.usecase.ListBuildConfigsUseCase;
import com.lightningpom.pipeline.core.usecase.ListBuildRunsUseCase;
import com.lightningpom.pipeline.core.usecase.ListBuildTriggersUseCase;
import com.lightningpom.pipeline.core.usecase.RevokeBuildTriggerUseCase;
import com.lightningpom.pipeline.core.usecase.RunBuildTriggerUseCase;
import com.lightningpom.pipeline.core.usecase.RunScriptTriggerUseCase;
import com.lightningpom.pipeline.core.usecase.StartBuildRunUseCase;
import com.lightningpom.pipeline.core.usecase.UpdateBuildConfigUseCase;
import com.lightningpom.pipeline.core.usecase.ViewBuildRunUseCase;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildConfigStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildHookStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildReleaseFileStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildReleaseRollbackStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildReleaseStepStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildReleaseStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildScheduleStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildTriggerStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcGitRepositoryStore;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
public class PipelineBuildConfiguration {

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
}

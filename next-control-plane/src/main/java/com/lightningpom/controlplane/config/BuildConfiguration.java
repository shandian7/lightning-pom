package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.application.BuildCronScheduler;
import com.lightningpom.controlplane.build.AesGcmBuildHookCipher;
import com.lightningpom.controlplane.build.AesGcmGitRepositoryCipher;
import com.lightningpom.controlplane.session.AgentSessionHandler;
import com.lightningpom.controlplane.session.WebSocketBuildGateway;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildConfigStore;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.build.BuildHookStore;
import com.lightningpom.core.build.BuildReleaseDriver;
import com.lightningpom.core.build.BuildReleaseFileStore;
import com.lightningpom.core.build.BuildReleaseRollbackStore;
import com.lightningpom.core.build.BuildReleaseStepStore;
import com.lightningpom.core.build.BuildReleaseStore;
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
import com.lightningpom.core.script.ScriptStore;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.usecase.CancelBuildReleaseUseCase;
import com.lightningpom.core.usecase.CancelBuildRunUseCase;
import com.lightningpom.core.usecase.ConfigureBuildHookUseCase;
import com.lightningpom.core.usecase.CreateBuildConfigUseCase;
import com.lightningpom.core.usecase.CreateBuildTriggerUseCase;
import com.lightningpom.core.usecase.CreateGitRepositoryUseCase;
import com.lightningpom.core.usecase.DeleteBuildConfigUseCase;
import com.lightningpom.core.usecase.DeleteGitRepositoryUseCase;
import com.lightningpom.core.usecase.FinishBuildReleaseUseCase;
import com.lightningpom.core.usecase.ListBuildConfigsUseCase;
import com.lightningpom.core.usecase.ListBuildReleasesUseCase;
import com.lightningpom.core.usecase.ListBuildRunsUseCase;
import com.lightningpom.core.usecase.ListBuildTriggersUseCase;
import com.lightningpom.core.usecase.ListGitRepositoriesUseCase;
import com.lightningpom.core.usecase.RevokeBuildTriggerUseCase;
import com.lightningpom.core.usecase.RollbackBuildReleaseUseCase;
import com.lightningpom.core.usecase.RunBuildTriggerUseCase;
import com.lightningpom.core.usecase.StartBuildReleaseUseCase;
import com.lightningpom.core.usecase.StartBuildRunUseCase;
import com.lightningpom.core.usecase.UpdateBuildConfigUseCase;
import com.lightningpom.core.usecase.ViewBuildReleaseStepsUseCase;
import com.lightningpom.core.usecase.ViewBuildReleaseUseCase;
import com.lightningpom.core.usecase.ViewBuildRunUseCase;
import com.lightningpom.core.variable.TenantVariableResolver;
import java.time.Clock;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The build domain's credential wiring (roadmap M7). The build-session machinery that M7-2 and later add
 * will live here too; today the domain is the git_repository rows and the three use cases that manage them.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class BuildConfiguration {

    @Bean
    GitRepositoryCipher gitRepositoryCipher(CredentialKeyring keyring) {
        return new AesGcmGitRepositoryCipher(keyring);
    }

    @Bean
    CreateGitRepositoryUseCase createGitRepositoryUseCase(
            GitRepositoryStore repositories, GitRepositoryCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new CreateGitRepositoryUseCase(repositories, cipher, audit, unitOfWork);
    }

    @Bean
    ListGitRepositoriesUseCase listGitRepositoriesUseCase(GitRepositoryStore repositories) {
        return new ListGitRepositoriesUseCase(repositories);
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
    BuildGateway buildGateway(AgentStore agents, AgentSessionHandler sessions, ApplicationEventPublisher events) {
        return new WebSocketBuildGateway(agents, sessions, events);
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
            com.lightningpom.controlplane.observation.ControlPlaneMetrics metrics) {
        return new BuildCronScheduler(
                configs, schedules, start, repositories, cipher, runs, gateway, tenants, hooks, clock, metrics);
    }

    @Bean
    DeleteBuildConfigUseCase deleteBuildConfigUseCase(
            BuildConfigStore configs, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new DeleteBuildConfigUseCase(configs, audit, unitOfWork);
    }
}

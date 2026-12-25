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
package com.lightningpom.asset.config;

import com.lightningpom.asset.client.AgentSessionBroker;
import com.lightningpom.asset.client.UpgradeJobService;
import com.lightningpom.asset.client.UpgradePackage;
import com.lightningpom.asset.controlplane.application.AgentUpgradeExpiryScheduler;
import com.lightningpom.asset.controlplane.application.AgentUpgradeObserver;
import com.lightningpom.asset.controlplane.application.ChannelAgentUpgradePackage;
import com.lightningpom.asset.controlplane.application.CommandBatchDispatcher;
import com.lightningpom.asset.controlplane.application.CommandBatchService;
import com.lightningpom.asset.controlplane.application.ServiceSessionMirror;
import com.lightningpom.asset.controlplane.asset.AesGcmAssetSecretCipher;
import com.lightningpom.asset.controlplane.asset.MinaSftpFileGateway;
import com.lightningpom.asset.controlplane.asset.MinaSshProbe;
import com.lightningpom.asset.controlplane.docker.DockerExecRegistry;
import com.lightningpom.asset.controlplane.docker.DockerPullExecutor;
import com.lightningpom.asset.controlplane.docker.DockerPullRegistry;
import com.lightningpom.asset.controlplane.docker.DockerPullService;
import com.lightningpom.asset.controlplane.service.AesGcmServiceEnvironmentCipher;
import com.lightningpom.asset.controlplane.terminal.TerminalRegistry;
import com.lightningpom.asset.controlplane.terminal.TerminalWebSocketHandler;
import com.lightningpom.asset.controlplane.transfer.SpoolReleaseBackupStore;
import com.lightningpom.asset.controlplane.transfer.TransferSpool;
import com.lightningpom.asset.core.agent.AgentUpgradeStore;
import com.lightningpom.asset.core.agent.UpgradeCohort;
import com.lightningpom.asset.core.agent.UpgradeRolloutPolicy;
import com.lightningpom.asset.core.asset.AssetFileGateway;
import com.lightningpom.asset.core.asset.SshProbe;
import com.lightningpom.asset.core.command.CommandBatchStore;
import com.lightningpom.asset.core.command.CommandRunStore;
import com.lightningpom.asset.core.script.ScriptRunStore;
import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.asset.core.service.ServiceDefinitionStore;
import com.lightningpom.asset.core.service.ServiceEnvironmentCipher;
import com.lightningpom.asset.core.terminal.TerminalTicketStore;
import com.lightningpom.asset.core.transfer.PullSpoolReconciler;
import com.lightningpom.asset.core.usecase.AgentUpgradePrecheckUseCase;
import com.lightningpom.asset.core.usecase.AgentUpgradeStartUseCase;
import com.lightningpom.asset.core.usecase.AgentUpgradeTargetUseCase;
import com.lightningpom.asset.core.usecase.BrowseAgentFilesUseCase;
import com.lightningpom.asset.core.usecase.CancelTransferUseCase;
import com.lightningpom.asset.core.usecase.ClearServiceLogsUseCase;
import com.lightningpom.asset.core.usecase.CreateAssetUseCase;
import com.lightningpom.asset.core.usecase.CreateDockerRegistryUseCase;
import com.lightningpom.asset.core.usecase.CreateScriptTriggerUseCase;
import com.lightningpom.asset.core.usecase.CreateScriptUseCase;
import com.lightningpom.asset.core.usecase.CreateServiceUseCase;
import com.lightningpom.asset.core.usecase.DeleteAssetUseCase;
import com.lightningpom.asset.core.usecase.DeleteAssetWithTerminalsUseCase;
import com.lightningpom.asset.core.usecase.DeleteScriptUseCase;
import com.lightningpom.asset.core.usecase.DeleteServiceUseCase;
import com.lightningpom.asset.core.usecase.ExpireStaleAgentUpgradesUseCase;
import com.lightningpom.asset.core.usecase.GetAssetUseCase;
import com.lightningpom.asset.core.usecase.GetServiceRuntimeUseCase;
import com.lightningpom.asset.core.usecase.GetServiceUseCase;
import com.lightningpom.asset.core.usecase.IssueTerminalTicketUseCase;
import com.lightningpom.asset.core.usecase.ListAgentUpgradesUseCase;
import com.lightningpom.asset.core.usecase.ListAssetFilesUseCase;
import com.lightningpom.asset.core.usecase.ListScriptRunsUseCase;
import com.lightningpom.asset.core.usecase.ListScriptTriggersUseCase;
import com.lightningpom.asset.core.usecase.ListScriptsUseCase;
import com.lightningpom.asset.core.usecase.ListServicesUseCase;
import com.lightningpom.asset.core.usecase.ListTransfersUseCase;
import com.lightningpom.asset.core.usecase.ProbeAssetUseCase;
import com.lightningpom.asset.core.usecase.PullFileUseCase;
import com.lightningpom.asset.core.usecase.PullImageUseCase;
import com.lightningpom.asset.core.usecase.ReadAssetFileUseCase;
import com.lightningpom.asset.core.usecase.ReadServiceLogsUseCase;
import com.lightningpom.asset.core.usecase.ReadServiceRuntimeUseCase;
import com.lightningpom.asset.core.usecase.ReconcileServicesUseCase;
import com.lightningpom.asset.core.usecase.RecordServiceRuntimeUseCase;
import com.lightningpom.asset.core.usecase.RemoveImageUseCase;
import com.lightningpom.asset.core.usecase.ResetAssetHostKeyUseCase;
import com.lightningpom.asset.core.usecase.RestartServiceUseCase;
import com.lightningpom.asset.core.usecase.RevokeScriptTriggerUseCase;
import com.lightningpom.asset.core.usecase.RunScriptUseCase;
import com.lightningpom.asset.core.usecase.StartCommandRunUseCase;
import com.lightningpom.asset.core.usecase.StartServiceUseCase;
import com.lightningpom.asset.core.usecase.StopServiceUseCase;
import com.lightningpom.asset.core.usecase.UpdateAssetUseCase;
import com.lightningpom.asset.core.usecase.UpdateScriptUseCase;
import com.lightningpom.asset.core.usecase.UpdateServiceUseCase;
import com.lightningpom.asset.core.usecase.ViewCommandRunUseCase;
import com.lightningpom.asset.core.usecase.WriteAssetFileUseCase;
import com.lightningpom.asset.infra.jdbc.agent.JdbcAgentUpgradeStore;
import com.lightningpom.asset.infra.jdbc.command.JdbcCommandBatchStore;
import com.lightningpom.asset.infra.jdbc.command.JdbcCommandRunStore;
import com.lightningpom.asset.infra.jdbc.script.JdbcScriptRunStore;
import com.lightningpom.asset.infra.jdbc.script.JdbcScriptStore;
import com.lightningpom.asset.infra.jdbc.service.JdbcServiceDefinitionStore;
import com.lightningpom.asset.infra.jdbc.terminal.JdbcTerminalTicketStore;
import com.lightningpom.asset.infra.jdbc.throttle.JdbcLoginThrottle;
import com.lightningpom.controlplane.crypto.AesGcmDockerRegistryCipher;
import com.lightningpom.core.agent.AgentLabelStore;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.command.CommandRunExecutor;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.docker.DockerRegistryCipher;
import com.lightningpom.core.docker.DockerRegistryStore;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.AgentUpgradeGateway;
import com.lightningpom.core.port.AgentUpgradePackageSource;
import com.lightningpom.core.port.AgentUpgradeReports;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.FileBrowseGateway;
import com.lightningpom.core.port.FilePullGateway;
import com.lightningpom.core.port.FileTransferControl;
import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.core.port.ReleaseBackupStore;
import com.lightningpom.core.port.ReleasePackageStore;
import com.lightningpom.core.port.ServiceGateway;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptTriggerStore;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.service.ServiceRuntimeStore;
import com.lightningpom.core.system.ReleaseChannel;
import com.lightningpom.core.system.UpgradeJobStore;
import com.lightningpom.core.terminal.TerminalSessionCloser;
import com.lightningpom.core.usecase.AbortCommandUseCase;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.core.variable.TenantVariableResolver;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.asset.JdbcAssetStore;
import com.lightningpom.platform.infra.jdbc.docker.JdbcDockerRegistryStore;
import com.lightningpom.platform.infra.jdbc.script.JdbcScriptTriggerStore;
import com.lightningpom.platform.infra.jdbc.service.JdbcServiceRuntimeStore;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
public class AssetOperationsConfiguration {

    @Bean
    ScriptStore scriptStore(JdbcTemplate jdbc) {
        return new JdbcScriptStore(jdbc);
    }

    @Bean
    ScriptRunStore scriptRunStore(JdbcTemplate jdbc) {
        return new JdbcScriptRunStore(jdbc);
    }

    /**
     * The public doors into stored scripts. Shared in both deliveries for the same reason as the
     * library itself: a token minted on one instance has to be redeemable on the next request, whichever
     * instance serves it.
     */
    @Bean
    ScriptTriggerStore scriptTriggerStore(JdbcTemplate jdbc) {
        return new JdbcScriptTriggerStore(jdbc);
    }

    @Bean
    AssetStore assetStore(JdbcTemplate jdbc) {
        return new JdbcAssetStore(jdbc);
    }

    @Bean
    DockerRegistryStore dockerRegistryStore(JdbcTemplate jdbc) {
        return new JdbcDockerRegistryStore(jdbc);
    }

    @Bean
    CommandRunStore commandRunStore(JdbcTemplate jdbc) {
        return new JdbcCommandRunStore(jdbc);
    }

    @Bean
    CommandBatchStore commandBatchStore(JdbcTemplate jdbc) {
        return new JdbcCommandBatchStore(jdbc);
    }

    @Bean
    TerminalTicketStore terminalTicketStore(JdbcTemplate jdbc) {
        return new JdbcTerminalTicketStore(jdbc);
    }

    /** The constant-service definitions: the control plane's truth, and what the reconcile re-delivers. */
    @Bean
    ServiceDefinitionStore serviceDefinitionStore(JdbcTemplate jdbc) {
        return new JdbcServiceDefinitionStore(jdbc);
    }

    /** The runtime mirror: what an agent last reported, replaced wholesale by each report. */
    @Bean
    ServiceRuntimeStore serviceRuntimeStore(JdbcTemplate jdbc, DatabaseVendor vendor) {
        return new JdbcServiceRuntimeStore(jdbc, vendor);
    }

    @Bean
    AssetSecretCipher assetSecretCipher(CredentialKeyring keyring) {
        return new AesGcmAssetSecretCipher(keyring);
    }

    @Bean
    SshProbe sshProbe() {
        return new MinaSshProbe();
    }

    @Bean
    MinaSftpFileGateway assetFileGateway(
            @Value("${lightningpom.asset.files.max-concurrent-archives:2}") int maxConcurrentArchives,
            @Value("${lightningpom.asset.files.staging-max-bytes:1073741824}") long stagingMaxBytes) {
        return new MinaSftpFileGateway(maxConcurrentArchives, stagingMaxBytes);
    }

    @Bean
    ListAssetFilesUseCase listAssetFilesUseCase(AssetStore assets, AssetSecretCipher cipher, AssetFileGateway files) {
        return new ListAssetFilesUseCase(assets, cipher, files);
    }

    @Bean
    ReadAssetFileUseCase readAssetFileUseCase(
            AssetStore assets,
            AssetSecretCipher cipher,
            AssetFileGateway files,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new ReadAssetFileUseCase(assets, cipher, files, audit, unitOfWork, auditGaps);
    }

    @Bean
    WriteAssetFileUseCase writeAssetFileUseCase(
            AssetStore assets,
            AssetSecretCipher cipher,
            AssetFileGateway files,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new WriteAssetFileUseCase(assets, cipher, files, audit, unitOfWork, auditGaps);
    }

    @Bean
    CreateAssetUseCase createAssetUseCase(
            AssetStore assets, AssetSecretCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new CreateAssetUseCase(assets, cipher, audit, unitOfWork);
    }

    @Bean
    UpdateAssetUseCase updateAssetUseCase(
            AssetStore assets, AssetSecretCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new UpdateAssetUseCase(assets, cipher, audit, unitOfWork);
    }

    @Bean
    DeleteAssetUseCase deleteAssetUseCase(AssetStore assets, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new DeleteAssetUseCase(assets, audit, unitOfWork);
    }

    /**
     * The delete and the terminals it closes are one act: the row goes first, the shells follow, and the route
     * that asks for it reaches neither the store nor the terminal registry.
     */
    @Bean
    DeleteAssetWithTerminalsUseCase deleteAssetWithTerminalsUseCase(
            DeleteAssetUseCase deleteAsset, TerminalSessionCloser terminals, TerminalTicketStore tickets) {
        return new DeleteAssetWithTerminalsUseCase(deleteAsset, terminals, tickets);
    }

    @Bean
    GetAssetUseCase getAssetUseCase(AssetStore assets) {
        return new GetAssetUseCase(assets);
    }

    @Bean
    ProbeAssetUseCase probeAssetUseCase(
            AssetStore assets, AssetSecretCipher cipher, SshProbe probe, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new ProbeAssetUseCase(assets, cipher, probe, audit, unitOfWork);
    }

    /**
     * The reset also drops the asset's idle SFTP sessions: the gateway owns the pool, so the use case states
     * the invalidation through the profile it implements and the adapter decides what dropping means.
     */
    @Bean
    ResetAssetHostKeyUseCase resetAssetHostKeyUseCase(
            AssetStore assets, AuditRecorder audit, UnitOfWork unitOfWork, MinaSftpFileGateway sessions) {
        return new ResetAssetHostKeyUseCase(assets, audit, unitOfWork, sessions);
    }

    /**
     * The ground the rollback backups are kept on.
     *
     * <p>It is the spool that holds them: the spool is already the answer to "where does this control plane
     * keep the bytes it is holding", and a second ground would be a second answer to the same question.
     */
    @Bean
    ReleaseBackupStore releaseBackupStore(TransferSpool spool) {
        return new SpoolReleaseBackupStore(spool);
    }

    /**
     * One directory, two users: the receiving spool and the place an upload lands before it is declared.
     * Splitting them would mean a deployment has to know which of the two a leftover file came from.
     */
    @Bean
    TransferSpool transferSpool(
            @Value("${lightningpom.transfer.spool-directory:}") String spool,
            @Value("${lightningpom.transfer.max-file-bytes:268435456}") long maxFileBytes) {
        if (maxFileBytes <= 0) {
            throw new IllegalArgumentException("lightningpom.transfer.max-file-bytes must be positive");
        }
        return new TransferSpool(spoolDirectory(spool), maxFileBytes);
    }

    private static Path spoolDirectory(String configured) {
        return configured.isBlank()
                ? Path.of(System.getProperty("java.io.tmpdir"), "lightningpom-file-spool")
                : Path.of(configured);
    }

    @Bean
    BrowseAgentFilesUseCase browseAgentFilesUseCase(AgentStore agents, FileBrowseGateway browse) {
        return new BrowseAgentFilesUseCase(agents, browse);
    }

    @Bean
    PullFileUseCase pullFileUseCase(
            AgentStore agents,
            FilePullGateway transfers,
            AuditRecorder audit,
            TransferLedger ledger,
            UnitOfWork unitOfWork,
            TransferSpool spool,
            PullSpoolReconciler reconciler,
            AuditGapCounter auditGaps,
            @Value("${lightningpom.transfer.expiry-hours:4}") long expiryHours) {
        return new PullFileUseCase(
                agents,
                transfers,
                audit,
                ledger,
                unitOfWork,
                spool,
                reconciler,
                Duration.ofHours(expiryHours),
                auditGaps);
    }

    /**
     * The pull half of the orphan question: the spool knows a published file and an expired partial,
     * the ledger knows whose chain the row belongs to, and a pull entry is the only moment this project is
     * willing to look.
     */
    @Bean
    PullSpoolReconciler pullSpoolReconciler(TransferLedger ledger, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new PullSpoolReconciler(ledger, audit, unitOfWork);
    }

    @Bean
    ListTransfersUseCase listTransfersUseCase(TransferLedger ledger) {
        return new ListTransfersUseCase(ledger);
    }

    @Bean
    CancelTransferUseCase cancelTransferUseCase(
            AgentStore agents,
            TransferLedger ledger,
            FileTransferControl control,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new CancelTransferUseCase(agents, ledger, control, audit, unitOfWork);
    }

    @Bean
    ServiceEnvironmentCipher serviceEnvironmentCipher(CredentialKeyring keyring) {
        return new AesGcmServiceEnvironmentCipher(keyring);
    }

    @Bean
    CreateServiceUseCase createServiceUseCase(
            ServiceDefinitionStore definitions,
            ServiceEnvironmentCipher cipher,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            ScriptStore scripts) {
        return new CreateServiceUseCase(definitions, cipher, agents, gateway, audit, unitOfWork, scripts);
    }

    @Bean
    ListServicesUseCase listServicesUseCase(ServiceDefinitionStore definitions) {
        return new ListServicesUseCase(definitions);
    }

    @Bean
    GetServiceUseCase getServiceUseCase(ServiceDefinitionStore definitions) {
        return new GetServiceUseCase(definitions);
    }

    @Bean
    GetServiceRuntimeUseCase getServiceRuntimeUseCase(ServiceRuntimeStore runtimes) {
        return new GetServiceRuntimeUseCase(runtimes);
    }

    /**
     * The runtime mirror as the caller may read it: the tenant comes from the caller, never from the row the
     * mirror happens to sit next to.
     */
    @Bean
    ReadServiceRuntimeUseCase readServiceRuntimeUseCase(ServiceRuntimeStore runtimes) {
        return new ReadServiceRuntimeUseCase(runtimes);
    }

    @Bean
    UpdateServiceUseCase updateServiceUseCase(
            ServiceDefinitionStore definitions,
            ServiceEnvironmentCipher cipher,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            ScriptStore scripts) {
        return new UpdateServiceUseCase(definitions, cipher, agents, gateway, audit, unitOfWork, scripts);
    }

    @Bean
    DeleteServiceUseCase deleteServiceUseCase(
            ServiceDefinitionStore definitions,
            ServiceRuntimeStore runtimes,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new DeleteServiceUseCase(definitions, runtimes, agents, gateway, audit, unitOfWork);
    }

    @Bean
    StartServiceUseCase startServiceUseCase(
            ServiceDefinitionStore definitions,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new StartServiceUseCase(definitions, agents, gateway, audit, unitOfWork, auditGaps);
    }

    @Bean
    StopServiceUseCase stopServiceUseCase(
            ServiceDefinitionStore definitions,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new StopServiceUseCase(definitions, agents, gateway, audit, unitOfWork, auditGaps);
    }

    @Bean
    RestartServiceUseCase restartServiceUseCase(
            ServiceDefinitionStore definitions,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new RestartServiceUseCase(definitions, agents, gateway, audit, unitOfWork, auditGaps);
    }

    @Bean
    ReadServiceLogsUseCase readServiceLogsUseCase(
            ServiceDefinitionStore definitions, AgentStore agents, ServiceGateway gateway) {
        return new ReadServiceLogsUseCase(definitions, agents, gateway);
    }

    @Bean
    ClearServiceLogsUseCase clearServiceLogsUseCase(
            ServiceDefinitionStore definitions,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new ClearServiceLogsUseCase(definitions, agents, gateway, audit, unitOfWork, auditGaps);
    }

    @Bean
    ReconcileServicesUseCase reconcileServicesUseCase(
            ServiceDefinitionStore definitions,
            ServiceEnvironmentCipher cipher,
            AgentStore agents,
            ServiceGateway gateway) {
        return new ReconcileServicesUseCase(definitions, cipher, agents, gateway);
    }

    @Bean
    RecordServiceRuntimeUseCase recordServiceRuntimeUseCase(
            ServiceDefinitionStore definitions, ServiceRuntimeStore runtimes) {
        return new RecordServiceRuntimeUseCase(definitions, runtimes);
    }

    @Bean(destroyMethod = "close")
    ServiceSessionMirror serviceSessionMirror(
            ReconcileServicesUseCase reconcile, RecordServiceRuntimeUseCase runtime, AgentSessionBroker sessions) {
        ServiceSessionMirror mirror = new ServiceSessionMirror(reconcile, runtime);
        sessions.serviceListener(mirror);
        return mirror;
    }

    @Bean
    TerminalRegistry terminalRegistry(
            @Value("${lightningpom.terminal.max-per-user:2}") int maxPerUser,
            @Value("${lightningpom.terminal.max-per-tenant:8}") int maxPerTenant) {
        return new TerminalRegistry(maxPerUser, maxPerTenant);
    }

    @Bean
    IssueTerminalTicketUseCase issueTerminalTicketUseCase(
            AssetStore assets, TerminalTicketStore tickets, TerminalRegistry registry) {
        return new IssueTerminalTicketUseCase(assets, tickets, registry);
    }

    @Bean
    TerminalWebSocketHandler terminalWebSocketHandler(
            AssetStore assets,
            AssetSecretCipher cipher,
            TerminalTicketStore tickets,
            TerminalRegistry registry,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions,
            TenantStore tenants,
            @Value("${lightningpom.terminal.idle-timeout-seconds:600}") long idleTimeoutSeconds,
            @Value("${lightningpom.terminal.max-duration-seconds:14400}") long maxDurationSeconds) {
        return new TerminalWebSocketHandler(
                assets,
                cipher,
                tickets,
                registry,
                audit,
                unitOfWork,
                sessions,
                tenants,
                Duration.ofSeconds(idleTimeoutSeconds),
                Duration.ofSeconds(maxDurationSeconds));
    }

    @Bean
    AgentUpgradeStore agentUpgradeStore(JdbcTemplate jdbc) {
        return new JdbcAgentUpgradeStore(jdbc);
    }

    /**
     * The agent package now comes from the same release channel as the platform's own upgrade: the newest
     * agent release supplies version, bytes and signature. There is no configured package path any more -
     * the operator checks for updates and starts one, never points at a file.
     */
    @Bean
    public AgentUpgradePackageSource agentUpgradePackages(
            ReleaseChannel channel,
            ReleasePackageStore packages,
            @Value("${lightningpom.agent.upgrade-public-key:}") String publicKey,
            @Value("${lightningpom.agent.min-version:}") String minVersion,
            @Value("${lightningpom.transfer.spool:}") String spool) {
        Path spoolDirectory = spool.isBlank()
                ? Path.of(System.getProperty("java.io.tmpdir"), "lightningpom-agent-upgrade")
                : Path.of(spool).resolve("agent-upgrade");
        return new ChannelAgentUpgradePackage(
                channel, packages, spoolDirectory, UpgradePackage.parseTrust(publicKey), minVersion);
    }

    @Bean
    AgentUpgradeExpiryScheduler agentUpgradeExpiryScheduler(
            ExpireStaleAgentUpgradesUseCase expirer,
            Duration agentUpgradeObservationWindow,
            Clock clock,
            ControlPlaneMetrics metrics) {
        return new AgentUpgradeExpiryScheduler(expirer, agentUpgradeObservationWindow, clock, metrics);
    }

    @Bean
    ExpireStaleAgentUpgradesUseCase expireStaleAgentUpgradesUseCase(AgentUpgradeStore upgrades, TenantStore tenants) {
        return new ExpireStaleAgentUpgradesUseCase(upgrades, tenants);
    }

    @Bean
    AgentUpgradePrecheckUseCase agentUpgradePrecheckUseCase(
            AgentStore agents,
            AgentUpgradeStore upgrades,
            AgentUpgradePackageSource packages,
            TenantStore tenants,
            PlatformAdminStore platformAdmins,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            @Value("${lightningpom.upgrade.agent.max-failure-rate:0.5}") double maxFailureRate,
            @Value("${lightningpom.upgrade.agent.min-sample:5}") int minSample,
            @Value("${lightningpom.upgrade.agent.cohort-label:}") String cohortLabel,
            AgentLabelStore labels) {
        return new AgentUpgradePrecheckUseCase(
                agents,
                upgrades,
                packages,
                tenants,
                platformAdmins,
                audit,
                unitOfWork,
                new UpgradeRolloutPolicy(maxFailureRate, minSample),
                UpgradeCohort.parse(cohortLabel),
                labels);
    }

    @Bean
    AgentUpgradeTargetUseCase agentUpgradeTargetUseCase(
            AgentStore agents,
            AgentUpgradePackageSource packages,
            TenantStore tenants,
            PlatformAdminStore platformAdmins) {
        return new AgentUpgradeTargetUseCase(agents, packages, tenants, platformAdmins);
    }

    @Bean
    AgentUpgradeStartUseCase agentUpgradeStartUseCase(
            AgentStore agents,
            AgentUpgradeStore upgrades,
            AgentUpgradePackageSource packages,
            TenantStore tenants,
            PlatformAdminStore platformAdmins,
            AgentUpgradeGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter gaps) {
        return new AgentUpgradeStartUseCase(
                agents, upgrades, packages, tenants, platformAdmins, gateway, audit, unitOfWork, gaps);
    }

    @Bean
    ListAgentUpgradesUseCase listAgentUpgradesUseCase(
            AgentUpgradeStore upgrades, TenantStore tenants, PlatformAdminStore platformAdmins) {
        return new ListAgentUpgradesUseCase(upgrades, tenants, platformAdmins);
    }

    @Bean
    AgentUpgradeReports agentUpgradeReports(
            AgentStore agents,
            AgentUpgradeStore upgrades,
            UpgradeJobStore jobs,
            UpgradeJobService jobService,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Clock clock) {
        return new AgentUpgradeObserver(agents::findById, upgrades, jobs, jobService, audit, unitOfWork, clock);
    }

    @Bean
    DockerRegistryCipher dockerRegistryCipher(CredentialKeyring keyring) {
        return new AesGcmDockerRegistryCipher(keyring);
    }

    @Bean
    CreateDockerRegistryUseCase createDockerRegistryUseCase(
            DockerRegistryStore registries, DockerRegistryCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new CreateDockerRegistryUseCase(registries, cipher, audit, unitOfWork);
    }

    @Bean
    PullImageUseCase pullImageUseCase(
            AgentStore agents,
            DockerRegistryStore registries,
            DockerRegistryCipher cipher,
            DockerGateway docker,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new PullImageUseCase(agents, registries, cipher, docker, audit, unitOfWork, auditGaps);
    }

    @Bean
    RemoveImageUseCase removeImageUseCase(
            AgentStore agents,
            DockerGateway docker,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new RemoveImageUseCase(agents, docker, audit, unitOfWork, auditGaps);
    }

    @Bean
    DockerPullRegistry dockerPullRegistry() {
        return new DockerPullRegistry();
    }

    @Bean
    DockerExecRegistry dockerExecRegistry() {
        return new DockerExecRegistry();
    }

    @Bean(destroyMethod = "close")
    DockerPullExecutor dockerPullExecutor() {
        return new DockerPullExecutor();
    }

    @Bean
    DockerPullService dockerPullService(
            PullImageUseCase pulls, DockerPullRegistry registry, DockerPullExecutor executor) {
        return new DockerPullService(pulls, registry, executor);
    }

    @Bean
    CreateScriptUseCase createScriptUseCase(ScriptStore scripts, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new CreateScriptUseCase(scripts, audit, unitOfWork);
    }

    @Bean
    ListScriptsUseCase listScriptsUseCase(ScriptStore scripts) {
        return new ListScriptsUseCase(scripts);
    }

    @Bean
    UpdateScriptUseCase updateScriptUseCase(ScriptStore scripts, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new UpdateScriptUseCase(scripts, audit, unitOfWork);
    }

    @Bean
    DeleteScriptUseCase deleteScriptUseCase(
            ScriptStore scripts, ScriptTriggerStore triggers, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new DeleteScriptUseCase(scripts, triggers, audit, unitOfWork);
    }

    @Bean
    RunScriptUseCase runScriptUseCase(
            ScriptStore scripts,
            ScriptRunStore runs,
            AssetStore assets,
            AssetSecretCipher cipher,
            DispatchCommandUseCase dispatch,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps,
            CommandRunStore commandRuns,
            CommandRunExecutor commandRunExecutor,
            TenantVariableResolver tenantVariables) {
        return new RunScriptUseCase(
                scripts,
                runs,
                assets,
                cipher,
                dispatch,
                audit,
                unitOfWork,
                auditGaps,
                commandRuns,
                commandRunExecutor,
                tenantVariables);
    }

    @Bean
    CommandBatchService commandBatchService(
            CommandBatchStore batches,
            ScriptStore scripts,
            AgentStore agents,
            RunScriptUseCase runScript,
            CommandRunStore runs,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AbortCommandUseCase abortCommand) {
        return new CommandBatchService(batches, scripts, agents, runScript, runs, audit, unitOfWork, abortCommand);
    }

    @Bean
    CommandBatchDispatcher commandBatchDispatcher(
            CommandBatchStore batches,
            ScriptStore scripts,
            RunScriptUseCase runScript,
            CommandRunStore runs,
            PermissionResolver permissions,
            com.lightningpom.asset.client.UserDirectory users,
            Clock clock,
            com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics metrics) {
        return new CommandBatchDispatcher(batches, scripts, runScript, runs, permissions, users, clock, metrics);
    }

    @Bean
    ListScriptRunsUseCase listScriptRunsUseCase(ScriptStore scripts, ScriptRunStore runs) {
        return new ListScriptRunsUseCase(scripts, runs);
    }

    @Bean
    CreateScriptTriggerUseCase createScriptTriggerUseCase(
            ScriptStore scripts, ScriptTriggerStore triggers, AgentStore agents) {
        return new CreateScriptTriggerUseCase(scripts, triggers, agents);
    }

    @Bean
    ListScriptTriggersUseCase listScriptTriggersUseCase(ScriptStore scripts, ScriptTriggerStore triggers) {
        return new ListScriptTriggersUseCase(scripts, triggers);
    }

    @Bean
    RevokeScriptTriggerUseCase revokeScriptTriggerUseCase(ScriptStore scripts, ScriptTriggerStore triggers) {
        return new RevokeScriptTriggerUseCase(scripts, triggers);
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

    /**
     * Shared counters for the clustered delivery. The standalone default is an in-memory implementation
     * registered by {@code next-infra-standalone}, a module the cluster build does not ship, so a
     * per-instance throttle that an attacker can outrun by aiming at the next instance cannot be wired
     * here even by accident. Both adapters run the same conformance suite.
     */
    @Bean
    @Profile("cluster")
    LoginThrottle jdbcLoginThrottle(JdbcTemplate jdbc, TransactionTemplate transactions, DatabaseVendor vendor) {
        return new JdbcLoginThrottle(jdbc, transactions, vendor);
    }
}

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
package com.lightningpom.system.config;

import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.port.ReleasePackageStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.system.BackupHook;
import com.lightningpom.core.system.ReleaseChannel;
import com.lightningpom.core.system.RestartHook;
import com.lightningpom.core.system.SystemBackupStore;
import com.lightningpom.core.system.SystemCertificateStore;
import com.lightningpom.core.system.SystemSettingsStore;
import com.lightningpom.core.system.UpgradeJobStore;
import com.lightningpom.core.usecase.ListFleetAgentsUseCase;
import com.lightningpom.core.variable.TenantVariableCipher;
import com.lightningpom.core.variable.TenantVariableResolver;
import com.lightningpom.core.variable.TenantVariableStore;
import com.lightningpom.system.controlplane.application.PlatformUpgradeExecutor;
import com.lightningpom.system.controlplane.application.S3ObjectStore;
import com.lightningpom.system.controlplane.application.SystemBackupService;
import com.lightningpom.system.controlplane.application.SystemCertificateService;
import com.lightningpom.system.controlplane.application.SystemSettingsService;
import com.lightningpom.system.controlplane.application.UpdateCheckService;
import com.lightningpom.system.controlplane.application.UpgradeJobService;
import com.lightningpom.system.controlplane.application.UpgradeOutcomeReporter;
import com.lightningpom.system.controlplane.config.UpdateConfiguration;
import com.lightningpom.system.controlplane.upgrade.GiteeReleaseChannel;
import com.lightningpom.system.controlplane.upgrade.LocalReleaseChannel;
import com.lightningpom.system.controlplane.upgrade.ReleaseFetcher;
import com.lightningpom.system.controlplane.variable.AesGcmTenantVariableCipher;
import com.lightningpom.system.core.system.PlatformDatabase;
import com.lightningpom.system.core.system.SystemBackupKey;
import com.lightningpom.system.core.system.SystemBackupObjectStore;
import com.lightningpom.system.core.system.SystemCertificateKey;
import com.lightningpom.system.core.system.UpgradePackage;
import com.lightningpom.system.core.variable.StoredTenantVariables;
import com.lightningpom.system.infra.jdbc.system.JdbcPlatformDatabase;
import com.lightningpom.system.infra.jdbc.system.JdbcSystemBackupStore;
import com.lightningpom.system.infra.jdbc.system.JdbcSystemCertificateStore;
import com.lightningpom.system.infra.jdbc.system.JdbcSystemSettingsStore;
import com.lightningpom.system.infra.jdbc.system.JdbcUpgradeJobStore;
import com.lightningpom.system.infra.jdbc.variable.JdbcTenantVariableStore;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
public class SystemConfigConfiguration {

    /** The tenant-wide variable set; shared for the same reason every other row store is. */
    @Bean
    TenantVariableStore tenantVariableStore(JdbcTemplate jdbc) {
        return new JdbcTenantVariableStore(jdbc);
    }

    @Bean
    SystemBackupStore systemBackupStore(JdbcTemplate jdbc) {
        return new JdbcSystemBackupStore(jdbc);
    }

    @Bean
    SystemCertificateStore systemCertificateStore(JdbcTemplate jdbc) {
        return new JdbcSystemCertificateStore(jdbc);
    }

    @Bean
    SystemSettingsStore systemSettingsStore(JdbcTemplate jdbc) {
        return new JdbcSystemSettingsStore(jdbc);
    }

    @Bean
    UpgradeJobStore upgradeJobStore(JdbcTemplate jdbc) {
        return new JdbcUpgradeJobStore(jdbc);
    }

    @Bean
    PlatformDatabase platformDatabase(JdbcTemplate jdbc) {
        return new JdbcPlatformDatabase(jdbc);
    }

    private static final Logger log = LoggerFactory.getLogger(UpdateConfiguration.class);

    @Bean
    ReleaseChannel releaseChannel(
            @Value("${lightningpom.upgrade.channel-repo:}") String repo,
            @Value("${lightningpom.upgrade.channel-token:}") String token,
            @Value("${lightningpom.upgrade.channel-timeout-seconds:10}") long timeoutSeconds,
            @Value("${lightningpom.system.upgrade-dir:upgrades}") String directory) {
        if (repo.isBlank()) {
            return new LocalReleaseChannel(Path.of(directory));
        }
        HttpClient http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(timeoutSeconds))
                .build();
        return new GiteeReleaseChannel(http, repo, Duration.ofSeconds(timeoutSeconds), token, 100);
    }

    @Bean
    ReleasePackageStore releasePackages(
            @Value("${lightningpom.upgrade.channel-token:}") String token,
            @Value("${lightningpom.upgrade.channel-timeout-seconds:10}") long timeoutSeconds) {
        HttpClient http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(timeoutSeconds))
                .build();
        return new ReleaseFetcher(http, Duration.ofSeconds(timeoutSeconds), token);
    }

    /**
     * The whole-fleet machine view the upgrade card reads. The stores are shared-kernel adapters supplied by
     * platform-starter, so this use case belongs wherever the upgrade page needs it; keeping it local avoids a
     * runtime dependency on asset-operations just for a read that all three stores can answer directly.
     */
    @Bean
    ListFleetAgentsUseCase listFleetAgentsUseCase(
            AgentStore agents, TenantStore tenants, PlatformAdminStore platformAdmins) {
        return new ListFleetAgentsUseCase(agents, tenants, platformAdmins);
    }

    @Bean
    UpdateCheckService updateCheckService(
            ReleaseChannel channel, ListFleetAgentsUseCase fleet, PlatformAdminStore platformAdmins) {
        return new UpdateCheckService(channel, fleet, platformAdmins);
    }

    @Bean
    UpgradeJobService upgradeJobService(UpgradeJobStore jobs, PlatformAdminStore platformAdmins, Clock clock) {
        return new UpgradeJobService(jobs, platformAdmins, clock);
    }

    @Bean
    PlatformUpgradeExecutor platformUpgradeExecutor(
            ReleaseChannel channel,
            ReleasePackageStore packages,
            UpgradeJobService jobs,
            RestartHook restart,
            BackupHook backup,
            @Value("${lightningpom.upgrade.require-backup:true}") boolean requireBackup,
            @Value("${lightningpom.system.upgrade-public-key:}") String publicKey,
            Path upgradeInstallRoot,
            @Value("${lightningpom.upgrade.health-window-seconds:30}") long healthWindowSeconds,
            Clock clock,
            AuditRecorder audit) {
        return new PlatformUpgradeExecutor(
                channel,
                packages,
                jobs,
                restart,
                backup,
                requireBackup,
                UpgradePackage.parseTrust(publicKey),
                upgradeInstallRoot,
                Duration.ofSeconds(healthWindowSeconds),
                clock,
                audit);
    }

    @Bean
    UpgradeOutcomeReporter upgradeOutcomeReporter(
            UpgradeJobStore jobs, UpgradeJobService service, Path upgradeInstallRoot, Clock clock) {
        return new UpgradeOutcomeReporter(jobs, service, upgradeInstallRoot, clock);
    }

    @Bean
    TenantVariableCipher tenantVariableCipher(CredentialKeyring keyring) {
        return new AesGcmTenantVariableCipher(keyring);
    }

    @Bean
    TenantVariableResolver tenantVariableResolver(TenantVariableStore store, TenantVariableCipher cipher) {
        return new StoredTenantVariables(store, cipher);
    }

    @Bean
    SystemCertificateService systemCertificateService(
            SystemCertificateStore store,
            @Value("${lightningpom.system.certificate-key:}") String key,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new SystemCertificateService(store, SystemCertificateKey.fromBase64(key), audit, unitOfWork);
    }

    @Bean
    SystemSettingsService systemSettingsService(
            SystemSettingsStore settings, PlatformDatabase database, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new SystemSettingsService(settings, database, audit, unitOfWork);
    }

    @Bean
    SystemBackupService systemBackupService(
            PlatformDatabase database,
            SystemBackupStore store,
            @Value("${lightningpom.system.backup-key:}") String key,
            @Value("${lightningpom.system.backup-dir:backups}") String directory,
            @Value("${lightningpom.system.backup.s3.endpoint:}") String s3Endpoint,
            @Value("${lightningpom.system.backup.s3.bucket:}") String s3Bucket,
            @Value("${lightningpom.system.backup.s3.region:us-east-1}") String s3Region,
            @Value("${lightningpom.system.backup.s3.access-key:}") String s3AccessKey,
            @Value("${lightningpom.system.backup.s3.secret-key:}") String s3SecretKey,
            @Value("${lightningpom.system.backup.s3.prefix:}") String s3Prefix,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        SystemBackupObjectStore objects =
                s3Endpoint.isBlank() || s3Bucket.isBlank() || s3AccessKey.isBlank() || s3SecretKey.isBlank()
                        ? null
                        : new S3ObjectStore(
                                URI.create(s3Endpoint), s3Bucket, s3Region, s3AccessKey, s3SecretKey, s3Prefix);
        return new SystemBackupService(
                database, store, SystemBackupKey.fromBase64(key), Path.of(directory), objects, audit, unitOfWork);
    }
}

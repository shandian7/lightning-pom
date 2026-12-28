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

import com.lightningpom.asset.controlplane.asset.AesGcmAssetSecretCipher;
import com.lightningpom.asset.controlplane.asset.MinaSftpFileGateway;
import com.lightningpom.asset.controlplane.asset.MinaSshProbe;
import com.lightningpom.asset.controlplane.service.AesGcmServiceEnvironmentCipher;
import com.lightningpom.asset.controlplane.transfer.SpoolReleaseBackupStore;
import com.lightningpom.asset.controlplane.transfer.TransferSpool;
import com.lightningpom.asset.core.agent.AgentUpgradeStore;
import com.lightningpom.asset.core.asset.SshProbe;
import com.lightningpom.asset.core.command.CommandBatchStore;
import com.lightningpom.asset.core.command.CommandRunStore;
import com.lightningpom.asset.core.script.ScriptRunStore;
import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.asset.core.service.ServiceDefinitionStore;
import com.lightningpom.asset.core.service.ServiceEnvironmentCipher;
import com.lightningpom.asset.core.terminal.TerminalTicketStore;
import com.lightningpom.asset.infra.jdbc.agent.JdbcAgentUpgradeStore;
import com.lightningpom.asset.infra.jdbc.command.JdbcCommandBatchStore;
import com.lightningpom.asset.infra.jdbc.command.JdbcCommandRunStore;
import com.lightningpom.asset.infra.jdbc.script.JdbcScriptRunStore;
import com.lightningpom.asset.infra.jdbc.script.JdbcScriptStore;
import com.lightningpom.asset.infra.jdbc.service.JdbcServiceDefinitionStore;
import com.lightningpom.asset.infra.jdbc.terminal.JdbcTerminalTicketStore;
import com.lightningpom.asset.infra.jdbc.throttle.JdbcLoginThrottle;
import com.lightningpom.controlplane.crypto.AesGcmDockerRegistryCipher;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.docker.DockerRegistryCipher;
import com.lightningpom.core.docker.DockerRegistryStore;
import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.core.port.ReleaseBackupStore;
import com.lightningpom.core.script.ScriptTriggerStore;
import com.lightningpom.core.service.ServiceRuntimeStore;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.asset.JdbcAssetStore;
import com.lightningpom.platform.infra.jdbc.docker.JdbcDockerRegistryStore;
import com.lightningpom.platform.infra.jdbc.script.JdbcScriptTriggerStore;
import com.lightningpom.platform.infra.jdbc.service.JdbcServiceRuntimeStore;
import java.nio.file.Path;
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
    ServiceEnvironmentCipher serviceEnvironmentCipher(CredentialKeyring keyring) {
        return new AesGcmServiceEnvironmentCipher(keyring);
    }

    @Bean
    AgentUpgradeStore agentUpgradeStore(JdbcTemplate jdbc) {
        return new JdbcAgentUpgradeStore(jdbc);
    }

    @Bean
    DockerRegistryCipher dockerRegistryCipher(CredentialKeyring keyring) {
        return new AesGcmDockerRegistryCipher(keyring);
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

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
package com.lightningpom.asset.controlplane.config;

import com.lightningpom.asset.controlplane.asset.MinaSftpFileGateway;
import com.lightningpom.asset.core.asset.AssetFileGateway;
import com.lightningpom.asset.core.asset.SshProbe;
import com.lightningpom.asset.core.terminal.TerminalTicketStore;
import com.lightningpom.asset.core.usecase.BrowseAgentFilesUseCase;
import com.lightningpom.asset.core.usecase.CreateAssetUseCase;
import com.lightningpom.asset.core.usecase.DeleteAssetUseCase;
import com.lightningpom.asset.core.usecase.DeleteAssetWithTerminalsUseCase;
import com.lightningpom.asset.core.usecase.GetAssetUseCase;
import com.lightningpom.asset.core.usecase.ListAssetFilesUseCase;
import com.lightningpom.asset.core.usecase.ProbeAssetUseCase;
import com.lightningpom.asset.core.usecase.ReadAssetFileUseCase;
import com.lightningpom.asset.core.usecase.ResetAssetHostKeyUseCase;
import com.lightningpom.asset.core.usecase.UpdateAssetUseCase;
import com.lightningpom.asset.core.usecase.WriteAssetFileUseCase;
import com.lightningpom.core.agent.AgentLabelStore;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.FileBrowseGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.terminal.TerminalSessionCloser;
import com.lightningpom.core.usecase.DeleteAgentLabelUseCase;
import com.lightningpom.core.usecase.ListAgentLabelsUseCase;
import com.lightningpom.core.usecase.ListAssetsUseCase;
import com.lightningpom.core.usecase.ListFleetAgentsUseCase;
import com.lightningpom.core.usecase.SetAgentLabelUseCase;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class AssetConfiguration {

    @Bean
    ListAssetsUseCase listAssetsUseCase(AssetStore assets) {
        return new ListAssetsUseCase(assets);
    }

    /** The process-local counters this service publishes; a test context without a registry keeps them unrecorded. */
    @Bean
    ControlPlaneMetrics controlPlaneMetrics(ObjectProvider<MeterRegistry> registry, AuditGapCounter auditGaps) {
        MeterRegistry metrics = registry.getIfAvailable();
        return metrics == null ? ControlPlaneMetrics.unrecorded() : new ControlPlaneMetrics(metrics, auditGaps);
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

    @Bean
    BrowseAgentFilesUseCase browseAgentFilesUseCase(AgentStore agents, FileBrowseGateway browse) {
        return new BrowseAgentFilesUseCase(agents, browse);
    }

    @Bean
    ListFleetAgentsUseCase listFleetAgentsUseCase(
            AgentStore agents, TenantStore tenants, PlatformAdminStore platformAdmins) {
        return new ListFleetAgentsUseCase(agents, tenants, platformAdmins);
    }

    @Bean
    ListAgentLabelsUseCase listAgentLabelsUseCase(AgentStore agents, AgentLabelStore labels) {
        return new ListAgentLabelsUseCase(agents, labels);
    }

    @Bean
    SetAgentLabelUseCase setAgentLabelUseCase(AgentStore agents, AgentLabelStore labels) {
        return new SetAgentLabelUseCase(agents, labels);
    }

    @Bean
    DeleteAgentLabelUseCase deleteAgentLabelUseCase(AgentStore agents, AgentLabelStore labels) {
        return new DeleteAgentLabelUseCase(agents, labels);
    }
}

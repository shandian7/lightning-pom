package com.lightningpom.controlplane.mcp;

import com.lightningpom.controlplane.mcp.client.AddressPolicy;
import com.lightningpom.controlplane.mcp.client.McpClientProperties;
import com.lightningpom.controlplane.mcp.client.McpNetworkGuard;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.mcp.McpClientStore;
import com.lightningpom.core.mcp.McpConfirmationStore;
import com.lightningpom.core.mcp.McpServerSecretCipher;
import com.lightningpom.core.mcp.McpServerStore;
import com.lightningpom.core.usecase.ChangeContainerStateUseCase;
import com.lightningpom.core.usecase.DeleteServiceUseCase;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.core.usecase.GetAssetUseCase;
import com.lightningpom.core.usecase.ListAssetsUseCase;
import com.lightningpom.core.usecase.ListDockerContainersUseCase;
import com.lightningpom.core.usecase.ListScriptsUseCase;
import com.lightningpom.core.usecase.ListServicesUseCase;
import com.lightningpom.core.usecase.ManagePipelinesUseCase;
import com.lightningpom.core.usecase.OpenDockerExecUseCase;
import com.lightningpom.core.usecase.ReadAuditChainUseCase;
import com.lightningpom.core.usecase.ReadMetricHistoryUseCase;
import com.lightningpom.core.usecase.ReadServiceLogsUseCase;
import com.lightningpom.core.usecase.RestartServiceUseCase;
import com.lightningpom.core.usecase.RunPipelineUseCase;
import com.lightningpom.core.usecase.StartBuildReleaseUseCase;
import com.lightningpom.core.usecase.StartBuildRunUseCase;
import com.lightningpom.core.usecase.StartServiceUseCase;
import com.lightningpom.core.usecase.StopServiceUseCase;
import com.lightningpom.core.usecase.ViewPipelineUseCase;
import com.lightningpom.core.usecase.WriteAgentFileUseCase;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the MCP surface from use cases already registered for the console, plus the outbound client chain. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(McpClientProperties.class)
public class McpConfiguration {

    @Bean
    McpToolRegistry mcpToolRegistry(
            ListAssetsUseCase assets,
            GetAssetUseCase asset,
            ListScriptsUseCase scripts,
            ObjectProvider<ManagePipelinesUseCase> pipelines,
            ObjectProvider<ViewPipelineUseCase> pipelineView,
            ReadServiceLogsUseCase serviceLogs,
            ListServicesUseCase services,
            ListDockerContainersUseCase containers,
            ReadMetricHistoryUseCase metrics,
            ReadAuditChainUseCase auditChain,
            AuditRecorder audit,
            Clock clock) {
        return new McpToolRegistry(
                assets,
                asset,
                scripts,
                pipelines.getIfAvailable(),
                pipelineView.getIfAvailable(),
                serviceLogs,
                services,
                containers,
                metrics,
                auditChain,
                audit,
                clock);
    }

    @Bean
    McpClientService mcpClientService(
            McpClientStore clients, CredentialKeyring keyring, AuditRecorder audit, Clock clock) {
        return new McpClientService(clients, keyring, audit, clock);
    }

    @Bean
    McpSessionStore mcpSessionStore() {
        return new McpSessionStore();
    }

    @Bean
    McpWriteToolRegistry mcpWriteToolRegistry(
            DispatchCommandUseCase dispatch,
            WriteAgentFileUseCase files,
            ObjectProvider<RunPipelineUseCase> pipelines,
            StartBuildRunUseCase builds,
            ChangeContainerStateUseCase containers,
            OpenDockerExecUseCase dockerExec,
            StartServiceUseCase startService,
            StopServiceUseCase stopService,
            RestartServiceUseCase restartService,
            DeleteServiceUseCase deleteService,
            StartBuildReleaseUseCase releases,
            CredentialKeyring keyring,
            McpConfirmationStore confirmations,
            AuditRecorder audit,
            Clock clock) {
        return new McpWriteToolRegistry(
                dispatch,
                files,
                pipelines.getIfAvailable(),
                builds,
                containers,
                dockerExec,
                startService,
                stopService,
                restartService,
                deleteService,
                releases,
                keyring,
                confirmations,
                audit,
                clock);
    }

    @Bean
    McpNetworkGuard mcpNetworkGuard(McpClientProperties properties) {
        return new McpNetworkGuard(AddressPolicy.from(properties));
    }

    @Bean
    McpServerSecretCipher mcpServerSecretCipher(CredentialKeyring keyring) {
        return new McpServerSecretCipherImpl(keyring);
    }

    @Bean
    McpServerService mcpServerService(
            McpServerStore store,
            McpServerSecretCipher cipher,
            McpNetworkGuard network,
            McpToolSchemaPolicy schemaPolicy,
            AuditRecorder audit,
            Clock clock) {
        return new McpServerService(store, cipher, network, schemaPolicy, audit, clock);
    }

    @Bean
    McpToolSchemaPolicy mcpToolSchemaPolicy() {
        return new McpToolSchemaPolicy();
    }
}

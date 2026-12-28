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
package com.lightningpom.ai.config;

import com.lightningpom.ai.client.McpAssetClient;
import com.lightningpom.ai.client.McpMetricsClient;
import com.lightningpom.ai.client.McpPipelineBuildClient;
import com.lightningpom.ai.client.McpPipelineCatalogClient;
import com.lightningpom.ai.client.McpPipelineRunClient;
import com.lightningpom.ai.controlplane.mcp.McpToolRegistry;
import com.lightningpom.ai.controlplane.mcp.McpWriteToolRegistry;
import com.lightningpom.client.execution.RemoteCommandGateway;
import com.lightningpom.client.execution.RemoteDockerGateway;
import com.lightningpom.client.execution.RemoteFileGateway;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.mcp.McpConfirmationStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.FileWriteGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.CommandGuardPolicy;
import com.lightningpom.core.usecase.ChangeContainerStateUseCase;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.core.usecase.ListAssetsUseCase;
import com.lightningpom.core.usecase.ListDockerContainersUseCase;
import com.lightningpom.core.usecase.OpenDockerExecUseCase;
import com.lightningpom.core.usecase.ReadAuditChainUseCase;
import com.lightningpom.core.usecase.WriteAgentFileUseCase;
import java.time.Clock;
import java.util.Arrays;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * The execution half of the MCP tool surface, reached over the access gateway's internal door.
 *
 * <p>The registries in this module expose the console's own use cases to an MCP caller, so the same
 * command shadow/enforce policy, row scope and audit chain apply. In the monolith those use cases sat
 * beside their stores; after the split they are assembled here from the shared kernel's stores - the
 * agent roster and asset table are shared rows every service reads - plus a remote gateway that carries
 * the call to the process holding the agent's live session.
 *
 * <p>Nothing here opens a second door: the clients go to {@code /internal/**} on the access gateway and
 * carry the deployment's service token like every other peer call.
 */
@Configuration(proxyBeanMethods = false)
public class AiExecutionConfiguration {

    @Bean
    CommandGateway commandGateway(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.access-gateway.url:http://127.0.0.1:18081}") String baseUrl) {
        return new RemoteCommandGateway(builder, baseUrl);
    }

    @Bean
    DockerGateway dockerGateway(
            RestClient.Builder builder,
            com.lightningpom.platform.controlplane.security.InternalServiceAuth auth,
            @Value("${lightningpom.remote.access-gateway.url:http://127.0.0.1:18081}") String baseUrl) {
        return new RemoteDockerGateway(builder, baseUrl, auth);
    }

    @Bean
    FileWriteGateway fileWriteGateway(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.access-gateway.url:http://127.0.0.1:18081}") String baseUrl) {
        return new RemoteFileGateway(builder, baseUrl);
    }

    /** The read tools' use cases, backed by the shared roster and asset rows. */
    @Bean
    ListAssetsUseCase listAssetsUseCase(AssetStore assets) {
        return new ListAssetsUseCase(assets);
    }

    @Bean
    ListDockerContainersUseCase listDockerContainersUseCase(AgentStore agents, DockerGateway docker) {
        return new ListDockerContainersUseCase(agents, docker);
    }

    @Bean
    ReadAuditChainUseCase readAuditChainUseCase(AuditRecorder audit) {
        return new ReadAuditChainUseCase(audit);
    }

    /**
     * The deployment's optional deny policy (P2#15), read from the same two properties the console's own
     * dispatcher reads so an MCP call and a console click refuse the same argv.
     */
    @Bean
    CommandGuardPolicy commandGuardPolicy(
            @Value("${lightningpom.command.guard-enabled:false}") boolean enabled,
            @Value("${lightningpom.command.denied-argv:}") String deniedArgv) {
        return new CommandGuardPolicy(
                enabled,
                Arrays.stream(deniedArgv.split(","))
                        .map(String::trim)
                        .filter(entry -> !entry.isEmpty())
                        .toList());
    }

    @Bean
    DispatchCommandUseCase dispatchCommandUseCase(
            AgentStore agents,
            CommandGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps,
            CommandGuardPolicy guard) {
        return new DispatchCommandUseCase(agents, gateway, audit, unitOfWork, auditGaps, guard);
    }

    @Bean
    WriteAgentFileUseCase writeAgentFileUseCase(
            AgentStore agents,
            FileWriteGateway writes,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter gaps) {
        return new WriteAgentFileUseCase(agents, writes, audit, unitOfWork, gaps);
    }

    @Bean
    ChangeContainerStateUseCase changeContainerStateUseCase(
            AgentStore agents,
            DockerGateway gateways,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new ChangeContainerStateUseCase(agents, gateways, audit, unitOfWork, auditGaps);
    }

    @Bean
    OpenDockerExecUseCase openDockerExecUseCase(
            AgentStore agents, DockerGateway gateways, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new OpenDockerExecUseCase(agents, gateways, audit, unitOfWork);
    }

    @Bean
    McpToolRegistry mcpToolRegistry(
            ListAssetsUseCase assets,
            McpAssetClient asset,
            McpPipelineCatalogClient pipelines,
            McpPipelineRunClient pipelineView,
            ListDockerContainersUseCase containers,
            McpMetricsClient metrics,
            ReadAuditChainUseCase auditChain,
            AuditRecorder audit,
            Clock clock) {
        return new McpToolRegistry(
                assets, asset, pipelines, pipelineView, containers, metrics, auditChain, audit, clock);
    }

    @Bean
    McpWriteToolRegistry mcpWriteToolRegistry(
            DispatchCommandUseCase dispatch,
            WriteAgentFileUseCase files,
            McpPipelineRunClient pipelines,
            McpPipelineBuildClient builds,
            ChangeContainerStateUseCase containers,
            OpenDockerExecUseCase dockerExec,
            McpAssetClient services,
            CredentialKeyring keyring,
            McpConfirmationStore confirmations,
            AuditRecorder audit,
            Clock clock) {
        return new McpWriteToolRegistry(
                dispatch,
                files,
                pipelines,
                builds,
                containers,
                dockerExec,
                services,
                keyring,
                confirmations,
                audit,
                clock);
    }
}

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
package com.lightningpom.pipeline.client;

import com.lightningpom.client.RemoteTenantVariableResolver;
import com.lightningpom.client.execution.RemoteCommandGateway;
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.FileDeleteGateway;
import com.lightningpom.core.port.FilePullGateway;
import com.lightningpom.core.variable.TenantVariableResolver;
import com.lightningpom.pipeline.core.port.ReleaseFilePusher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * The wiring of this module's client package.
 *
 * <p>Every port here is answered by another service: the command-run rows, the script library, the file
 * channel and the transfer spool live with the asset-operations service, and the agent sessions live with
 * the access-gateway service. The addresses are properties, because the services are deployed separately
 * and an address is a deployment fact rather than a constant in the code.
 *
 * <p>The callback address is this service's own address as the rest of the cluster sees it; the peer
 * appends the event name to the path the client package publishes.
 */
@Configuration(proxyBeanMethods = false)
public class PipelineClientConfiguration {

    /** The command-run rows a pipeline stage reads back after it dispatched a command. */
    @Bean
    CommandRunStore commandRunStore(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.asset-operations.url:http://127.0.0.1:18083}") String baseUrl) {
        return new UnwiredCommandRunStore(builder, baseUrl);
    }

    /** The script library the pipeline's stages and the build's releases run from. */
    @Bean
    ScriptStore scriptStore(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.asset-operations.url:http://127.0.0.1:18083}") String baseUrl) {
        return new UnwiredScriptStore(builder, baseUrl);
    }

    /**
     * The rollback's push, answered by asset-operations. The ledger, the audit pair and the room check belong to
     * the service that owns transfers; this process only names the operator and ships the bytes.
     */
    @Bean
    ReleaseFilePusher releaseFilePusher(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.asset-operations.url:http://127.0.0.1:18083}") String baseUrl) {
        return new RemoteReleaseFilePusher(builder, baseUrl);
    }

    /**
     * The build session, which only the gateway can open - it holds the runner's socket. Everything else about a
     * build is this service's; the frames themselves never leave the access gateway, so this client asks it to
     * open the run and then reads back the transcript and the outcome.
     */
    @Bean
    @ConditionalOnMissingBean
    BuildGateway buildGateway(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.access-gateway.url:http://127.0.0.1:18081}") String baseUrl) {
        return new RemoteBuildGateway(builder, baseUrl);
    }

    /** Notifying a channel belongs to observability: it holds the endpoint and the sealed credential. */
    @Bean
    @ConditionalOnMissingBean
    AlertChannelSender alertChannelSender(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.observability.url:http://127.0.0.1:18086}") String baseUrl) {
        return new RemoteAlertChannelSender(builder, baseUrl);
    }

    /** Aborting a stage's command goes to the gateway that owns the agent's session. */
    @Bean
    @ConditionalOnMissingBean
    CommandGateway commandGateway(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.access-gateway.url:http://127.0.0.1:18081}") String baseUrl) {
        return new RemoteCommandGateway(builder, baseUrl);
    }

    /** Pulling an artifact off a runner: the bytes cross, the agent's own size and digest travel with them. */
    @Bean
    @ConditionalOnMissingBean
    FilePullGateway filePullGateway(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.access-gateway.url:http://127.0.0.1:18081}") String baseUrl) {
        return new RemoteFilePullGateway(builder, baseUrl);
    }

    /** The tenant's variables with their secrets opened, answered by system-config where they are stored. */
    @Bean
    TenantVariableResolver tenantVariableResolver(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.system-config.url:http://127.0.0.1:18087}") String baseUrl) {
        return new RemoteTenantVariableResolver(builder, baseUrl);
    }

    /**
     * Taking a released file back off a machine goes straight to the gateway that holds the agent link - deletion
     * keeps no ledger and writes no audit row, so there is no owner beyond the transport.
     */
    @Bean
    FileDeleteGateway fileDeleteGateway(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.access-gateway.url:http://127.0.0.1:18081}") String baseUrl) {
        return new RemoteFileDeleteGateway(builder, baseUrl);
    }

    /** The file channel a release reads its artifacts through. */
    @Bean
    PullFileUseCase pullFileUseCase(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.asset-operations.url:http://127.0.0.1:18083}") String baseUrl) {
        return new UnwiredPullFileUseCase(builder, baseUrl);
    }

    /** Running a stored script on a machine, and the two callbacks a tracked run carries. */
    @Bean
    UnwiredRunScriptUseCase runScriptUseCase(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.asset-operations.url:http://127.0.0.1:18083}") String baseUrl,
            @Value("${lightningpom.remote.callback-url:http://localhost:18084}") String callbackUrl) {
        return new UnwiredRunScriptUseCase(builder, baseUrl, callbackUrl + UnwiredRunScriptUseCase.CALLBACK_PATH);
    }

    /** The spool the control plane's own files cross on their way through the transfer boundary. */
    @Bean
    TransferSpool transferSpool(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.asset-operations.url:http://127.0.0.1:18083}") String baseUrl) {
        return new UnwiredTransferSpool(builder, baseUrl);
    }

    /**
     * The agent sessions, with the address the broker calls back on.
     *
     * <p>The sessions live with the access-gateway service; this service only hears what it needs to hear
     * about them.
     */
    @Bean
    UnwiredAgentSessionHandler agentSessionHandler(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.access-gateway.url:http://127.0.0.1:18081}") String baseUrl,
            @Value("${lightningpom.remote.callback-url:http://localhost:18084}") String callbackUrl) {
        return new UnwiredAgentSessionHandler(builder, baseUrl, callbackUrl + UnwiredAgentSessionHandler.CALLBACK_PATH);
    }
}

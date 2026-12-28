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
package com.lightningpom.asset.client;

import com.lightningpom.asset.client.execution.RemoteAgentUpgradeGateway;
import com.lightningpom.asset.client.execution.RemoteServiceGateway;
import com.lightningpom.client.RemoteTenantVariableResolver;
import com.lightningpom.client.execution.RemoteCommandGateway;
import com.lightningpom.client.execution.RemoteDockerGateway;
import com.lightningpom.client.execution.RemoteFileGateway;
import com.lightningpom.core.port.InternalRequestSigner;
import com.lightningpom.core.port.ReleasePackageStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * The wiring of this module's client package.
 *
 * <p>Three of the four ports here are answered by another service and one is answered by this module's own
 * account table: the account table is part of the shared kernel, so a name it already holds is read from it
 * directly rather than over a hop that would buy nothing.
 *
 * <p>The addresses are properties, because the services are deployed separately and an address is a
 * deployment fact rather than a constant in the code.
 */
@Configuration(proxyBeanMethods = false)
public class AssetClientConfiguration {

    /** Docker, Swarm and interactive exec, answered by the gateway that holds the agent's live session. */
    @Bean
    RemoteDockerGateway dockerGateway(
            RestClient.Builder builder,
            InternalRequestSigner auth,
            @Value("${lightningpom.remote.access-gateway.url:http://127.0.0.1:18081}") String baseUrl) {
        return new RemoteDockerGateway(builder, baseUrl, auth);
    }

    /** The command channel, answered by the gateway that holds the agent's live session. */
    @Bean
    RemoteCommandGateway commandGateway(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.access-gateway.url:http://127.0.0.1:18081}") String baseUrl) {
        return new RemoteCommandGateway(builder, baseUrl);
    }

    /** Service definitions and actions, answered by the gateway that holds the agent's live session. */
    @Bean
    RemoteServiceGateway serviceGateway(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.access-gateway.url:http://127.0.0.1:18081}") String baseUrl) {
        return new RemoteServiceGateway(builder, baseUrl);
    }

    /** The agent-upgrade conversation, answered by the gateway that holds the agent's live session. */
    @Bean
    RemoteAgentUpgradeGateway agentUpgradeGateway(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.access-gateway.url:http://127.0.0.1:18081}") String baseUrl) {
        return new RemoteAgentUpgradeGateway(builder, baseUrl);
    }

    /** The agent's file face, answered by the gateway that holds the agent's live session. */
    @Bean
    RemoteFileGateway fileGateway(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.access-gateway.url:http://127.0.0.1:18081}") String baseUrl) {
        return new RemoteFileGateway(builder, baseUrl);
    }

    /** Account names and roles live with the identity service. */
    @Bean
    UserDirectory userDirectory(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.identity-access.url:http://127.0.0.1:18082}") String baseUrl) {
        return new RemoteUserDirectory(builder, baseUrl);
    }

    /** The tenant registry lives with the identity service. */
    @Bean
    com.lightningpom.core.identity.TenantStore tenantStore(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.identity-access.url:http://127.0.0.1:18082}") String baseUrl) {
        return new RemoteTenantStore(builder, baseUrl);
    }

    /** The platform-administrator list lives with the identity service. */
    @Bean
    com.lightningpom.core.security.PlatformAdminStore platformAdminStore(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.identity-access.url:http://127.0.0.1:18082}") String baseUrl) {
        return new RemotePlatformAdminStore(builder, baseUrl);
    }

    /** Effective permissions are resolved by the identity service from its role tables. */
    @Bean
    com.lightningpom.core.security.PermissionResolver permissionResolver(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.identity-access.url:http://127.0.0.1:18082}") String baseUrl) {
        return new RemotePermissionResolver(builder, baseUrl);
    }

    /** Session liveness is read from the identity service's registry. */
    @Bean
    com.lightningpom.core.port.SessionRegistry sessionRegistry(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.identity-access.url:http://127.0.0.1:18082}") String baseUrl) {
        return new RemoteSessionRegistry(builder, baseUrl);
    }

    /** The tenant's variables, with secrets opened by the service that owns the variable store. */
    @Bean
    com.lightningpom.core.variable.TenantVariableResolver tenantVariableResolver(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.system-config.url:http://127.0.0.1:18087}") String baseUrl) {
        return new RemoteTenantVariableResolver(builder, baseUrl);
    }

    /** The upgrade job ledger lives with the system-config service. */
    @Bean
    com.lightningpom.core.system.UpgradeJobStore upgradeJobStore(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.system-config.url:http://127.0.0.1:18087}") String baseUrl) {
        return new RemoteUpgradeJobStore(builder, baseUrl);
    }

    /** The release channel lives with the system-config service. */
    @Bean
    com.lightningpom.core.system.ReleaseChannel releaseChannel(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.system-config.url:http://127.0.0.1:18087}") String baseUrl) {
        return new RemoteReleaseChannel(builder, baseUrl);
    }

    /** The upgrade job ledger and the release channel live with the system-config service. */
    @Bean
    UpgradeJobService upgradeJobService(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.system-config.url:http://127.0.0.1:18087}") String baseUrl) {
        return new RemoteUpgradeJobService(builder, baseUrl);
    }

    /** The release channel's packages live with the system-config service. */
    @Bean
    ReleasePackageStore releasePackageStore(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.system-config.url:http://127.0.0.1:18087}") String baseUrl) {
        return new RemoteReleasePackageStore(builder, baseUrl);
    }

    /**
     * The agent sessions live with the access-gateway service.
     *
     * <p>The callback address is this service's own address as the rest of the cluster sees it; the broker
     * appends the event name to the path the client package publishes.
     */
    @Bean(destroyMethod = "close")
    RemoteAgentSessionBroker agentSessionBroker(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.access-gateway.url:http://127.0.0.1:18081}") String baseUrl,
            @Value("${lightningpom.remote.callback-url:http://localhost:18083}") String callbackUrl) {
        return new RemoteAgentSessionBroker(builder, baseUrl, callbackUrl + RemoteAgentSessionBroker.CALLBACK_PATH);
    }
}

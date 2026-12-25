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
import com.lightningpom.ai.client.RemoteMcpAssetClient;
import com.lightningpom.ai.client.RemoteMcpMetricsClient;
import com.lightningpom.ai.client.RemotePipelineClient;
import com.lightningpom.client.RemoteTenantVariableResolver;
import com.lightningpom.controlplane.crypto.CredentialEnvelopes;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.variable.TenantVariableCipher;
import com.lightningpom.core.variable.TenantVariableResolver;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.web.client.RestClient;

/**
 * The aigc service's outbound ports.
 *
 * <p>Everything here reaches a peer service over its internal door rather than reading another service's
 * table: the tenant variables are owned by system-config, and the asset, metric and pipeline reads the MCP
 * tools expose are owned by asset-operations, observability and pipeline-build. The tenant-variable cipher is
 * the exception - it is a shared-kernel envelope over the local keyring, the same one identity and
 * system-config seal with, so a variable opened here can be trusted without a network hop.
 *
 * <p>The {@code RestClient.Builder} is prototype-scoped: each client puts its own base URL on the builder, so a
 * shared instance would let the last client configured win. The condition leaves a deployment that brings its
 * own builder with one builder rather than two.
 */
@Configuration(proxyBeanMethods = false)
public class AiKnowledgeClientConfiguration {

    @Bean
    @Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
    @ConditionalOnMissingBean(RestClient.Builder.class)
    RestClient.Builder remoteRestClientBuilder(
            @org.springframework.beans.factory.annotation.Value("${lightningpom.internal.token:}")
                    String internalToken) {
        RestClient.Builder builder = RestClient.builder();
        if (internalToken != null && !internalToken.isBlank()) {
            builder.requestInterceptor(
                    new com.lightningpom.platform.controlplane.security.InternalServiceTokenInterceptor(internalToken));
        }
        return builder;
    }

    /** The tenant's variables with their secrets opened, answered by system-config where they are stored. */
    @Bean
    @ConditionalOnMissingBean(TenantVariableResolver.class)
    TenantVariableResolver tenantVariableResolver(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.system-config.url:http://127.0.0.1:18087}") String baseUrl) {
        return new RemoteTenantVariableResolver(builder, baseUrl);
    }

    /** The shared-kernel envelope over the local keyring, matching identity and system-config. */
    @Bean
    @ConditionalOnMissingBean(TenantVariableCipher.class)
    TenantVariableCipher tenantVariableCipher(CredentialKeyring keyring) {
        return new CredentialEnvelopes.TenantVariable(keyring);
    }

    @Bean
    @ConditionalOnMissingBean(McpAssetClient.class)
    McpAssetClient mcpAssetClient(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.asset-operations.url:http://127.0.0.1:18083}") String baseUrl) {
        return new RemoteMcpAssetClient(builder, baseUrl);
    }

    @Bean
    @ConditionalOnMissingBean(McpMetricsClient.class)
    McpMetricsClient mcpMetricsClient(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.observability.url:http://127.0.0.1:18086}") String baseUrl) {
        return new RemoteMcpMetricsClient(builder, baseUrl);
    }

    // One client answers all three pipeline ports: the catalog reads, the run reads and the build writes.
    // It is exposed once rather than through three delegating beans - the instance itself implements all
    // three roles, so extra aliases would leave every injection point with two candidates.
    @Bean
    @ConditionalOnMissingBean({McpPipelineCatalogClient.class, McpPipelineRunClient.class, McpPipelineBuildClient.class
    })
    RemotePipelineClient remotePipelineClient(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.pipeline-build.url:http://127.0.0.1:18084}") String baseUrl) {
        return new RemotePipelineClient(builder, baseUrl);
    }
}

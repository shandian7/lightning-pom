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

import com.lightningpom.ai.controlplane.ai.AiCatalogService;
import com.lightningpom.ai.controlplane.ai.AiClient;
import com.lightningpom.ai.controlplane.ai.AiProperties;
import com.lightningpom.ai.controlplane.ai.AiService;
import com.lightningpom.ai.controlplane.ai.AiToolChatService;
import com.lightningpom.ai.controlplane.ai.AiToolLoop;
import com.lightningpom.ai.controlplane.kb.KbService;
import com.lightningpom.ai.controlplane.kb.OpenAiCompatibleKbEmbedder;
import com.lightningpom.ai.controlplane.mcp.McpServerService;
import com.lightningpom.ai.controlplane.mcp.McpToolGateway;
import com.lightningpom.ai.controlplane.mcp.McpToolSchemaPolicy;
import com.lightningpom.ai.controlplane.mcp.client.AddressPolicy;
import com.lightningpom.ai.controlplane.mcp.client.McpClientProperties;
import com.lightningpom.ai.controlplane.mcp.client.McpNetworkGuard;
import com.lightningpom.ai.core.ai.AiProviderKeyCipher;
import com.lightningpom.ai.core.kb.KbEmbedder;
import com.lightningpom.ai.core.kb.KbStore;
import com.lightningpom.ai.core.mcp.McpServerStore;
import com.lightningpom.ai.infra.jdbc.ai.JdbcAiCatalogStore;
import com.lightningpom.ai.infra.jdbc.kb.JdbcKbStore;
import com.lightningpom.ai.infra.jdbc.mcp.JdbcMcpClientStore;
import com.lightningpom.ai.infra.jdbc.mcp.JdbcMcpConfirmationStore;
import com.lightningpom.ai.infra.jdbc.mcp.JdbcMcpServerStore;
import com.lightningpom.core.ai.AiCatalogStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.mcp.McpClientStore;
import com.lightningpom.core.mcp.McpConfirmationStore;
import com.lightningpom.core.mcp.McpServerSecretCipher;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.variable.TenantVariableResolver;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({AiProperties.class, McpClientProperties.class})
public class AiKnowledgeConfiguration {

    @Bean
    McpClientStore mcpClientStore(JdbcTemplate jdbc) {
        return new JdbcMcpClientStore(jdbc);
    }

    @Bean
    McpServerStore mcpServerStore(JdbcTemplate jdbc, TransactionTemplate transactions) {
        return new JdbcMcpServerStore(jdbc, transactions);
    }

    @Bean
    KbStore kbStore(JdbcTemplate jdbc, TransactionTemplate transactions, DatabaseVendor vendor) {
        return new JdbcKbStore(jdbc, transactions, vendor);
    }

    @Bean
    AiCatalogStore aiCatalogStore(JdbcTemplate jdbc) {
        return new JdbcAiCatalogStore(jdbc);
    }

    @Bean
    McpConfirmationStore mcpConfirmationStore(JdbcTemplate jdbc) {
        return new JdbcMcpConfirmationStore(jdbc);
    }

    @Bean
    KbEmbedder kbEmbedder(AiProperties properties, TenantVariableResolver variables, AiService aiService) {
        HttpClient http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(properties.timeoutSeconds()))
                .build();
        return new OpenAiCompatibleKbEmbedder(
                properties, variables, http, Duration.ofSeconds(properties.timeoutSeconds()), aiService);
    }

    @Bean
    KbService kbService(KbStore store, KbEmbedder embedder, AuditRecorder audit, Clock clock) {
        return new KbService(store, embedder, audit, clock);
    }

    @Bean
    McpNetworkGuard mcpNetworkGuard(McpClientProperties properties) {
        return new McpNetworkGuard(AddressPolicy.from(properties));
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
    AiService aiService(
            AiProperties properties,
            TenantVariableResolver variables,
            AiClient client,
            AuditRecorder audit,
            Clock clock,
            AiCatalogStore catalog,
            AiProviderKeyCipher cipher) {
        return new AiService(properties, variables, client, audit, clock, catalog, cipher);
    }

    @Bean
    AiProviderKeyCipher aiProviderKeyCipher(com.lightningpom.core.variable.TenantVariableCipher tenantCipher) {
        return new AiProviderKeyCipher() {
            @Override
            public com.lightningpom.core.asset.SealedSecret seal(String apiKey) {
                return tenantCipher.seal(apiKey);
            }

            @Override
            public String open(com.lightningpom.core.asset.SealedSecret sealed) {
                return tenantCipher.open(sealed);
            }
        };
    }

    @Bean
    AiCatalogService aiCatalogService(
            AiCatalogStore catalog,
            AiProviderKeyCipher cipher,
            AiProperties properties,
            TenantVariableResolver variables,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Clock clock) {
        return new AiCatalogService(catalog, cipher, properties, variables, audit, unitOfWork, clock);
    }

    @Bean
    AiToolLoop aiToolLoop(AiClient client, McpToolGateway gateway, McpClientProperties properties) {
        return new AiToolLoop(
                client,
                gateway,
                properties.maxModelRounds(),
                properties.maxToolCallsTotal(),
                properties.maxToolCallsPerRound());
    }

    @Bean
    AiToolChatService aiToolChatService(AiService ai, McpToolGateway gateway, AiToolLoop loop) {
        return new AiToolChatService(ai, gateway, loop);
    }
}

package com.lightningpom.controlplane.ai;

import com.lightningpom.controlplane.mcp.McpToolGateway;
import com.lightningpom.controlplane.mcp.client.McpClientProperties;
import com.lightningpom.core.ai.AiCatalogStore;
import com.lightningpom.core.ai.AiProviderKeyCipher;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.variable.TenantVariableResolver;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the AI adapter from the existing ports; no new module and no new dependency. */
@Configuration(proxyBeanMethods = false)
public class AiConfiguration {

    @Bean
    AiClient aiClient(AiProperties properties) {
        HttpClient http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(properties.timeoutSeconds()))
                .build();
        return new OpenAiCompatibleAiClient(http, Duration.ofSeconds(properties.timeoutSeconds()));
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

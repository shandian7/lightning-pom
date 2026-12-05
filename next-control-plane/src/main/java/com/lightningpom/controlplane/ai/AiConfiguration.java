package com.lightningpom.controlplane.ai;

import com.lightningpom.core.audit.AuditRecorder;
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
            Clock clock) {
        return new AiService(properties, variables, client, audit, clock);
    }
}

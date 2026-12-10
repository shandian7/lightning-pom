package com.lightningpom.controlplane.kb;

import com.lightningpom.controlplane.ai.AiProperties;
import com.lightningpom.controlplane.ai.AiService;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.kb.KbEmbedder;
import com.lightningpom.core.kb.KbStore;
import com.lightningpom.core.variable.TenantVariableResolver;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the knowledge base from the dialect-specific store and the deployment's embedding adapter. */
@Configuration(proxyBeanMethods = false)
public class KbConfiguration {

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
    KbRagService kbRagService(KbService kbService) {
        return new KbRagService(kbService);
    }
}

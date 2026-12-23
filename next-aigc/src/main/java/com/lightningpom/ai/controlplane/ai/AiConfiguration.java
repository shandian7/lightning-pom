package com.lightningpom.ai.controlplane.ai;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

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
}

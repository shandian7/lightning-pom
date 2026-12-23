package com.lightningpom.ai.controlplane.kb;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class KbConfiguration {

    @Bean
    KbRagService kbRagService(KbService kbService) {
        return new KbRagService(kbService);
    }
}

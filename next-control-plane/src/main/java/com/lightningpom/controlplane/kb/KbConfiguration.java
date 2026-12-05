package com.lightningpom.controlplane.kb;

import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.kb.KbStore;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the knowledge base from the dialect-specific store the persistence module registers. */
@Configuration(proxyBeanMethods = false)
public class KbConfiguration {

    @Bean
    KbService kbService(KbStore store, AuditRecorder audit, Clock clock) {
        return new KbService(store, audit, clock);
    }
}

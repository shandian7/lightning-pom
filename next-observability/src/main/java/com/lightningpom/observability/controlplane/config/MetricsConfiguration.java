package com.lightningpom.observability.controlplane.config;

import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class MetricsConfiguration {

    /**
     * One recorder for the whole process. The audit gap gauge is deliberately built from the same
     * {@link AuditGapCounter} the dispatch use case ticks: a second instance would publish a number nobody ever
     * increments.
     */
    @Bean
    ControlPlaneMetrics controlPlaneMetrics(MeterRegistry registry, AuditGapCounter auditGaps) {
        return new ControlPlaneMetrics(registry, auditGaps);
    }
}

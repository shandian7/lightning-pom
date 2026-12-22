package com.lightningpom.asset.controlplane.config;

import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.usecase.ListAssetsUseCase;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class AssetConfiguration {

    @Bean
    ListAssetsUseCase listAssetsUseCase(AssetStore assets) {
        return new ListAssetsUseCase(assets);
    }

    /** The process-local counters this service publishes; a test context without a registry keeps them unrecorded. */
    @Bean
    ControlPlaneMetrics controlPlaneMetrics(ObjectProvider<MeterRegistry> registry, AuditGapCounter auditGaps) {
        MeterRegistry metrics = registry.getIfAvailable();
        return metrics == null ? ControlPlaneMetrics.unrecorded() : new ControlPlaneMetrics(metrics, auditGaps);
    }
}

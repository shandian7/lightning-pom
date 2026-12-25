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
package com.lightningpom.platform.controlplane.config;

import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The process-local counters, for every service that has not decided otherwise.
 *
 * <p>The numbers live beside the operations page rather than on it: that page is a read of the database,
 * so it can only report state that was written down. A service that publishes counters of its own - the
 * asset service, the observability service - keeps its own recorder, because the audit gap gauge it
 * publishes is built from the counter its own dispatch path ticks, and a second instance would publish a
 * number nobody ever increments.
 *
 * <p>A deployment without a metrics registry still needs the bean: the counters are handed to code that
 * records them unconditionally, and a context without a registry keeps them unrecorded rather than failing
 * to assemble.
 */
@Configuration(proxyBeanMethods = false)
public class MetricsConfiguration {

    /**
     * One recorder for the whole process, bound to the registry when the deployment has one.
     */
    @Bean
    @ConditionalOnMissingBean
    ControlPlaneMetrics controlPlaneMetrics(ObjectProvider<MeterRegistry> registry, AuditGapCounter auditGaps) {
        MeterRegistry metrics = registry.getIfAvailable();
        return metrics == null ? ControlPlaneMetrics.unrecorded() : new ControlPlaneMetrics(metrics, auditGaps);
    }
}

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

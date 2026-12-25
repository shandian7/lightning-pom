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

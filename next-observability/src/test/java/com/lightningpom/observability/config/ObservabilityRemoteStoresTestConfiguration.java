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
package com.lightningpom.observability.config;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.observation.MetricRetention;
import com.lightningpom.observability.client.AgentSessionHandler;
import com.lightningpom.observability.client.BuildConfig;
import com.lightningpom.observability.client.BuildConfigStore;
import com.lightningpom.observability.client.BuildReleaseStore;
import com.lightningpom.observability.client.SystemSettingsService;
import com.lightningpom.observability.core.alert.AlertSnapshot.AgentResource;
import java.time.Duration;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * Stands in for the service-to-service reads these suites cannot make.
 *
 * <p>The alerting suites boot this process alone; build configurations live in pipeline-build and reading them over
 * its door needs that service running. Answering an empty list keeps the subject of these tests - rules, channels,
 * deliveries - while the remote read itself is exercised through this process's client rather than a live hop nobody
 * starts here.
 */
@Configuration(proxyBeanMethods = false)
public class ObservabilityRemoteStoresTestConfiguration {

    @Bean
    @Primary
    BuildConfigStore testBuildConfigStore() {
        return new BuildConfigStore() {
            @Override
            public List<BuildConfig> list(TenantId tenant) {
                return List.of();
            }
        };
    }

    /** No agent holds a session in these suites, so no sample is ever expected. */
    @Bean
    @Primary
    AgentSessionHandler testAgentSessionHandler() {
        return (tenant, agentIds) -> List.<AgentResource>of();
    }

    @Bean
    @Primary
    BuildReleaseStore testBuildReleaseStore() {
        return (tenant, configId, limit) -> List.<BuildReleaseBatch>of();
    }

    /** A wide window, so a cleanup pass under test keeps what it would keep with nothing overriding the setting. */
    @Bean
    @Primary
    SystemSettingsService testSystemSettingsService() {
        return () -> new MetricRetention(Duration.ofDays(30), Duration.ofDays(365));
    }
}

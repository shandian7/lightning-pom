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
package com.lightningpom.pipeline.controlplane.config;

import com.lightningpom.core.pipeline.PipelineFeatures;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
public class PipelineConfiguration {

    @Bean
    PipelineFeatures pipelineFeatures(Environment environment) {
        return new PipelineFeatures(
                enabled(environment, "orchestration"),
                enabled(environment, "dag"),
                enabled(environment, "joins"),
                enabled(environment, "conditions"),
                enabled(environment, "matrix"),
                enabled(environment, "loops"),
                enabled(environment, "subpipelines"),
                enabled(environment, "chains"),
                enabled(environment, "cross-tenant"),
                enabled(environment, "cross-tenant.templates"),
                enabled(environment, "graph-editor"));
    }

    private static boolean enabled(Environment environment, String capability) {
        return Boolean.parseBoolean(
                environment.getProperty("lightningpom.pipeline." + capability + ".enabled", "false"));
    }
}

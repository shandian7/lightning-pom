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
package com.lightningpom.platform.controlplane.security;

import com.lightningpom.platform.controlplane.config.ErrorContractHandlers;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Gives every control-plane service one outbound signer and one inbound door from the same deployment
 * properties, instead of eight near-identical copies of the token wiring.
 */
@Configuration(proxyBeanMethods = false)
public class InternalServiceSecurityConfiguration {

    @Bean
    @ConditionalOnMissingBean
    InternalServiceAuth internalServiceAuth(Environment environment) {
        return InternalServiceAuth.fromEnvironment(environment);
    }

    @Bean
    @ConditionalOnMissingBean
    InternalServiceTokenFilter internalServiceTokenFilter(
            Environment environment,
            ObjectProvider<ErrorContractHandlers> errorContract,
            ObjectProvider<ControlPlaneMetrics> observation,
            ObjectProvider<Clock> clock) {
        return new InternalServiceTokenFilter(
                InternalDoorPolicy.fromEnvironment(environment),
                errorContract.getIfAvailable(ErrorContractHandlers::new),
                observation.getIfAvailable(ControlPlaneMetrics::unrecorded),
                clock.getIfAvailable(Clock::systemUTC));
    }
}

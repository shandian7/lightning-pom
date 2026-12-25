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
package com.lightningpom.gateway.config;

import com.lightningpom.gateway.session.GatewayReadOnlySessionRepository;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;

/**
 * Turns this process's shared session store into a read-only view of identity's rows.
 *
 * <p>Wrapped after initialization rather than replaced at definition so the store keeps every capability it has -
 * schema, serializer, index - and only its {@code save} is withdrawn. See
 * {@link GatewayReadOnlySessionRepository} for why an edge that answers from the shared session must not rewrite it.
 */
@Configuration(proxyBeanMethods = false)
public class GatewaySessionStoreConfiguration {

    @Bean
    static BeanPostProcessor readOnlySharedSessionRepository() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof JdbcIndexedSessionRepository repository) {
                    return new GatewayReadOnlySessionRepository(repository);
                }
                return bean;
            }
        };
    }
}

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
package com.lightningpom.identity.controlplane.config;

import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.usecase.ListPlatformTenantsUseCase;
import com.lightningpom.platform.controlplane.config.StartupPhases;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;

@Configuration(proxyBeanMethods = false)
public class IdentityConfiguration {

    @Bean
    ListPlatformTenantsUseCase listPlatformTenantsUseCase(TenantStore tenants, PlatformAdminStore admins) {
        return new ListPlatformTenantsUseCase(tenants, admins);
    }

    @Bean
    @Order(StartupPhases.SEED_PLATFORM_ADMIN)
    ApplicationRunner platformAdminBootstrapRunner(
            PlatformAdminStore admins, @Value("${lightningpom.platform-admin-user:}") String userId, Clock clock) {
        return new PlatformAdminBootstrapRunner(admins, userId, clock);
    }
}

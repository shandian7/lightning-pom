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
package com.lightningpom.audit.config;

import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.platform.controlplane.config.ErrorContractHandlers;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.platform.controlplane.security.InternalServiceTokenFilter;
import com.lightningpom.platform.controlplane.security.PermissionBindingFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.context.SecurityContextRepository;

/**
 * The audit-service's request chain: an authenticated session from the identity service carries the
 * {@code Principal}, and every request binds that caller's effective permissions before a controller runs.
 *
 * <p>The console never speaks to this process directly - the access gateway authenticates and forwards the
 * cookie - but the cookie still arrives with every forwarded call, and this chain is what reads it back. Without
 * it Spring Boot falls back to its own default chain and every route here answers 401, leaving
 * {@code @AuthenticationPrincipal} empty for the trail, health and verification controllers.
 *
 * <p>The read side is row-scoped by tenant just like every other service: the trail a caller can see is bounded
 * by the tenant they stand in, and the permission binding filter refuses a suspended tenant before any query
 * runs. The services' own door ({@code /internal/**}) is admitted without a browser token and without CSRF.
 */
@Configuration(proxyBeanMethods = false)
public class AuditServiceSecurityConfiguration {

    @Bean
    SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    SecurityFilterChain auditServiceApiFilterChain(
            HttpSecurity http,
            SecurityContextRepository contextRepository,
            ErrorContractHandlers errorContract,
            PermissionResolver permissions,
            TenantStore tenants,
            @Value("${lightningpom.internal.token:}") String internalToken,
            @Value("${lightningpom.internal.previous-token:}") String previousInternalToken,
            ControlPlaneMetrics observation)
            throws Exception {
        http.addFilterBefore(
                        new InternalServiceTokenFilter(
                                internalToken, previousInternalToken, errorContract, observation),
                        AuthorizationFilter.class)
                .securityContext(context -> context.securityContextRepository(contextRepository))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .authorizeHttpRequests(registry -> registry.requestMatchers(
                                HttpMethod.GET,
                                "/actuator/health",
                                "/actuator/health/liveness",
                                "/actuator/health/readiness")
                        .permitAll()
                        // Another service's door: the calling service's authority travels in headers, not a cookie.
                        .requestMatchers("/internal/**")
                        .permitAll()
                        .requestMatchers("/api/**")
                        .authenticated()
                        .anyRequest()
                        .permitAll())
                // The services' own door carries the calling service's authority and no browser token; it lives
                // inside the cluster network and is never published at the edge.
                .csrf(csrf -> csrf.ignoringRequestMatchers("/internal/**"))
                .exceptionHandling(exceptions ->
                        exceptions.authenticationEntryPoint(errorContract).accessDeniedHandler(errorContract))
                .addFilterAfter(new PermissionBindingFilter(permissions, tenants), SecurityContextHolderFilter.class);
        return http.build();
    }
}

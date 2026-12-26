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
package com.lightningpom.pipeline.config;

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
 * The pipeline service's request chain: an authenticated session from the identity service carries the
 * {@code Principal}, and every request binds that caller's effective permissions before a controller runs.
 *
 * <p>The console never speaks to this process directly - the access gateway authenticates and routes - but the
 * cookie still arrives with every forwarded call, and this chain is what reads it back. That matters twice: the
 * same answer whether the request came through the edge or from a peer service on the internal network, and a
 * session whose tenant was suspended is refused here rather than only at the door.
 *
 * <p>The machine doors stay anonymous on purpose: a machine that has never enrolled has no session, and its
 * one-time code is the credential. They are one segment wide and carry their own secret, exactly as the
 * operator-facing contract says.
 */
@Configuration(proxyBeanMethods = false)
public class PipelineSecurityConfiguration {

    @Bean
    SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    SecurityFilterChain pipelineApiFilterChain(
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
                        .requestMatchers(HttpMethod.POST, "/api/v1/agent/enrollment", "/api/v1/runner/enrollment")
                        .permitAll()
                        // A forge has no session; the hook proves itself with the secret its own row holds.
                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/v1/build-hooks/**",
                                "/api/v1/pipeline-hooks/**",
                                "/api/v1/script-triggers/run",
                                "/api/v1/build-triggers/run")
                        .permitAll()
                        .requestMatchers("/api/**")
                        .authenticated()
                        .anyRequest()
                        .permitAll())
                .csrf(csrf -> csrf.ignoringRequestMatchers(
                                "/internal/**", "/api/v1/agent/enrollment", "/api/v1/runner/enrollment")
                        // The forges and triggers are one secret wide each; the pattern has to match the whole
                        // path, which is why the hook prefix is a matcher rather than a prefix string.
                        .ignoringRequestMatchers(request -> {
                            var uri = request.getRequestURI();
                            return "POST".equals(request.getMethod())
                                    && (uri.startsWith("/api/v1/build-hooks/")
                                            || uri.startsWith("/api/v1/pipeline-hooks/")
                                            || "/api/v1/script-triggers/run".equals(uri)
                                            || "/api/v1/build-triggers/run".equals(uri));
                        }))
                .exceptionHandling(exceptions ->
                        exceptions.authenticationEntryPoint(errorContract).accessDeniedHandler(errorContract))
                .addFilterAfter(new PermissionBindingFilter(permissions, tenants), SecurityContextHolderFilter.class);
        return http.build();
    }
}

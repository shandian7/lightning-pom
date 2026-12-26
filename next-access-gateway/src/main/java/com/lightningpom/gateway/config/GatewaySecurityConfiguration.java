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

import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.gateway.routing.GatewayProxyFilter;
import com.lightningpom.platform.controlplane.config.ErrorContractHandlers;
import com.lightningpom.platform.controlplane.config.SpaShellConfiguration;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.platform.controlplane.security.InternalServiceTokenFilter;
import com.lightningpom.platform.controlplane.security.MetricsScrapeTokenFilter;
import com.lightningpom.platform.controlplane.security.OperatorSessionFilter;
import com.lightningpom.platform.controlplane.security.PermissionBindingFilter;
import com.lightningpom.session.SessionPaths;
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
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * The access gateway's request chain.
 *
 * <p>This service is the console's host and the machines' door, so two kinds of caller arrive here: a
 * browser with an operator session, and a machine with no session at all. The browser is the console's;
 * the machine authenticates with its enrolled key inside the protocol, one frame after the handshake,
 * which is why the agent session route sits outside the authentication this chain enforces.
 *
 * <p>The chain does not authenticate a password - signing in is the identity service's route. It reads
 * the session the operator already holds, refuses anonymous callers, requires the usual CSRF token on
 * writes, and turns the caller's stored session into the permission context the row-scoped authorizer
 * reads.
 */
@Configuration(proxyBeanMethods = false)
public class GatewaySecurityConfiguration {

    @Bean
    SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    SecurityFilterChain gatewayFilterChain(
            HttpSecurity http,
            SecurityContextRepository contextRepository,
            ErrorContractHandlers errorContract,
            PermissionResolver permissions,
            TenantStore tenants,
            OperatorSessionFilter operatorSessions,
            GatewayProxyFilter proxy,
            @Value("${lightningpom.metrics.token:}") String metricsToken,
            @Value("${lightningpom.internal.token:}") String internalToken,
            @Value("${lightningpom.internal.previous-token:}") String previousInternalToken,
            ControlPlaneMetrics observation)
            throws Exception {
        RequestMatcher agentSession = PathPatternRequestMatcher.pathPattern(SessionPaths.AGENT_SESSION);
        RequestMatcher agentEnrollment =
                PathPatternRequestMatcher.pathPattern(HttpMethod.POST, SessionPaths.AGENT_ENROLLMENT);
        RequestMatcher runnerEnrollment =
                PathPatternRequestMatcher.pathPattern(HttpMethod.POST, SessionPaths.RUNNER_ENROLLMENT);

        http.addFilterBefore(
                        new InternalServiceTokenFilter(
                                internalToken, previousInternalToken, errorContract, observation),
                        AuthorizationFilter.class)
                .addFilterBefore(new MetricsScrapeTokenFilter(metricsToken), AuthorizationFilter.class)
                // Before AuthorizationFilter on purpose, as in identity: a revoked session may still carry a CSRF
                // token and a login form, and refusing at the entry point would make signing in again impossible
                // from the same browser. Clearing the context keeps the public routes reachable.
                .addFilterBefore(operatorSessions, AuthorizationFilter.class)
                // After authorization: the edge has already decided who the caller is and whether the route is
                // reachable, so a forwarded call carries an authenticated principal (or a public route).
                .addFilterAfter(proxy, AuthorizationFilter.class)
                .securityContext(context -> context.securityContextRepository(contextRepository))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .authorizeHttpRequests(registry -> registry
                        // The process's own read side. The probe has to answer a monitor that has no
                        // session, so the health read is the one anonymous management route; everything
                        // else under /actuator/ needs a signed-in operator.
                        .requestMatchers(
                                HttpMethod.GET,
                                "/actuator/health",
                                "/actuator/health/liveness",
                                "/actuator/health/readiness")
                        .permitAll()
                        .requestMatchers("/actuator", "/actuator/**")
                        .authenticated()
                        // The interface shell and its bundle: a user has to be able to load the page that
                        // asks them to sign in. The rule is "GET, and not under /api/", which is what keeps
                        // every API answer behind the authentication that already governs it.
                        .requestMatchers(SpaShellConfiguration.SHELL_MATCHER)
                        .permitAll()
                        // A machine has no operator session to present: it proves itself with its enrolled
                        // key inside the protocol, one frame after the handshake.
                        .requestMatchers(agentSession)
                        .permitAll()
                        // The routes another service calls. They are inside the cluster's own network and
                        // carry the calling service's own authority; the operator door is not this one.
                        .requestMatchers("/internal/**")
                        .permitAll()
                        // The sign-in surface, forwarded to identity. A browser cannot have a session yet, so
                        // these have to pass the edge anonymously; identity applies its own rules behind them.
                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/v1/csrf",
                                "/api/v1/login/tenants",
                                "/api/v1/oidc/status",
                                "/api/v1/oidc/authorize",
                                "/api/v1/oidc/callback")
                        .permitAll()
                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/v1/login",
                                "/api/v1/logout",
                                "/api/v1/invitations/accept",
                                "/api/v1/me/oidc-bind",
                                "/api/v1/mcp")
                        .permitAll()
                        // A forge, a script trigger and a build trigger have no session; the hook proves itself
                        // with the secret its own row holds, and the trigger with its bearer token.
                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/v1/build-hooks/*",
                                "/api/v1/pipeline-hooks/*",
                                "/api/v1/script-triggers/run",
                                "/api/v1/build-triggers/run")
                        .permitAll()
                        // A machine that has never enrolled has nothing to forge: its one-time code is the
                        // credential, and the route lives in the pipeline service now.
                        .requestMatchers(agentEnrollment, runnerEnrollment)
                        .permitAll()
                        .anyRequest()
                        .authenticated())
                .exceptionHandling(exceptions ->
                        exceptions.authenticationEntryPoint(errorContract).accessDeniedHandler(errorContract))
                .addFilterAfter(new PermissionBindingFilter(permissions, tenants), SecurityContextHolderFilter.class)
                // The machine's handshake carries no token: a machine that has never enrolled has nothing
                // to forge, and its one-time code is the credential.
                // The services' own door carries the calling service's authority and no browser token; these routes
                // are inside the cluster network and never published at the edge.
                .csrf(csrf -> csrf.ignoringRequestMatchers(
                        PathPatternRequestMatcher.pathPattern("/internal/**"),
                        agentSession,
                        agentEnrollment,
                        runnerEnrollment,
                        request -> {
                            var uri = request.getRequestURI();
                            return "POST".equals(request.getMethod())
                                    && (uri.startsWith("/api/v1/build-hooks/")
                                            || uri.startsWith("/api/v1/pipeline-hooks/")
                                            || "/api/v1/script-triggers/run".equals(uri)
                                            || "/api/v1/build-triggers/run".equals(uri)
                                            || "/api/v1/mcp".equals(uri));
                        }));
        return http.build();
    }
}

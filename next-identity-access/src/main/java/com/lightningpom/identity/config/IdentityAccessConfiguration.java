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
package com.lightningpom.identity.config;

import com.lightningpom.core.credential.CredentialRotationStore;
import com.lightningpom.core.identity.AccountInvitationStore;
import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.core.identity.SessionAccountStateStore;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.invite.CrossTenantInviteStore;
import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.core.port.OidcIdentityStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.RbacBootstrapStore;
import com.lightningpom.core.security.ResourceDirectory;
import com.lightningpom.core.security.RoleStore;
import com.lightningpom.core.security.RoleWriteStore;
import com.lightningpom.identity.controlplane.security.OperatorSessionLogoutHandler;
import com.lightningpom.identity.controlplane.security.PermissionContextFilter;
import com.lightningpom.identity.infra.jdbc.credential.JdbcCredentialRotationStore;
import com.lightningpom.identity.infra.jdbc.identity.JdbcAccountInvitationStore;
import com.lightningpom.identity.infra.jdbc.identity.JdbcMfaStore;
import com.lightningpom.identity.infra.jdbc.identity.JdbcOidcIdentityStore;
import com.lightningpom.identity.infra.jdbc.identity.JdbcOperatorSessionRegistry;
import com.lightningpom.identity.infra.jdbc.identity.JdbcSessionAccountStateStore;
import com.lightningpom.identity.infra.jdbc.identity.rbac.JdbcRbacBootstrapStore;
import com.lightningpom.identity.infra.jdbc.identity.rbac.JdbcResourceDirectory;
import com.lightningpom.identity.infra.jdbc.identity.rbac.JdbcRoleStore;
import com.lightningpom.identity.infra.jdbc.identity.rbac.JdbcRoleWriteStore;
import com.lightningpom.identity.infra.jdbc.invite.JdbcCrossTenantInviteStore;
import com.lightningpom.identity.infra.standalone.throttle.InMemoryLoginThrottle;
import com.lightningpom.platform.controlplane.config.ErrorContractHandlers;
import com.lightningpom.platform.controlplane.config.SpaShellConfiguration;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.platform.controlplane.security.AccountSecurityPolicy;
import com.lightningpom.platform.controlplane.security.InternalServiceTokenFilter;
import com.lightningpom.platform.controlplane.security.MetricsScrapeTokenFilter;
import com.lightningpom.platform.controlplane.security.MfaEnrollmentGuard;
import com.lightningpom.platform.controlplane.security.OidcMfaGuard;
import com.lightningpom.platform.controlplane.security.OperatorSessionFilter;
import com.lightningpom.platform.controlplane.security.PasswordRotationGuard;
import com.lightningpom.platform.controlplane.security.RequestIdFilter;
import com.lightningpom.platform.infra.jdbc.rbac.JdbcPlatformAdminStore;
import com.lightningpom.session.SessionPaths;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
public class IdentityAccessConfiguration {

    @Bean
    CrossTenantInviteStore crossTenantInviteStore(JdbcTemplate jdbc) {
        return new JdbcCrossTenantInviteStore(jdbc);
    }

    /**
     * The second-factor registrations. Global like {@code app_user}: the factor belongs to the person, and login
     * reads it before a tenant is chosen.
     */
    @Bean
    MfaStore mfaStore(JdbcTemplate jdbc) {
        return new JdbcMfaStore(jdbc);
    }

    /**
     * The external identities bound to local accounts. Global for the same reason as {@code app_user}: an OIDC
     * sign-in resolves a person before a tenant is chosen, and the binding is a fact about the person rather than
     * about where they happen to work.
     */
    @Bean
    OidcIdentityStore oidcIdentityStore(JdbcTemplate jdbc) {
        return new JdbcOidcIdentityStore(jdbc);
    }

    /**
     * The session registry is shared in both deliveries: standalone has one instance and one SQLite file, and
     * a cluster needs the rows visible to every instance for an eviction to reach the one holding the session.
     * The cluster delivery shares the session itself too - {@code application-cluster.yml} selects Spring
     * Session JDBC, backed by migration V45 - so the row and the session it describes are both readable from
     * every instance, and a load balancer no longer needs affinity.
     */
    @Bean
    SessionRegistry sessionRegistry(JdbcTemplate jdbc) {
        return new JdbcOperatorSessionRegistry(jdbc);
    }

    /**
     * The request-level gates' single read: the live session row joined with the account's rotation flag and its
     * second-factor registration. It is a port of its own rather than a method on the registry or the user store
     * because it answers three questions together and its readers are the one filter and the two guards behind
     * it - see {@code OperatorSessionFilter} for why one statement replaced the three reads.
     */
    @Bean
    SessionAccountStateStore sessionAccountStateStore(JdbcTemplate jdbc) {
        return new JdbcSessionAccountStateStore(jdbc);
    }

    /**
     * Pending invitations. Shared in both deliveries for the same reason as every other store: they are rows
     * about this deployment's own state, and the accepting request is anonymous, so there is no per-instance
     * copy that could disagree with another instance's.
     */
    @Bean
    AccountInvitationStore accountInvitationStore(JdbcTemplate jdbc) {
        return new JdbcAccountInvitationStore(jdbc);
    }

    @Bean
    ResourceDirectory resourceDirectory(JdbcTemplate jdbc) {
        return new JdbcResourceDirectory(jdbc);
    }

    @Bean
    RoleStore roleStore(JdbcTemplate jdbc) {
        return new JdbcRoleStore(jdbc);
    }

    @Bean
    PlatformAdminStore platformAdminStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        return new JdbcPlatformAdminStore(jdbc, transactionManager);
    }

    @Bean
    RoleWriteStore roleWriteStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        return new JdbcRoleWriteStore(jdbc, transactionManager);
    }

    @Bean
    RbacBootstrapStore rbacBootstrapStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        return new JdbcRbacBootstrapStore(jdbc, transactionManager);
    }

    @Bean
    CredentialRotationStore credentialRotationStore(JdbcTemplate jdbc) {
        return new JdbcCredentialRotationStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean(LoginThrottle.class)
    LoginThrottle inMemoryLoginThrottle() {
        return new InMemoryLoginThrottle();
    }

    /**
     * CSRF stays on Spring Security's default (session token via {@code X-CSRF-TOKEN} or {@code _csrf});
     * {@code GET /api/v1/csrf} materializes it. The cookie-based SPA recipe was rejected:
     * {@code CookieCsrfTokenRepository.withHttpOnlyFalse()} still produced a session token and no
     * {@code Set-Cookie}; revisit when the UI decides whether it is same-origin or served from another host.
     */
    @Bean
    SecurityFilterChain operatorApiFilterChain(
            HttpSecurity http,
            SecurityContextRepository contextRepository,
            ErrorContractHandlers errorContract,
            SessionRegistry sessions,
            SessionAccountStateStore accountStates,
            PermissionResolver permissions,
            TenantStore tenants,
            @Value("${lightningpom.metrics.token:}") String metricsToken,
            Clock clock,
            @Value("${lightningpom.internal.token:}") String internalToken,
            @Value("${lightningpom.internal.previous-token:}") String previousInternalToken,
            ControlPlaneMetrics observation)
            throws Exception {
        RequestMatcher agentSession = PathPatternRequestMatcher.pathPattern(SessionPaths.AGENT_SESSION);
        // A never-enrolled machine has no session for a CSRF token and nothing to forge: its code is spent once.
        RequestMatcher agentEnrollment =
                PathPatternRequestMatcher.pathPattern(HttpMethod.POST, SessionPaths.AGENT_ENROLLMENT);
        // The runner's door is the same shape: nothing to forge, its one-time code spent exactly once.
        RequestMatcher runnerEnrollment =
                PathPatternRequestMatcher.pathPattern(HttpMethod.POST, SessionPaths.RUNNER_ENROLLMENT);

        // Before AuthorizationFilter so login/logout/CSRF still work after session eviction; constructed here
        // rather than as a bean so the servlet container does not register it twice. The entry point turns
        // the protected request into the project's 401 body.
        // It takes the account-state store because one statement now answers the liveness check and the two
        // account gates behind it; the guards read that attached answer instead of issuing their own reads.
        OperatorSessionFilter sessionFilter = new OperatorSessionFilter(sessions, accountStates, clock);
        OperatorSessionLogoutHandler logoutHandler = new OperatorSessionLogoutHandler(sessions);
        PermissionContextFilter permissionContextFilter = new PermissionContextFilter(permissions, tenants);

        http.addFilterBefore(
                        new InternalServiceTokenFilter(
                                internalToken, previousInternalToken, errorContract, observation),
                        AuthorizationFilter.class)
                .addFilterBefore(new RequestIdFilter(), SecurityContextHolderFilter.class)
                .addFilterBefore(new MetricsScrapeTokenFilter(metricsToken), AuthorizationFilter.class)
                .addFilterBefore(sessionFilter, AuthorizationFilter.class)
                .addFilterAfter(permissionContextFilter, OperatorSessionFilter.class)
                .securityContext(context -> context.securityContextRepository(contextRepository))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .authorizeHttpRequests(registry -> registry
                        // The probe answers a monitor with no session; everything else under /actuator/
                        // needs an operator (exposure is narrowed to health/metrics in application.yml).
                        // These rules must stay before SHELL_MATCHER, which permits every GET outside /api/.
                        .requestMatchers(
                                HttpMethod.GET,
                                "/actuator/health",
                                "/actuator/health/liveness",
                                "/actuator/health/readiness")
                        .permitAll()
                        .requestMatchers("/actuator", "/actuator/**")
                        .authenticated()
                        // The shell and its bundle load before sign-in; SHELL_MATCHER is "GET, not /api/",
                        // so it never opens an API route.
                        .requestMatchers(SpaShellConfiguration.SHELL_MATCHER)
                        .permitAll()
                        .requestMatchers(agentSession)
                        .permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/csrf")
                        .permitAll()
                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/v1/login/tenants",
                                "/api/v1/oidc/status",
                                "/api/v1/oidc/authorize",
                                "/api/v1/oidc/callback")
                        .permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/login", "/api/v1/logout")
                        .permitAll()
                        .requestMatchers(agentEnrollment)
                        .permitAll()
                        .requestMatchers(runnerEnrollment)
                        .permitAll()
                        // Accepting an invitation is the second door for somebody who is not anybody yet: the
                        // body carries only the minted secret and the password they are choosing, exactly like
                        // the login body carries credentials and nothing else. CSRF still applies; a client
                        // gets its token from /api/v1/csrf the same way the sign-in card does.
                        .requestMatchers(HttpMethod.POST, "/api/v1/invitations/accept")
                        .permitAll()
                        // A forge has no session: the hook proves itself with the secret its own row holds, and
                        // the route is one segment wide so the configuration id is the only thing it can name.
                        .requestMatchers(HttpMethod.POST, "/api/v1/build-hooks/*")
                        .permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/pipeline-hooks/*")
                        .permitAll()
                        // A script trigger has no session either: the bearer token is the credential,
                        // and the row it resolves to decides the script, the machine and the parameters. The
                        // path is fixed rather than a variable because there is nothing else to name.
                        .requestMatchers(HttpMethod.POST, "/api/v1/script-triggers/run")
                        .permitAll()
                        // A build trigger has no session either (P2#17): a CI job carries the bearer token,
                        // and the row it resolves to names exactly one configuration.
                        .requestMatchers(HttpMethod.POST, "/api/v1/build-triggers/run")
                        .permitAll()
                        // The services' own door: another service asks here with its own authority and no browser
                        // session. These routes are inside the cluster network and are never published at the
                        // edge - the same assumption the platform's other services already make.
                        .requestMatchers("/internal/**")
                        .permitAll()
                        .anyRequest()
                        .authenticated())
                // The services' own door: a service-to-service call carries the calling service's authority and no
                // browser token, so CSRF does not apply. These routes are inside the cluster network and are never
                // published at the edge - the same assumption every other internal caller already makes.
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
                        }))
                // A 302 to a login page belongs to a server-rendered UI. This console is a same-origin SPA:
                // it already knows it signed out, and a redirect would be a second answer with a body that
                // is not JSON. 204 says the session is gone and nothing else needs to be fetched.
                .logout(logout -> logout.logoutUrl("/api/v1/logout")
                        .invalidateHttpSession(true)
                        // Runs before the default handler invalidates the session, which is what lets it read
                        // the registry token out of the session one last time.
                        .addLogoutHandler(logoutHandler)
                        .logoutSuccessHandler((request, response, authentication) ->
                                response.setStatus(HttpStatus.NO_CONTENT.value())))
                .exceptionHandling(handling -> handling
                        // Both answers the chain gives on its own now go through ErrorContractHandlers
                        // instead of the status-only default: docs/API.md promises one error shape, and
                        // 401 / 403 were the two places that did not keep it (measured by starting the
                        // packaged control plane). Dropping HttpStatusEntryPoint is deliberate - a bare
                        // status leaves a client with nothing to render on the first request its own
                        // screen makes.
                        .authenticationEntryPoint(errorContract)
                        .accessDeniedHandler(errorContract));

        return http.build();
    }

    /**
     * Registered as an interceptor rather than as another rule in the security chain, because the question it
     * answers is about the signed-in account's state, not about the request: the chain has already decided who
     * may reach a route, and this decides whether that person may do it <em>yet</em>.
     */
    @Bean
    WebMvcConfigurer passwordRotationGuard(AccountSecurityPolicy accounts) {
        PasswordRotationGuard guard = new PasswordRotationGuard(accounts);
        MfaEnrollmentGuard mfaGuard = new MfaEnrollmentGuard(accounts);
        OidcMfaGuard oidcMfaGuard = new OidcMfaGuard();
        return new WebMvcConfigurer() {
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(guard).order(10);
                registry.addInterceptor(mfaGuard).order(20);
                // After the other two on purpose: an account that owes a password change sees that screen first,
                // and the OIDC session's unfinished second factor comes after the account can act at all.
                registry.addInterceptor(oidcMfaGuard).order(30);
            }
        };
    }
}

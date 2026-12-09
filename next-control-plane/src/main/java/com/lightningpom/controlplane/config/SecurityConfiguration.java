package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.mcp.McpClientService;
import com.lightningpom.controlplane.mcp.McpTokenFilter;
import com.lightningpom.controlplane.security.MetricsScrapeTokenFilter;
import com.lightningpom.controlplane.security.OperatorAuthenticationProvider;
import com.lightningpom.controlplane.security.OperatorSessionEstablisher;
import com.lightningpom.controlplane.security.OperatorSessionFilter;
import com.lightningpom.controlplane.security.OperatorSessionLogoutHandler;
import com.lightningpom.controlplane.security.PermissionContextFilter;
import com.lightningpom.controlplane.security.RequestIdFilter;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.identity.LocalAuthentication;
import com.lightningpom.core.identity.SessionAccountStateStore;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.usecase.RecordOperatorLoginUseCase;
import com.lightningpom.core.usecase.VerifyMfaLoginUseCase;
import com.lightningpom.infra.jdbc.DatabaseVendor;
import com.lightningpom.infra.jdbc.throttle.JdbcLoginThrottle;
import com.lightningpom.session.SessionPaths;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The operator half of the control plane: cookie sessions, CSRF and logout come from Spring Security,
 * password verification comes from {@link LocalAuthentication}.
 *
 * <p>The agent session endpoint is deliberately outside this chain's protection. An agent has no
 * operator session to present; it authenticates with its enrolled Ed25519 key inside the protocol, one
 * frame after the handshake. Leaving it authenticated would make the websocket unreachable and hide the
 * reason behind a 401.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfiguration {

    /**
     * Shared counters for the clustered delivery. The standalone default is an in-memory implementation
     * registered by {@code next-infra-standalone}, a module the cluster build does not ship, so a
     * per-instance throttle that an attacker can outrun by aiming at the next instance cannot be wired
     * here even by accident. Both adapters run the same conformance suite.
     */
    @Bean
    @Profile("cluster")
    LoginThrottle jdbcLoginThrottle(JdbcTemplate jdbc, TransactionTemplate transactions, DatabaseVendor vendor) {
        return new JdbcLoginThrottle(jdbc, transactions, vendor);
    }

    @Bean
    AuthenticationProvider operatorAuthenticationProvider(
            LocalAuthentication local, LoginThrottle throttle, VerifyMfaLoginUseCase mfa, Clock clock) {
        return new OperatorAuthenticationProvider(local, throttle, mfa, clock);
    }

    @Bean
    AuthenticationManager authenticationManager(AuthenticationProvider provider) {
        return new ProviderManager(provider);
    }

    @Bean
    SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    /**
     * The one place password login and the OIDC callback turn a proved identity into a live session. Both routes
     * used to be the only thing that knew these five steps, and two copies of "signed in" is how one of them
     * eventually forgets the registry or the audit row.
     */
    @Bean
    OperatorSessionEstablisher operatorSessionEstablisher(
            SecurityContextRepository contextRepository, RecordOperatorLoginUseCase recordLogin, Clock clock) {
        return new OperatorSessionEstablisher(contextRepository, recordLogin, clock);
    }

    /**
     * CSRF stays on Spring Security's default (the token lives in the session, presented as the
     * {@code X-CSRF-TOKEN} header or {@code _csrf} parameter), and {@code GET /api/v1/csrf} is what
     * materializes it for a client. The cookie-based SPA recipe was tried here and rejected: with
     * {@code CookieCsrfTokenRepository.withHttpOnlyFalse()} the chain still produced a session token and
     * no {@code Set-Cookie}, so shipping it would have meant a configuration I could not explain.
     * Revisit when the UI decides whether it is same-origin or served from another host.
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
            McpClientService mcpClients,
            CredentialKeyring keyring,
            @Value("${lightningpom.metrics.token:}") String metricsToken,
            Clock clock)
            throws Exception {
        RequestMatcher agentSession = PathPatternRequestMatcher.pathPattern(SessionPaths.AGENT_SESSION);
        // A machine that has never enrolled has no session to carry a CSRF token in, and nothing to forge:
        // its one-time code is the credential, and it can be spent exactly once.
        RequestMatcher agentEnrollment =
                PathPatternRequestMatcher.pathPattern(HttpMethod.POST, SessionPaths.AGENT_ENROLLMENT);

        // The runner's door is the same shape as the agent's: a machine that has never enrolled has nothing
        // to forge, and its one-time code is spent exactly once (roadmap M7-2).
        RequestMatcher runnerEnrollment =
                PathPatternRequestMatcher.pathPattern(HttpMethod.POST, SessionPaths.RUNNER_ENROLLMENT);

        // Before AuthorizationFilter on purpose: the login, logout and CSRF endpoints have already been served
        // by the earlier filters, so a browser whose session was evicted can still sign in again. The filter
        // clears the context and continues; the existing entry point turns the protected request into the
        // project's 401 body. Constructed here rather than declared as a bean: a Filter bean would also be
        // registered in the servlet container's own chain, and OncePerRequestFilter would then skip this one.
        // It takes the account-state store because one statement now answers the liveness check and the two
        // account gates behind it; the guards read that attached answer instead of issuing their own reads.
        OperatorSessionFilter sessionFilter = new OperatorSessionFilter(sessions, accountStates, clock);
        OperatorSessionLogoutHandler logoutHandler = new OperatorSessionLogoutHandler(sessions);
        PermissionContextFilter permissionContextFilter = new PermissionContextFilter(permissions, tenants);

        http.addFilterBefore(new RequestIdFilter(), SecurityContextHolderFilter.class)
                .addFilterBefore(new MetricsScrapeTokenFilter(metricsToken), AuthorizationFilter.class)
                .addFilterBefore(sessionFilter, AuthorizationFilter.class)
                .addFilterBefore(new McpTokenFilter(mcpClients, keyring, clock, permissions), AuthorizationFilter.class)
                .addFilterAfter(permissionContextFilter, OperatorSessionFilter.class)
                .securityContext(context -> context.securityContextRepository(contextRepository))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .authorizeHttpRequests(registry -> registry
                        // The process's own read side. The probe has to answer a monitor that has no session,
                        // so the health read is the one anonymous management route; everything else under
                        // /actuator/ needs a signed-in operator (the exposure itself is narrowed to health
                        // and metrics in application.yml, so this is a second lock rather than the only one).
                        // These two rules must stay before SHELL_MATCHER: that matcher permits every GET
                        // outside /api/, which would otherwise open the whole actuator surface.
                        .requestMatchers(HttpMethod.GET, "/actuator/health")
                        .permitAll()
                        .requestMatchers("/actuator", "/actuator/**")
                        .authenticated()
                        // The interface shell and its bundle: a user has to be able to load the page that
                        // asks them to sign in. The rule is "GET, and not under /api/", which is what keeps
                        // every API answer behind the authentication that already governs it - the shell
                        // never opens a route, it only serves the frontend's own paths.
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
                        // A script trigger has no session either (M15-4): the bearer token is the credential,
                        // and the row it resolves to decides the script, the machine and the parameters. The
                        // path is fixed rather than a variable because there is nothing else to name.
                        .requestMatchers(HttpMethod.POST, "/api/v1/script-triggers/run")
                        .permitAll()
                        // A build trigger has no session either (P2#17): a CI job carries the bearer token,
                        // and the row it resolves to names exactly one configuration.
                        .requestMatchers(HttpMethod.POST, "/api/v1/build-triggers/run")
                        .permitAll()
                        .anyRequest()
                        .authenticated())
                .csrf(csrf -> csrf.ignoringRequestMatchers(agentSession, agentEnrollment, runnerEnrollment, request -> {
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
}

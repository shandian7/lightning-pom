package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.oidc.OidcProviderClient;
import com.lightningpom.controlplane.oidc.OidcSettings;
import com.lightningpom.controlplane.oidc.OidcTokenVerifier;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.ResolveOidcLoginUseCase;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.OidcIdentityStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.usecase.BindOidcIdentityUseCase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The OIDC client's wiring: one settings record, the network client, the verifier, and the resolution use case.
 *
 * <p>Nothing here fetches anything at startup. Discovery is read on the first sign-in, which keeps a deployment
 * whose issuer is temporarily down booting normally; the route that needs the provider answers 503 rather than the
 * whole application refusing to start.
 *
 * <p>A half-configured deployment is logged and treated as disabled. The alternative - inferring the callback from
 * the request's Host header, or inventing a client id - is how a redirect URI ends up at an address the provider
 * was never told about, which fails in a way that looks like the issuer's fault.
 */
@Configuration(proxyBeanMethods = false)
public class OidcConfiguration {

    private static final Logger log = LoggerFactory.getLogger(OidcConfiguration.class);

    @Bean
    OidcSettings oidcSettings(
            @Value("${lightningpom.oidc.issuer:}") String issuer,
            @Value("${lightningpom.oidc.client-id:}") String clientId,
            @Value("${lightningpom.oidc.client-secret:}") String clientSecret,
            @Value("${lightningpom.oidc.redirect-uri:}") String redirectUri,
            @Value("${lightningpom.oidc.display-name:SSO}") String displayName,
            @Value("${lightningpom.oidc.scopes:openid profile email}") String scopes) {
        OidcSettings settings = new OidcSettings(issuer, clientId, clientSecret, redirectUri, displayName, scopes);
        if (settings.halfConfigured()) {
            log.error(
                    "OIDC stays disabled: issuer, client-id and redirect-uri must all be set ({}). "
                            + "Password sign-in is unaffected.",
                    settings.describe());
        } else if (settings.enabled()) {
            log.info("OIDC sign-in is enabled for issuer '{}' ({})", settings.issuer(), settings.describe());
        }
        return settings;
    }

    @Bean
    OidcProviderClient oidcProviderClient(OidcSettings settings) {
        return new OidcProviderClient(settings);
    }

    @Bean
    OidcTokenVerifier oidcTokenVerifier(OidcSettings settings, OidcProviderClient provider) {
        return new OidcTokenVerifier(settings, provider);
    }

    @Bean
    ResolveOidcLoginUseCase resolveOidcLoginUseCase(
            UserStore users,
            TenantStore tenants,
            OidcIdentityStore identities,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new ResolveOidcLoginUseCase(users, tenants, identities, audit, unitOfWork);
    }

    /**
     * The explicit binding door. It shares the identity store and the chain with the sign-in path so a binding
     * written by either route is the same row and the same verb; the session registry is here because removing a
     * contested binding has to end what that binding already opened.
     */
    @Bean
    BindOidcIdentityUseCase bindOidcIdentityUseCase(
            UserStore users,
            OidcIdentityStore identities,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions) {
        return new BindOidcIdentityUseCase(users, identities, audit, unitOfWork, sessions);
    }
}

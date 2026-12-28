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

import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.core.port.OidcIdentityStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.MfaSecretCipher;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.identity.controlplane.config.MfaConfiguration;
import com.lightningpom.identity.controlplane.config.OidcConfiguration;
import com.lightningpom.identity.controlplane.oidc.OidcProviderClient;
import com.lightningpom.identity.controlplane.oidc.OidcSettings;
import com.lightningpom.identity.controlplane.oidc.OidcTokenVerifier;
import com.lightningpom.identity.controlplane.security.AesGcmMfaSecretCipher;
import com.lightningpom.identity.controlplane.security.Argon2PasswordHasher;
import com.lightningpom.identity.controlplane.security.MfaCodeAttemptGuard;
import com.lightningpom.identity.controlplane.security.OperatorAuthenticationProvider;
import com.lightningpom.identity.controlplane.security.OperatorSessionEstablisher;
import com.lightningpom.identity.core.identity.LocalAuthentication;
import com.lightningpom.identity.core.identity.ResolveOidcLoginUseCase;
import com.lightningpom.identity.core.usecase.BindOidcIdentityUseCase;
import com.lightningpom.identity.core.usecase.DisableMfaUseCase;
import com.lightningpom.identity.core.usecase.MfaStatusUseCase;
import com.lightningpom.identity.core.usecase.RecordOperatorLoginUseCase;
import com.lightningpom.identity.core.usecase.ResetMemberMfaUseCase;
import com.lightningpom.identity.core.usecase.VerifyMfaLoginUseCase;
import com.lightningpom.platform.controlplane.security.AccountSecurityPolicy;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.web.context.SecurityContextRepository;

@Configuration(proxyBeanMethods = false)
public class IdentityAuthenticationConfiguration {

    private static final Logger oidcLog = LoggerFactory.getLogger(OidcConfiguration.class);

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
            oidcLog.error(
                    "OIDC stays disabled: issuer, client-id and redirect-uri must all be set ({}). "
                            + "Password sign-in is unaffected.",
                    settings.describe());
        } else if (settings.enabled()) {
            oidcLog.info("OIDC sign-in is enabled for issuer '{}' ({})", settings.issuer(), settings.describe());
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

    @Bean
    PasswordHasher passwordHasher() {
        return new Argon2PasswordHasher();
    }

    @Bean
    LocalAuthentication localAuthentication(UserStore users, PasswordHasher hasher, TenantStore tenants) {
        return new LocalAuthentication(users, hasher, tenants);
    }

    private static final Logger mfaLog = LoggerFactory.getLogger(MfaConfiguration.class);

    @Bean
    MfaSecretCipher mfaSecretCipher(@Value("${lightningpom.mfa.key:}") String base64Key) {
        AesGcmMfaSecretCipher cipher = new AesGcmMfaSecretCipher(base64Key);
        if (!cipher.available()) {
            mfaLog.error(
                    "MFA is not usable on this deployment: {}. Sign-in for an account without a second factor"
                            + " still works, but enrollment and every enrolled account will be refused with"
                            + " MFA_UNAVAILABLE until the key is set.",
                    cipher.problem());
        }
        return cipher;
    }

    /**
     * Enrollment is optional by default. A deployment may explicitly require OWNER/OPERATOR enrollment, but the
     * default product policy challenges only accounts that enabled a confirmed factor themselves.
     */
    @Bean
    MfaStatusUseCase mfaStatusUseCase(
            MfaStore store, @Value("${lightningpom.mfa.enforce-required-roles:false}") boolean enforceRequiredRoles) {
        if (enforceRequiredRoles) {
            mfaLog.warn("MFA role enforcement is ENABLED (lightningpom.mfa.enforce-required-roles=true): OWNER and"
                    + " OPERATOR accounts without a second factor will be confined to enrollment routes.");
        }
        return new MfaStatusUseCase(store, enforceRequiredRoles);
    }

    /**
     * The two request-level account gates, fed by the same stores the usecases read. The guards themselves live in
     * the platform starter now because the access gateway enforces the same two rules at the edge; identity keeps
     * ownership of the policy's inputs.
     */
    @Bean
    AccountSecurityPolicy accountSecurityPolicy(
            UserStore users,
            MfaStore store,
            @Value("${lightningpom.mfa.enforce-required-roles:false}") boolean enforceRequiredRoles) {
        return new AccountSecurityPolicy(enforceRequiredRoles, users, store);
    }

    @Bean
    MfaCodeAttemptGuard mfaCodeAttemptGuard(LoginThrottle throttle, Clock clock) {
        return new MfaCodeAttemptGuard(throttle, clock);
    }

    @Bean
    DisableMfaUseCase disableMfaUseCase(
            MfaStore store,
            MfaSecretCipher cipher,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions,
            UserStore users,
            @Value("${lightningpom.mfa.enforce-required-roles:false}") boolean enforceRequiredRoles) {
        return new DisableMfaUseCase(store, cipher, audit, unitOfWork, sessions, users, enforceRequiredRoles);
    }

    @Bean
    ResetMemberMfaUseCase resetMemberMfaUseCase(
            UserStore users,
            MfaStore store,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions,
            PlatformAdminStore admins) {
        return new ResetMemberMfaUseCase(users, store, audit, unitOfWork, sessions, admins);
    }

    @Bean
    VerifyMfaLoginUseCase verifyMfaLoginUseCase(MfaStore store, MfaSecretCipher cipher) {
        return new VerifyMfaLoginUseCase(store, cipher);
    }

    @Bean
    AuthenticationProvider operatorAuthenticationProvider(
            LocalAuthentication local, LoginThrottle throttle, VerifyMfaLoginUseCase mfa, Clock clock) {
        return new OperatorAuthenticationProvider(local, throttle, mfa, clock);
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
}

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

import com.lightningpom.core.identity.SessionAccountStateStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.platform.controlplane.security.AccountSecurityPolicy;
import com.lightningpom.platform.controlplane.security.MfaEnrollmentGuard;
import com.lightningpom.platform.controlplane.security.OidcMfaGuard;
import com.lightningpom.platform.controlplane.security.OperatorSessionFilter;
import com.lightningpom.platform.controlplane.security.PasswordRotationGuard;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * The operator-session gates the edge enforces, so a transparent route cannot skip them.
 *
 * <p>Sign-in lives in the identity service, but every browser request crosses this process first. Without these
 * gates here, a session that still owes the password an administrator chose - or whose roles demand a second
 * factor it has not confirmed - could call a domain service directly through a routed path, because those
 * services know nothing about either rule. Identity keeps ownership of the facts ({@link SessionAccountStateStore})
 * and of the rows ({@link SessionRegistry}); this is the same three gates, applied at the only door.
 *
 * <p>The filter is registered into the security chain by {@link GatewaySecurityConfiguration}; the two MVC
 * interceptors run after it, reading the state it attached rather than asking again.
 */
@Configuration(proxyBeanMethods = false)
public class GatewayOperatorGuardConfiguration {

    @Bean
    OperatorSessionFilter operatorSessionFilter(
            SessionRegistry sessions, SessionAccountStateStore accountStates, Clock clock) {
        return new OperatorSessionFilter(sessions, accountStates, clock);
    }

    /**
     * No live stores on the edge: the filter attaches the state for every authenticated request, and an
     * authenticated principal without one means the session was revoked and the context cleared. Passing no
     * stores makes that branch unreachable rather than silently permissive.
     */
    @Bean
    AccountSecurityPolicy accountSecurityPolicy(
            @Value("${lightningpom.mfa.enforce-required-roles:false}") boolean enforceRequiredRoles) {
        return new AccountSecurityPolicy(enforceRequiredRoles, null, null);
    }

    /** The same order identity uses: password first, then MFA enrollment, then an unfinished OIDC factor. */
    @Bean
    WebMvcConfigurer operatorAccountGuards(AccountSecurityPolicy accounts) {
        PasswordRotationGuard rotation = new PasswordRotationGuard(accounts);
        MfaEnrollmentGuard enrollment = new MfaEnrollmentGuard(accounts);
        OidcMfaGuard oidc = new OidcMfaGuard();
        return new WebMvcConfigurer() {
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(rotation).order(10);
                registry.addInterceptor(enrollment).order(20);
                registry.addInterceptor(oidc).order(30);
            }
        };
    }
}

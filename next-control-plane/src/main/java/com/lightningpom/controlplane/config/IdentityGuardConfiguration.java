package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.security.MfaEnrollmentGuard;
import com.lightningpom.controlplane.security.OidcMfaGuard;
import com.lightningpom.controlplane.security.PasswordRotationGuard;
import com.lightningpom.core.usecase.AwaitingPasswordChangeUseCase;
import com.lightningpom.core.usecase.MfaStatusUseCase;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Account-state interceptors that decide whether an authenticated operator may act yet. */
@Configuration(proxyBeanMethods = false)
public class IdentityGuardConfiguration {

    /**
     * Registered as an interceptor rather than as another rule in the security chain, because the question it
     * answers is about the signed-in account's state, not about the request: the chain has already decided who
     * may reach a route, and this decides whether that person may do it <em>yet</em>.
     */
    @Bean
    WebMvcConfigurer passwordRotationGuard(AwaitingPasswordChangeUseCase awaiting, MfaStatusUseCase mfaStatus) {
        PasswordRotationGuard guard = new PasswordRotationGuard(awaiting);
        MfaEnrollmentGuard mfaGuard = new MfaEnrollmentGuard(mfaStatus);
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

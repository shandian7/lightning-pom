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
package com.lightningpom.identity.controlplane.security;

import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.identity.MfaCodeRejectedException;
import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.identity.core.identity.LocalAuthentication;
import com.lightningpom.identity.core.identity.MfaChallengeRequiredException;
import com.lightningpom.identity.core.identity.MfaUnavailableException;
import com.lightningpom.identity.core.usecase.VerifyMfaLoginUseCase;
import com.lightningpom.platform.controlplane.logging.LogLabels;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * Plugs {@link LocalAuthentication} into Spring Security rather than around it: the filter chain owns
 * the session, the CSRF token and the logout handshake, and this is the one place where a password is
 * actually compared.
 *
 * <p>Every rejection raises the same exception with the same text — including a blocked source. Whether
 * the name exists, is disabled, signs in through an issuer, has the wrong password or has spent its
 * attempts is not information this API gives out.
 */
public final class OperatorAuthenticationProvider implements AuthenticationProvider {

    public static final String FAILURE_MESSAGE = "login or password is not correct";

    private static final Logger log = LoggerFactory.getLogger(OperatorAuthenticationProvider.class);

    private final LocalAuthentication local;
    private final LoginThrottle throttle;
    private final VerifyMfaLoginUseCase mfa;
    private final Clock clock;

    public OperatorAuthenticationProvider(
            LocalAuthentication local, LoginThrottle throttle, VerifyMfaLoginUseCase mfa, Clock clock) {
        this.local = local;
        this.throttle = throttle;
        this.mfa = mfa;
        this.clock = clock;
    }

    @Override
    public Authentication authenticate(Authentication authentication) {
        if (!(authentication instanceof OperatorLoginToken login)) {
            throw new BadCredentialsException(FAILURE_MESSAGE);
        }
        Instant now = clock.instant();
        String sourceKey = LoginThrottle.keyFor(login.sourceAddress(), login.loginName(), login.tenant());
        String loginKey = LoginThrottle.accountKeyForLogin(login.loginName());

        LoginThrottle.AttemptReservation source =
                throttle.tryAcquire(sourceKey, now, LoginThrottle.MAX_FAILURES, LoginThrottle.WINDOW);
        if (source == null) {
            throw new BadCredentialsException(FAILURE_MESSAGE);
        }

        LoginThrottle.AttemptReservation loginReservation = null;
        LoginThrottle.AttemptReservation userReservation = null;
        try {
            loginReservation = reserveLogin(loginKey, now, source);
            Principal principal = provePassword(login);
            userReservation = reserveUser(principal, now, source, loginReservation);
            return verifyMfa(principal, login.code(), now, source, loginReservation, userReservation);
        } catch (BadCredentialsException | MfaChallengeRequiredException | MfaCodeRejectedException refused) {
            return Failures.rethrow(refused);
        } catch (DataAccessException | MfaUnavailableException failure) {
            // A technical failure did not prove a credential wrong; refund this request rather than punishing it.
            throttle.release(source);
            if (loginReservation != null) {
                throttle.release(loginReservation);
            }
            if (userReservation != null) {
                throttle.release(userReservation);
            }
            return Failures.rethrow(failure);
        }
    }

    private LoginThrottle.AttemptReservation reserveLogin(
            String loginKey, Instant now, LoginThrottle.AttemptReservation source) {
        LoginThrottle.AttemptReservation reservation =
                throttle.tryAcquire(loginKey, now, LoginThrottle.ACCOUNT_MAX_FAILURES, LoginThrottle.ACCOUNT_WINDOW);
        if (reservation == null) {
            throttle.release(source);
            throw new BadCredentialsException(FAILURE_MESSAGE);
        }
        return reservation;
    }

    private Principal provePassword(OperatorLoginToken login) {
        Optional<Principal> verified = local.authenticate(login.loginName(), login.password(), login.tenant());
        if (verified.isEmpty()) {
            // Both reservations stay: a wrong password is exactly what this budget counts.
            log.warn(
                    "login refused for '{}' from '{}'",
                    LogLabels.safe(login.loginName()),
                    LogLabels.safe(login.sourceAddress()));
            throw new BadCredentialsException(FAILURE_MESSAGE);
        }
        return verified.get();
    }

    private LoginThrottle.AttemptReservation reserveUser(
            Principal principal,
            Instant now,
            LoginThrottle.AttemptReservation source,
            LoginThrottle.AttemptReservation loginReservation) {
        String userKey = LoginThrottle.accountKeyForUser(principal.id());
        LoginThrottle.AttemptReservation reservation =
                throttle.tryAcquire(userKey, now, LoginThrottle.ACCOUNT_MAX_FAILURES, LoginThrottle.ACCOUNT_WINDOW);
        if (reservation == null) {
            // The password was proved, so its source/name reservations are refunded; the shared MFA budget stays.
            throttle.release(source);
            throttle.release(loginReservation);
            throw new BadCredentialsException(FAILURE_MESSAGE);
        }
        return reservation;
    }

    private Authentication verifyMfa(
            Principal principal,
            String code,
            Instant now,
            LoginThrottle.AttemptReservation source,
            LoginThrottle.AttemptReservation loginReservation,
            LoginThrottle.AttemptReservation userReservation) {
        switch (mfa.verify(principal, code, now)) {
            case REQUIRED -> {
                throttle.release(source);
                throttle.release(loginReservation);
                throttle.release(userReservation);
                throw new MfaChallengeRequiredException();
            }
            case INVALID -> {
                throttle.release(loginReservation);
                throw new MfaCodeRejectedException(false);
            }
            case REPLAYED -> {
                throttle.release(loginReservation);
                throw new MfaCodeRejectedException(true);
            }
            case OK, NOT_REQUIRED -> {
                throttle.clearOnSuccess(source);
                throttle.clearOnSuccess(loginReservation);
                throttle.clearOnSuccess(userReservation);
            }
        }
        return UsernamePasswordAuthenticationToken.authenticated(principal, null, authorities(principal.roles()));
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return OperatorLoginToken.class.isAssignableFrom(authentication);
    }

    /**
     * Mirrors the core roles into Spring authorities, but nothing in the filter chain reads them: the
     * grant table in {@code RoleBasedAuthorizer} is the only place that decides, and it decides at the
     * use-case entry where the caller has to be named anyway.
     *
     * <p>Public and shared because a session that changes tenant has to rebuild the same token. Two copies
     * of "how a core role becomes an authority" is how one of them stops being read.
     */
    public static Collection<GrantedAuthority> authorities(Set<Role> roles) {
        return roles.stream()
                .map(role -> (GrantedAuthority) new SimpleGrantedAuthority("ROLE_" + role.name()))
                .toList();
    }
}

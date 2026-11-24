package com.lightningpom.controlplane.security;

import com.lightningpom.controlplane.logging.LogLabels;
import com.lightningpom.core.identity.LocalAuthentication;
import com.lightningpom.core.identity.MfaChallengeRequiredException;
import com.lightningpom.core.identity.MfaCodeRejectedException;
import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.VerifyMfaLoginUseCase;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
        OperatorLoginToken login = (OperatorLoginToken) authentication;
        Instant now = clock.instant();
        String sourceKey = LoginThrottle.keyFor(login.sourceAddress(), login.loginName(), login.tenant());
        String loginKey = LoginThrottle.accountKeyForLogin(login.tenant(), login.loginName());

        if (throttle.isBlocked(sourceKey, now) || throttle.isBlocked(loginKey, now)) {
            // No derivation is paid for a blocked source; that is the whole point of counting. The timing
            // difference from a not-yet-blocked attempt therefore reveals only "you are rate limited",
            // which the sender already knows from their own traffic.
            throw new BadCredentialsException(FAILURE_MESSAGE);
        }

        Optional<Principal> verified = local.authenticate(login.loginName(), login.password(), login.tenant());
        if (verified.isEmpty()) {
            throttle.recordFailure(sourceKey, now);
            // The account key is what makes an address pool useless: ten tries from each of many addresses still
            // meet one ceiling for the name being guessed.
            throttle.recordFailure(loginKey, now);
            log.warn(
                    "login refused for '{}' from '{}'",
                    LogLabels.safe(login.loginName()),
                    LogLabels.safe(login.sourceAddress()));
            throw new BadCredentialsException(FAILURE_MESSAGE);
        }

        Principal principal = verified.get();
        // Once the account is proved, the key becomes the user id - the one value the OIDC second-factor route also
        // has. A code guesser therefore spends one budget whether it started at the password form or at an OIDC
        // session, instead of getting a fresh ten attempts per address on each route.
        String userKey = LoginThrottle.accountKeyForUser(login.tenant(), principal.id());
        if (throttle.isBlocked(userKey, now, LoginThrottle.ACCOUNT_MAX_FAILURES, LoginThrottle.ACCOUNT_WINDOW)) {
            throw new BadCredentialsException(FAILURE_MESSAGE);
        }

        // The password is proved; the second factor is checked before anything is handed a Principal that could
        // open a session. A wrong or spent code counts against the same throttle, and the counter is cleared only
        // when both factors have passed - clearing it after the password would let a code guesser pay nothing.
        switch (mfa.verify(principal, login.code(), now)) {
            case REQUIRED -> throw new MfaChallengeRequiredException();
            case INVALID -> {
                throttle.recordFailure(sourceKey, now);
                throttle.recordFailure(userKey, now);
                throw new MfaCodeRejectedException(false);
            }
            case REPLAYED -> {
                throttle.recordFailure(sourceKey, now);
                throttle.recordFailure(userKey, now);
                throw new MfaCodeRejectedException(true);
            }
            case OK, NOT_REQUIRED -> {
                // A confirmed factor passed, or the account has none and the role policy does not require one.
            }
        }

        throttle.clear(sourceKey);
        throttle.clear(loginKey);
        throttle.clear(userKey);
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

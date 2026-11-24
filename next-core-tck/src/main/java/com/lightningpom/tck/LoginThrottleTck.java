package com.lightningpom.tck;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.LoginThrottle;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * Conformance suite every {@link LoginThrottle} implementation has to pass.
 *
 * <p>This is the mechanism that makes "a port needs two real adapters" a checkable claim instead of a
 * wish: the memory and the database implementation are held to the same counting rules here, so an
 * operator who switches delivery does not silently get a different lockout policy.
 */
public abstract class LoginThrottleTck {

    protected static final Instant T0 = Instant.parse("2026-11-02T00:00:00Z");
    private static final String KEY = LoginThrottle.keyFor("203.0.113.7", "sre_admin", TenantId.STANDALONE);

    /**
     * A throttle with no history in it.
     */
    protected abstract LoginThrottle freshThrottle();

    @Test
    void aKeyThatNeverFailedIsNotBlocked() {
        assertFalse(freshThrottle().isBlocked(KEY, T0));
    }

    @Test
    void oneFailureShortOfTheLimitStillAllowsTheNextAttempt() {
        LoginThrottle throttle = freshThrottle();

        for (int i = 0; i < LoginThrottle.MAX_FAILURES - 1; i++) {
            throttle.recordFailure(KEY, T0.plusSeconds(i));
        }

        assertFalse(throttle.isBlocked(KEY, T0.plusSeconds(LoginThrottle.MAX_FAILURES)));
    }

    @Test
    void reachingTheLimitBlocksTheKey() {
        LoginThrottle throttle = freshThrottle();
        failUntilLimit(throttle);

        assertTrue(throttle.isBlocked(KEY, T0.plusSeconds(LoginThrottle.MAX_FAILURES)));
    }

    @Test
    void failuresStopCountingOnceTheyFallOutOfTheWindow() {
        LoginThrottle throttle = freshThrottle();
        failUntilLimit(throttle);

        Instant afterTheWindow = T0.plus(LoginThrottle.WINDOW).plusSeconds(1);
        assertFalse(throttle.isBlocked(KEY, afterTheWindow), "a lockout that never expires is a denial of service");
    }

    @Test
    void aSuccessfulAttemptClearsTheHistory() {
        LoginThrottle throttle = freshThrottle();
        failUntilLimit(throttle);
        assertTrue(throttle.isBlocked(KEY, T0));

        throttle.clear(KEY);

        assertFalse(throttle.isBlocked(KEY, T0));
    }

    @Test
    void blockingOneKeyLeavesEveryOtherKeyAlone() {
        LoginThrottle throttle = freshThrottle();
        failUntilLimit(throttle);
        String elsewhere = LoginThrottle.keyFor("198.51.100.4", "sre_admin", TenantId.STANDALONE);

        Instant at = T0.plusSeconds(LoginThrottle.MAX_FAILURES);
        assertTrue(throttle.isBlocked(KEY, at), "the key that failed is the key that is blocked");
        assertFalse(throttle.isBlocked(elsewhere, at), "another source trying the same name has its own counter");
    }

    /**
     * The account ceiling is what an address pool cannot outrun. Every failure here is recorded on the account key
     * alone - exactly what the provider does after a wrong password from a new address - and the thirty-first blocks
     * even though no single source key ever reached ten.
     */
    @Test
    void theAccountCeilingCountsAcrossAddresses() {
        LoginThrottle throttle = freshThrottle();
        String account = LoginThrottle.accountKeyForLogin(TenantId.STANDALONE, "sre_admin");
        Instant at = T0.plusSeconds(1);

        for (int i = 0; i < LoginThrottle.ACCOUNT_MAX_FAILURES - 1; i++) {
            throttle.recordFailure(account, at.plusSeconds(i));
        }
        assertFalse(throttle.isBlocked(account, at, LoginThrottle.ACCOUNT_MAX_FAILURES, LoginThrottle.ACCOUNT_WINDOW));

        throttle.recordFailure(account, at.plusSeconds(LoginThrottle.ACCOUNT_MAX_FAILURES));
        assertTrue(throttle.isBlocked(account, at, LoginThrottle.ACCOUNT_MAX_FAILURES, LoginThrottle.ACCOUNT_WINDOW));
    }

    /** The proved-account key is the one the OIDC route also writes, and it is a digest like every other key. */
    @Test
    void theProvedAccountKeyIsTheSameShapeAndASeparateSpace() {
        String proved = LoginThrottle.accountKeyForUser(TenantId.STANDALONE, "u-1");
        String typed = LoginThrottle.accountKeyForLogin(TenantId.STANDALONE, "u-1");

        assertTrue(proved.matches("[0-9a-f]{64}"), proved);
        assertFalse(proved.equals(typed), "a login name and a user id are different spaces even when they look alike");
        assertFalse(proved.equals(KEY), "the account key is not the source key");
    }

    @Test
    void theKeyCarriesNeitherTheAddressNorTheLoginName() {
        assertFalse(KEY.contains("203.0.113.7"), KEY);
        assertFalse(KEY.contains("sre_admin"), KEY);
        assertTrue(KEY.matches("[0-9a-f]{64}"), KEY);
    }

    private static void failUntilLimit(LoginThrottle throttle) {
        for (int i = 0; i < LoginThrottle.MAX_FAILURES; i++) {
            throttle.recordFailure(KEY, T0.plusSeconds(i));
        }
    }
}

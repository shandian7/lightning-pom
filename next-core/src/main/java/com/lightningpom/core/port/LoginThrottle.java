package com.lightningpom.core.port;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Digests;
import java.time.Duration;
import java.time.Instant;

/**
 * Counts failed logins per source so a password guesser cannot pay one Argon2 derivation per attempt
 * forever.
 *
 * <p>Two implementations exist because the two deliveries have opposite costs: a standalone box can
 * hold this in memory (a restart clearing lockouts is not a loss worth a write to disk per failed
 * attempt), while a control plane with several instances must share the counters or an attacker simply
 * aims at the instance that has not seen them.
 *
 * <p>The key is a digest, never the raw address and name: those are attacker-chosen text, and nothing
 * from the wire should be stored verbatim in a table another operator can read.
 */
public interface LoginThrottle {

    /**
     * Deliberately not lower. Blocking on the fifth typo punishes the person who mistypes a password
     * more than it slows an attacker, who has an unlimited address pool anyway.
     */
    int MAX_FAILURES = 10;

    Duration WINDOW = Duration.ofMinutes(15);

    /**
     * The account's ceiling across every source. Ten per address still lets a guesser with an address pool try ten
     * from each one; the account key is what makes the total cost of guessing one account independent of how many
     * addresses the attacker holds. Thirty an hour is high enough that a person with several devices cannot lock
     * themselves out by mistyping, and low enough that a six-digit code's search space is not reachable.
     */
    int ACCOUNT_MAX_FAILURES = 30;

    Duration ACCOUNT_WINDOW = Duration.ofHours(1);

    void recordFailure(String key, Instant at);

    /** The source-shaped rule every existing caller uses; the account rule passes its own ceiling. */
    default boolean isBlocked(String key, Instant at) {
        return isBlocked(key, at, MAX_FAILURES, WINDOW);
    }

    boolean isBlocked(String key, Instant at, int maxFailures, Duration window);

    void clear(String key);

    static String keyFor(String sourceAddress, String loginName, TenantId tenant) {
        return digest("source", sourceAddress + " " + loginName + " " + tenant);
    }

    /**
     * The account's key before the account is known: the login name as typed. A wrong password is counted here, so
     * the same name attacked from many addresses still meets one ceiling.
     */
    static String accountKeyForLogin(TenantId tenant, String loginName) {
        return digest("login", tenant + " " + loginName);
    }

    /**
     * The account's key once it is proved: the user id, which is what the OIDC second-factor route also has. Both
     * routes write this key, so guessing a code for one account is one budget no matter which door is used.
     */
    static String accountKeyForUser(TenantId tenant, String userId) {
        return digest("user", tenant + " " + userId);
    }

    private static String digest(String space, String raw) {
        return Digests.sha256Hex(space + " " + raw);
    }
}

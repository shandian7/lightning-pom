package com.lightningpom.asset.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Digests;
import java.time.Duration;
import java.time.Instant;

/**
 * Counts failed logins per source so a password guesser cannot pay one Argon2 derivation per attempt
 * forever.
 *
 * <p>The contract belongs to the identity-access service, which owns the login flow that spends these
 * attempts. This module keeps the clustered adapter - the counters in the shared database, because several
 * control-plane instances have to agree about whether an address has spent its attempts - so it keeps its
 * own copy of the port rather than importing one it may not depend on.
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

    /**
     * Atomically reserves one failed-attempt slot. A non-null reservation is already counted; callers keep it when
     * the credential is rejected, release it when no credential was actually tried, and clear through it on success.
     */
    AttemptReservation tryAcquire(String key, Instant at, int maxFailures, Duration window);

    /** Refunds only this request's reservation, leaving every other attempt in place. */
    void release(AttemptReservation reservation);

    /** Clears failures through this reservation's sequence while preserving later concurrent attempts. */
    void clearOnSuccess(AttemptReservation reservation);

    record AttemptReservation(String key, long sequence) {}

    static String keyFor(String sourceAddress, String loginName, TenantId tenant) {
        return digest("source", sourceAddress + " " + loginName + " " + tenant);
    }

    /**
     * The global account's key before the account is known. Tenant is deliberately absent: accounts and password
     * hashes are global, so switching tenant must not buy another guessing budget.
     */
    static String accountKeyForLogin(String loginName) {
        return digest("login", loginName);
    }

    /** The global account's key once it is proved; shared by password and every MFA verification route. */
    static String accountKeyForUser(String userId) {
        return digest("user", userId);
    }

    private static String digest(String space, String raw) {
        return Digests.sha256Hex(space + " " + raw);
    }
}

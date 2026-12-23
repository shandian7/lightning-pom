package com.lightningpom.core.identity;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * One account's TOTP registration: the sealed secret, whether it has been confirmed, and the last step spent.
 *
 * <p>The row exists before it is usable: {@code confirmedAt == null} means an enrollment is in progress and login
 * must treat the account as not yet enrolled. A pending row is deliberately not an error - it is the state
 * between "show this secret to the person" and "they proved they can produce a code".
 */
public interface MfaStore {

    Optional<MfaRecord> find(UUID userId);

    /**
     * Starts an enrollment when no row exists, or replaces the pending enrollment that matches
     * {@code expectedCiphertext}. A confirmed row is never overwritten. The ciphertext is an opaque enrollment
     * revision: it is compared, never parsed.
     */
    boolean savePending(UUID userId, String ciphertext, Optional<String> expectedCiphertext, Instant at);

    /** Confirms only the pending enrollment whose sealed secret was read and proved by the caller. */
    boolean confirm(UUID userId, String expectedCiphertext, long step, Instant at);

    /**
     * Spends one step on the same confirmed enrollment that was read before verification. The ciphertext predicate
     * prevents a stale login from consuming a step on a replacement registration.
     */
    boolean consumeStep(UUID userId, String expectedCiphertext, long step, Instant at);

    /** Removes only the confirmed enrollment whose sealed secret was read and proved by the caller. */
    boolean deleteIfMatches(UUID userId, String expectedCiphertext);

    /** Removes the registration unconditionally for an administrative reset. */
    boolean delete(UUID userId);

    record MfaRecord(String secretCiphertext, Instant confirmedAt, long lastUsedStep) {

        public MfaRecord {
            if (secretCiphertext == null || secretCiphertext.isBlank()) {
                throw new IllegalArgumentException("a registration carries a sealed secret");
            }
        }

        public boolean confirmed() {
            return confirmedAt != null;
        }
    }
}

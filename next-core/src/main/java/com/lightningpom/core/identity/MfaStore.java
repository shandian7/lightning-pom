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

    /** Starts or restarts an enrollment. Clears confirmation and the spent step, because the old secret is gone. */
    void savePending(UUID userId, String ciphertext, Instant at);

    /**
     * Confirms a pending enrollment at {@code step}. Conditional on {@code confirmed_at IS NULL}: a second
     * confirmation is a no-op rather than a way to move the confirmation time.
     */
    boolean confirm(UUID userId, long step, Instant at);

    /**
     * Spends one step. One statement with {@code last_used_step < ?}, so two concurrent logins cannot both
     * consume the same code; {@code false} means it was already spent.
     */
    boolean consumeStep(UUID userId, long step, Instant at);

    /** Removes the registration. Returns whether there was one; callers audit the difference. */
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

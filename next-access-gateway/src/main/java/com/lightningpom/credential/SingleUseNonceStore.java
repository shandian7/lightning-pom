package com.lightningpom.credential;

import com.lightningpom.protocol.OpaqueBytes;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Issues the nonces an agent must sign, and redeems them once. A nonce that is unknown, expired or
 * already used is refused, which is what makes a captured {@code CHALLENGE_ANSWER} worthless.
 *
 * <p>In-memory only: it survives a restart by being re-issued, and it bounds itself so a hostile
 * peer cannot grow it without limit.
 */
public final class SingleUseNonceStore {

    private static final int NONCE_BYTES = 32;

    /** Package-visible so the saturation test can fill the store to exactly this ceiling. */
    static final int MAX_PENDING = 10_000;

    private final SecureRandom random = new SecureRandom();
    private final Map<String, Long> pending = new ConcurrentHashMap<>();

    /**
     * Issues the nonce an agent must sign, or {@code null} when the store is saturated.
     *
     * <p>Saturation is an answer, not an exception: the callers are WebSocket handshake threads, and an
     * exception there tears the connection down with an internal-error close instead of telling the peer
     * to try again. A store full of un-redeemed challenges is drained by expiry, so the honest answer is
     * "wait a moment and hello again".
     */
    public OpaqueBytes issue(String sessionId, Instant now) {
        byte[] raw = new byte[NONCE_BYTES];
        random.nextBytes(raw);
        OpaqueBytes nonce = OpaqueBytes.of(raw);
        evictExpired(now);
        if (pending.size() >= MAX_PENDING) {
            return null;
        }
        pending.put(key(sessionId, nonce), now.getEpochSecond());
        return nonce;
    }

    /**
     * Consumes the nonce. Returns false when it was never issued, belongs to another session, is
     * older than {@code ttlSeconds}, or has already been redeemed.
     */
    public boolean redeem(String sessionId, OpaqueBytes nonce, Instant now, long ttlSeconds) {
        String key = key(sessionId, nonce);
        Long issuedAt = pending.remove(key);
        if (issuedAt == null) {
            return false;
        }
        return now.getEpochSecond() - issuedAt <= ttlSeconds;
    }

    public int pending() {
        return pending.size();
    }

    private void evictExpired(Instant now) {
        if (pending.size() < MAX_PENDING) {
            return;
        }
        long cutoff = now.getEpochSecond() - 300;
        pending.entrySet().removeIf(entry -> entry.getValue() < cutoff);
    }

    private static String key(String sessionId, OpaqueBytes nonce) {
        return sessionId + '|' + nonce.toHex();
    }
}

package com.lightningpom.pipeline.core.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * What the webhook door accepts: a signature over the timestamp and the body, inside a five-minute window.
 *
 * <p>The three refusals are the ones that matter. A stale timestamp is a replay; a body swapped after signing
 * is a forgery; a signature that is one byte off is a guess, and the comparison must not say how close it was.
 */
class BuildHookSignatureTest {

    private static final String SECRET = "0123456789abcdef";
    private static final Instant NOW = Instant.parse("2026-11-14T12:00:00Z");

    @Test
    void aSignatureOverTheTimestampAndBodyVerifies() {
        String body = "{\"ref\":\"refs/heads/main\"}";
        long at = NOW.getEpochSecond();

        BuildHookSignature.verify(SECRET, Long.toString(at), BuildHookSignature.sign(SECRET, at, body), body, NOW);
    }

    @Test
    void aBodySwappedAfterSigningIsRefused() {
        long at = NOW.getEpochSecond();
        String signature = BuildHookSignature.sign(SECRET, at, "{\"ref\":\"refs/heads/main\"}");

        assertThrows(
                IllegalArgumentException.class,
                () -> BuildHookSignature.verify(
                        SECRET, Long.toString(at), signature, "{\"ref\":\"refs/heads/dev\"}", NOW));
    }

    @Test
    void aTimestampOutsideTheWindowIsRefusedEvenWithTheRightSignature() {
        long stale = NOW.getEpochSecond() - BuildHookSignature.WINDOW_SECONDS - 1;
        String signature = BuildHookSignature.sign(SECRET, stale, "{}");

        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> BuildHookSignature.verify(SECRET, Long.toString(stale), signature, "{}", NOW));
        assertEquals("the delivery's timestamp is outside the five-minute window", e.getMessage());
    }

    @Test
    void aSignatureFromAnotherSecretIsRefused() {
        long at = NOW.getEpochSecond();
        String signature = BuildHookSignature.sign("another-secret-000", at, "{}");

        assertThrows(
                IllegalArgumentException.class,
                () -> BuildHookSignature.verify(SECRET, Long.toString(at), signature, "{}", NOW));
    }

    @Test
    void aMalformedHeaderIsRefusedRatherThanTreatedAsAbsent() {
        assertThrows(
                IllegalArgumentException.class,
                () -> BuildHookSignature.verify(SECRET, "not-a-number", "sha256=00", "{}", NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> BuildHookSignature.verify(SECRET, Long.toString(NOW.getEpochSecond()), "sha256=zz", "{}", NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> BuildHookSignature.verify(SECRET, Long.toString(NOW.getEpochSecond()), null, "{}", NOW));
    }
}

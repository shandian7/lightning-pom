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
package com.lightningpom.core.security;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * The TOTP half against the RFC's own vectors. The secret is the RFC 6238 appendix B seed, and the expected
 * six-digit values are the published eight-digit ones with the leading pair dropped - the algorithm is the same,
 * only the truncation length differs.
 */
class TotpTest {

    private static final byte[] RFC_SECRET = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    @Test
    void thePublishedVectorsProduceThePublishedCodes() {
        assertEquals("287082", Totp.code(RFC_SECRET, Totp.stepAt(Instant.ofEpochSecond(59))));
        assertEquals("081804", Totp.code(RFC_SECRET, Totp.stepAt(Instant.ofEpochSecond(1111111109))));
        assertEquals("050471", Totp.code(RFC_SECRET, Totp.stepAt(Instant.ofEpochSecond(1111111111))));
        assertEquals("005924", Totp.code(RFC_SECRET, Totp.stepAt(Instant.ofEpochSecond(1234567890))));
        assertEquals("279037", Totp.code(RFC_SECRET, Totp.stepAt(Instant.ofEpochSecond(2000000000))));
        assertEquals("353130", Totp.code(RFC_SECRET, Totp.stepAt(Instant.ofEpochSecond(20000000000L))));
    }

    @Test
    void oneStepEitherSideIsAcceptedAndTheStepIsReported() {
        Instant now = Instant.ofEpochSecond(1111111111);
        long step = Totp.stepAt(now);

        Totp.Verification previous = Totp.verify(RFC_SECRET, Totp.code(RFC_SECRET, step - 1), now, step - 2);
        assertTrue(previous.accepted());
        assertEquals(step - 1, previous.step());

        Totp.Verification next = Totp.verify(RFC_SECRET, Totp.code(RFC_SECRET, step + 1), now, step - 1);
        assertTrue(next.accepted());
        assertEquals(step + 1, next.step());
    }

    @Test
    void twoStepsAwayIsNotAccepted() {
        Instant now = Instant.ofEpochSecond(1111111111);
        long step = Totp.stepAt(now);
        assertFalse(
                Totp.verify(RFC_SECRET, Totp.code(RFC_SECRET, step - 2), now, 0).accepted());
        assertFalse(
                Totp.verify(RFC_SECRET, Totp.code(RFC_SECRET, step + 2), now, 0).accepted());
    }

    @Test
    void aSpentStepIsReportedAsReplayRatherThanAsAWrongCode() {
        Instant now = Instant.ofEpochSecond(1111111111);
        long step = Totp.stepAt(now);

        Totp.Verification replay = Totp.verify(RFC_SECRET, Totp.code(RFC_SECRET, step), now, step);
        assertFalse(replay.accepted());
        assertTrue(replay.replayed());

        Totp.Verification wrong = Totp.verify(RFC_SECRET, "000000", now, 0);
        assertFalse(wrong.accepted());
        assertFalse(wrong.replayed());
    }

    @Test
    void aMalformedCodeIsWrongAndNotAReplay() {
        Instant now = Instant.ofEpochSecond(1111111111);
        Totp.Verification verification = Totp.verify(RFC_SECRET, "12ab", now, 0);
        assertFalse(verification.accepted());
        assertFalse(verification.replayed());
    }

    @Test
    void base32RoundTripsTheAlphabetAndAcceptsManualEntrySpellings() {
        byte[] secret = Totp.newSecret();
        assertEquals(Totp.SECRET_BYTES, secret.length);
        String encoded = Base32.encode(secret);
        assertEquals(32, encoded.length());
        assertArrayEquals(secret, Base32.decode(encoded));
        assertArrayEquals(secret, Base32.decode(encoded.toLowerCase()));
        assertArrayEquals(secret, Base32.decode(encoded.substring(0, 8) + " " + encoded.substring(8)));
    }
}

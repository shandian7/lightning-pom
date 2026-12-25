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

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * RFC 6238 TOTP over RFC 4226 HOTP: HMAC-SHA1, six digits, thirty seconds, one step of clock tolerance.
 *
 * <p>SHA-1 is deliberate rather than inherited: it is what authenticator applications implement, and the
 * security of a TOTP code rests on the secret and the thirty-second window, not on the hash's collision
 * resistance.
 *
 * <p>{@link #verify} answers three different facts a caller must not flatten: the code is wrong, the code was
 * already used, or it is accepted at this step. Only the last one may be consumed, and the caller consumes it
 * with one conditional write, so two concurrent logins cannot both spend the same code.
 */
public final class Totp {

    public static final int SECRET_BYTES = 20;

    public static final int PERIOD_SECONDS = 30;

    public static final int DIGITS = 6;

    /** One step either side of the server's clock. A wider window spends more of the code's lifetime. */
    public static final int WINDOW_STEPS = 1;

    private static final int MODULUS = 1_000_000;

    private static final SecureRandom RANDOM = new SecureRandom();

    private Totp() {}

    public static byte[] newSecret() {
        byte[] secret = new byte[SECRET_BYTES];
        RANDOM.nextBytes(secret);
        return secret;
    }

    public static long stepAt(Instant at) {
        return Math.floorDiv(at.getEpochSecond(), PERIOD_SECONDS);
    }

    public static String code(byte[] secret, long step) {
        byte[] hash = hmac(secret, step);
        int offset = hash[hash.length - 1] & 0x0F;
        int binary = ((hash[offset] & 0x7F) << 24)
                | ((hash[offset + 1] & 0xFF) << 16)
                | ((hash[offset + 2] & 0xFF) << 8)
                | (hash[offset + 3] & 0xFF);
        return String.format(Locale.ROOT, "%0" + DIGITS + "d", binary % MODULUS);
    }

    /**
     * The result of one verification. {@code step} is meaningful only when accepted; {@code replayed} says the
     * only matching candidate was a step this account has already spent.
     */
    public record Verification(boolean accepted, boolean replayed, long step) {

        static Verification ok(long step) {
            return new Verification(true, false, step);
        }

        static Verification replay() {
            return new Verification(false, true, -1);
        }

        static Verification wrong() {
            return new Verification(false, false, -1);
        }
    }

    public static Verification verify(byte[] secret, String code, Instant at, long lastUsedStep) {
        if (code == null || !code.trim().matches("\\d{" + DIGITS + "}")) {
            return Verification.wrong();
        }
        byte[] submitted = code.trim().getBytes(StandardCharsets.US_ASCII);
        long current = stepAt(at);
        long accepted = -1;
        boolean replayed = false;
        // The loop always walks the same number of candidates, so the work does not reveal which side of the
        // window matched - the same reasoning as the constant-time compare inside it.
        for (long step = Math.max(0, current - WINDOW_STEPS); step <= current + WINDOW_STEPS; step++) {
            byte[] expected = code(secret, step).getBytes(StandardCharsets.US_ASCII);
            if (MessageDigest.isEqual(submitted, expected)) {
                if (step > lastUsedStep) {
                    accepted = Math.max(accepted, step);
                } else {
                    replayed = true;
                }
            }
        }
        if (accepted >= 0) {
            return Verification.ok(accepted);
        }
        return replayed ? Verification.replay() : Verification.wrong();
    }

    private static byte[] hmac(byte[] secret, long step) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret, "HmacSHA1"));
            byte[] message = new byte[8];
            long value = step;
            for (int index = 7; index >= 0; index--) {
                message[index] = (byte) (value & 0xFF);
                value >>>= 8;
            }
            return mac.doFinal(message);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA1 is required by every Java runtime", e);
        }
    }
}

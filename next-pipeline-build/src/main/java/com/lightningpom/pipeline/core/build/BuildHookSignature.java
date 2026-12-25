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
package com.lightningpom.pipeline.core.build;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * What a webhook caller must present: {@code sha256=hex} over {@code timestamp + "." + body}, with the
 * timestamp inside a five-minute window.
 *
 * <p>The timestamp is signed together with the body so a captured delivery cannot be replayed with a fresh
 * clock reading; the window is what bounds replay of the exact pair. Both comparisons are constant-time -
 * a signature check that returns early on the first wrong byte tells the caller how much of a guess was right.
 */
public final class BuildHookSignature {

    /** How far a delivery's clock may be from this process's, in seconds. */
    public static final long WINDOW_SECONDS = 300;

    public static final String PREFIX = "sha256=";

    private BuildHookSignature() {}

    /** The header value a caller with this secret should send for this body at this time. */
    public static String sign(String secret, long timestampSeconds, String body) {
        return PREFIX + hex(hmac(secret, timestampSeconds, body));
    }

    /**
     * @throws IllegalArgumentException when the timestamp is outside the window, the header is not a
     *     {@code sha256=} value, or the signature does not match
     */
    public static void verify(String secret, String timestampHeader, String signatureHeader, String body, Instant now) {
        long timestamp;
        try {
            timestamp = Long.parseLong(timestampHeader == null ? "" : timestampHeader.trim());
        } catch (NumberFormatException _) {
            throw new IllegalArgumentException("the delivery carries no readable timestamp");
        }
        if (Math.abs(now.getEpochSecond() - timestamp) > WINDOW_SECONDS) {
            throw new IllegalArgumentException("the delivery's timestamp is outside the five-minute window");
        }
        if (signatureHeader == null || !signatureHeader.startsWith(PREFIX)) {
            throw new IllegalArgumentException("the delivery carries no sha256 signature");
        }
        byte[] offered;
        try {
            offered = HexFormat.of()
                    .parseHex(signatureHeader.substring(PREFIX.length()).trim());
        } catch (IllegalArgumentException _) {
            throw new IllegalArgumentException("the delivery's signature is not hexadecimal");
        }
        byte[] expected = hmac(secret, timestamp, body);
        if (!MessageDigest.isEqual(expected, offered)) {
            throw new IllegalArgumentException("the delivery's signature does not match this hook's secret");
        }
    }

    private static byte[] hmac(String secret, long timestampSeconds, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestampSeconds + ".").getBytes(StandardCharsets.UTF_8));
            return mac.doFinal((body == null ? "" : body).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("HmacSHA256 is not available in this JVM", e);
        }
    }

    private static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }
}

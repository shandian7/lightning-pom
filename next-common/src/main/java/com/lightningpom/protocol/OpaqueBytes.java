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
package com.lightningpom.protocol;

import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;

/**
 * Fixed-length binary material (public keys, signatures, nonces, digests) carried as hex.
 *
 * <p>Hex rather than {@code byte[]} because a record holding a {@code byte[]} compares by reference,
 * and a final class wrapping one is invisible to bean serializers unless a custom module is
 * registered for it. Hex keeps value semantics, survives JSON round trips untouched, and is what
 * {@link #toString()} shows anyway.
 *
 * <p>{@code toString()} reports only the length, so logging a frame never prints key material.
 */
public record OpaqueBytes(String hex) {

    public OpaqueBytes {
        Objects.requireNonNull(hex, "hex");
        if (hex.length() % 2 != 0) {
            throw new IllegalArgumentException("hex length must be even");
        }
        for (int i = 0; i < hex.length(); i++) {
            if (Character.digit(hex.charAt(i), 16) < 0) {
                throw new IllegalArgumentException("not a hex digit at index " + i);
            }
        }
        hex = hex.toLowerCase(Locale.ROOT);
    }

    public static OpaqueBytes of(byte[] value) {
        Objects.requireNonNull(value, "value");
        return new OpaqueBytes(HexFormat.of().formatHex(value));
    }

    public static OpaqueBytes fromHex(String hex) {
        return new OpaqueBytes(hex);
    }

    public byte[] bytes() {
        return HexFormat.of().parseHex(hex);
    }

    public int length() {
        return hex.length() / 2;
    }

    public String toHex() {
        return hex;
    }

    /**
     * Constant-time comparison, so a verification failure cannot be timed into an oracle.
     */
    public boolean matchesConstantTime(OpaqueBytes other) {
        return other != null && MessageDigest.isEqual(bytes(), other.bytes());
    }

    @Override
    public String toString() {
        return "OpaqueBytes[" + length() + " bytes]";
    }
}

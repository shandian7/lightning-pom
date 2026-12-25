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
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * The platform's one spelling of SHA-256.
 *
 * <p>Every credential and every chain link in this tree is stored as a SHA-256 digest, and before this class the
 * same twenty-line try/catch-and-format block lived in a dozen places - each one a chance to change the encoding
 * or the width of a value that a database column, a unique index or a comparison already agrees on. The two
 * renderings below are the only ones the repository needs: lower-case hex (the storage format everywhere) and the
 * raw bytes (for callers that encode them differently, such as the unpadded Base64 fingerprints).
 *
 * <p>Hex is lower case and always 64 characters: {@link HexFormat#of()} is what the existing columns and tests
 * were written against, and a digest compared case-insensitively elsewhere still has to be written in one case.
 * Strings are hashed as UTF-8 because every caller in this tree hashed its text that way before this class existed;
 * a caller that holds another byte order hashes the bytes itself.
 */
public final class Digests {

    private Digests() {}

    /** The UTF-8 bytes of {@code value}, digested. */
    public static byte[] sha256(String value) {
        return sha256(value.getBytes(StandardCharsets.UTF_8));
    }

    /** The 32 raw bytes every encoding here starts from. */
    public static byte[] sha256(byte[] value) {
        return newSha256().digest(value);
    }

    /** The digest of the UTF-8 bytes of {@code value}, as 64 lower-case hex characters. */
    public static String sha256Hex(String value) {
        return toHex(sha256(value));
    }

    /** The digest of {@code value}, as 64 lower-case hex characters. */
    public static String sha256Hex(byte[] value) {
        return toHex(sha256(value));
    }

    /** Lower-case hex: the column format this platform stores and compares digests in. */
    public static String toHex(byte[] value) {
        return HexFormat.of().formatHex(value);
    }

    /**
     * A digest being fed bytes: for streaming content that must not be held in memory as one array.
     *
     * <p>Per call by design - {@link MessageDigest} is not thread safe, so a credential or a file transfer gets
     * its own rather than sharing a field that two requests could corrupt.
     */
    public static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is required by the platform", unavailable);
        }
    }
}

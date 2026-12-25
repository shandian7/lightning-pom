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

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Locale;

/**
 * RFC 4648 Base32, upper-case and without padding.
 *
 * <p>Authenticator apps accept the secret in this alphabet, and it is the alphabet every TOTP enrollment flow
 * prints. It is here rather than pulled from a library because the whole of it is the two loops below, and a new
 * dependency for thirty lines is a dependency to audit forever.
 */
public final class Base32 {

    private static final char[] ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".toCharArray();

    private static final int[] INDEX = new int[128];

    static {
        Arrays.fill(INDEX, -1);
        for (int i = 0; i < ALPHABET.length; i++) {
            INDEX[ALPHABET[i]] = i;
            INDEX[Character.toLowerCase(ALPHABET[i])] = i;
        }
    }

    private Base32() {}

    public static String encode(byte[] data) {
        StringBuilder out = new StringBuilder((data.length * 8 + 4) / 5);
        int buffer = 0;
        int bits = 0;
        for (byte value : data) {
            buffer = (buffer << 8) | (value & 0xFF);
            bits += 8;
            while (bits >= 5) {
                out.append(ALPHABET[(buffer >>> (bits - 5)) & 0x1F]);
                bits -= 5;
            }
        }
        if (bits > 0) {
            out.append(ALPHABET[(buffer << (5 - bits)) & 0x1F]);
        }
        return out.toString();
    }

    /** Accepts lower case, padding and whitespace, because a person may retype the secret. */
    public static byte[] decode(String text) {
        if (text == null) {
            throw new IllegalArgumentException("a Base32 secret is required");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int buffer = 0;
        int bits = 0;
        for (char character : text.trim().toCharArray()) {
            if (character == '=' || Character.isWhitespace(character)) {
                continue;
            }
            int value = character < INDEX.length ? INDEX[character] : -1;
            if (value < 0) {
                throw new IllegalArgumentException("not Base32: '" + character + "'");
            }
            buffer = (buffer << 5) | value;
            bits += 5;
            if (bits >= 8) {
                out.write((buffer >>> (bits - 8)) & 0xFF);
                bits -= 8;
            }
        }
        return out.toByteArray();
    }

    /** The spelling an authenticator's manual-entry field accepts. */
    public static String format(byte[] data) {
        return encode(data).toUpperCase(Locale.ROOT);
    }
}

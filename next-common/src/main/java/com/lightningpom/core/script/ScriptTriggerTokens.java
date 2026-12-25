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
package com.lightningpom.core.script;

import com.lightningpom.core.security.Digests;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * The one place a trigger token is minted, digested and shortened for display.
 *
 * <p>The plaintext is {@code st_} followed by 32 random bytes in unpadded Base64Url: 45 characters, safe in an
 * {@code Authorization: Bearer} header and free of the {@code +} and {@code /} that make a copy-paste pasted
 * into a shell or a URL ambiguous. The family prefix is deliberate - a leaked string is recognisable as this
 * platform's trigger token rather than an anonymous secret somebody has to trace.
 *
 * <p>Only the SHA-256 hex of the whole string is stored. The lookup is by that digest, which is why the column
 * carries a unique index across tenants: a token is a credential for exactly one row, and a collision would be
 * two doors opening on one key.
 *
 * <p>The prefix is six characters after {@code st_}, eight in total - enough for a person to match the row in
 * a list against the value they pasted into their CI, and not enough to narrow a 256-bit search.
 */
public final class ScriptTriggerTokens {

    /** The visible family prefix; every token this platform mints starts with it. */
    public static final String FAMILY_PREFIX = "st_";

    /** Characters shown in a list: the family prefix plus six of the random body. */
    public static final int DISPLAY_PREFIX_CHARS = 8;

    private static final int RANDOM_BYTES = 32;

    private static final SecureRandom RANDOM = new SecureRandom();

    private ScriptTriggerTokens() {}

    /** A fresh token. The caller returns it once and stores only {@link #digest(String)}. */
    public static String mint() {
        byte[] body = new byte[RANDOM_BYTES];
        RANDOM.nextBytes(body);
        return FAMILY_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(body);
    }

    /** The stored form: 64 lower-case hex characters, the same spelling every other digest in this tree uses. */
    public static String digest(String token) {
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("a trigger token cannot be blank");
        }
        return Digests.sha256Hex(token);
    }

    /** The displayed form. Never enough to reconstruct the token, always enough to tell two rows apart. */
    public static String prefix(String token) {
        if (token == null || token.length() < DISPLAY_PREFIX_CHARS) {
            throw new IllegalArgumentException("a trigger token is at least " + DISPLAY_PREFIX_CHARS + " characters");
        }
        return token.substring(0, DISPLAY_PREFIX_CHARS);
    }
}

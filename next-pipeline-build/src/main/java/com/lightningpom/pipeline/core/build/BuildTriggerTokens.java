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

import com.lightningpom.core.build.BuildTrigger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * The bearer token a CI job carries (P2#17). The {@code bt_} family prefix makes a leaked token recognisable in
 * a log or a commit without revealing which row it belongs to; the digest is what the database stores, so a
 * reader of the table learns that a door exists but not the key to it.
 */
public final class BuildTriggerTokens {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String FAMILY_PREFIX = "bt_";
    private static final int RANDOM_BYTES = 32;

    private BuildTriggerTokens() {}

    public static String mint() {
        byte[] bytes = new byte[RANDOM_BYTES];
        RANDOM.nextBytes(bytes);
        return FAMILY_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String digest(String token) {
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha256.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the platform", impossible);
        }
    }

    /** Enough to tell two rows apart in a console, far too little to guess the rest. */
    public static String prefix(String token) {
        return token.substring(0, Math.min(8, token.length()));
    }

    /** Whether a presented value even looks like this family, before a digest is computed for nothing. */
    public static boolean looksLikeToken(String presented) {
        return presented != null
                && presented.length() == BuildTrigger.TOKEN_CHARS
                && presented.startsWith(FAMILY_PREFIX);
    }
}

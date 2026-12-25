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
package com.lightningpom.identity.controlplane.security;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class Argon2PasswordHasherTest {

    private final Argon2PasswordHasher hasher = new Argon2PasswordHasher();

    @Test
    void anEncodedPasswordVerifiesAndCarriesItsOwnParameters() {
        String encoded = hasher.hash("correct horse".toCharArray());

        assertTrue(encoded.startsWith("$argon2id$v=19$m=19456,t=2,p=1$"), encoded);
        assertTrue(hasher.matches("correct horse".toCharArray(), encoded));
    }

    /**
     * The near misses are the ones worth a row of their own: a case flip, a dropped character and the
     * empty password are what a mistyped login actually looks like, and each must refuse on the same
     * verifier the correct password accepts.
     */
    @ParameterizedTest
    @ValueSource(strings = {"Correct horse", "correct hors", ""})
    void aWrongPasswordIsRefused(String candidate) {
        String encoded = hasher.hash("correct horse".toCharArray());

        assertFalse(hasher.matches(candidate.toCharArray(), encoded));
    }

    @Test
    void theSamePasswordHashesDifferentlyEveryTime() {
        char[] password = "repeat me".toCharArray();

        assertNotEquals(hasher.hash(password), hasher.hash(password), "without a salt equal passwords collide");
    }

    @Test
    void aTamperedVerifierFailsInsteadOfThrowing() {
        String encoded = hasher.hash("secret".toCharArray());
        char[] password = "secret".toCharArray();
        String flipped = encoded.substring(0, encoded.length() - 2) + (encoded.endsWith("A") ? "B" : "A");

        assertTrue(hasher.matches(password, encoded), "sanity: the untouched form verifies");
        assertFalse(hasher.matches(password, flipped));
    }

    @Test
    void anAbsentSideIsAFailureNotACrash() {
        char[] password = "secret".toCharArray();

        assertFalse(hasher.matches(password, null));
        assertFalse(hasher.matches(null, "anything"));
    }

    /**
     * Every shape a damaged or forged verifier can arrive in: prose, a cut-off header, parameters that
     * do not parse, and parts that decode to nothing. None may crash; all refuse.
     */
    @ParameterizedTest
    @ValueSource(strings = {"not-an-argon2-string", "$argon2id$v=19$broken", "$argon2id$v=19$m=x,t=y,p=z$!!$!!"})
    void aMalformedVerifierIsAFailureNotACrash(String encoded) {
        assertFalse(hasher.matches("secret".toCharArray(), encoded));
    }

    /**
     * One row per script the platform's operators can actually type: accented latin, CJK with a
     * currency sign, emoji, a combining sequence that only survives if the code counts characters the
     * way the UTF-8 boundary does, and a right-to-left run. A truncation bug in any of their encodings
     * is invisible to a single-ASCII test.
     */
    @ParameterizedTest
    @ValueSource(strings = {"pässwörd-日本-€1", "🔐emoji-and-a-ZWJ-a\u0301", "עברית\tمن کrd", "  spaced  "})
    void unicodePasswordsSurviveTheRoundTrip(String password) {
        assertTrue(hasher.matches(password.toCharArray(), hasher.hash(password.toCharArray())));
    }

    /**
     * burn() exists so an unknown login pays real derivation cost. It has no stored verifier to work
     * from, must not throw, and must leave the hasher usable afterwards.
     */
    @Test
    void burningDependsOnNoStoredStateAndLeavesTheHasherUsable() {
        String before = hasher.hash("anything".toCharArray());

        hasher.burn("anything".toCharArray());
        hasher.burn(new char[0]);
        hasher.burn(null);

        assertTrue(hasher.matches("anything".toCharArray(), before));
    }
}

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
package com.lightningpom.asset.core.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.security.Digests;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The token in the terminal URL and the digest the store keeps.
 *
 * <p>The two ends must agree on which bytes are hashed; keeping them together is what makes that agreement a
 * fact about the code rather than about a convention. What a test can hold is the shape an operator's browser
 * sees - URL-safe, unpadded, long enough that guessing is not a strategy - and the digest's stability.
 */
class TerminalTokenTest {

    @Test
    void generatesUrlSafeUnpaddedTokensOfAStableLength() {
        for (int i = 0; i < 32; i++) {
            String token = TerminalToken.generate();
            assertEquals(43, token.length());
            assertTrue(token.matches("[A-Za-z0-9_-]+"), token);
        }
    }

    @Test
    void doesNotHandOutTheSameTokenTwice() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 64; i++) {
            assertTrue(seen.add(TerminalToken.generate()));
        }
    }

    @Test
    void digestsWhatItWasGivenAndDistinguishesTwoTokens() {
        String token = TerminalToken.generate();
        assertEquals(Digests.sha256Hex(token), TerminalToken.digest(token));
        assertEquals(64, TerminalToken.digest(token).length());
        assertNotEquals(TerminalToken.digest(token), TerminalToken.digest(TerminalToken.generate()));
    }
}

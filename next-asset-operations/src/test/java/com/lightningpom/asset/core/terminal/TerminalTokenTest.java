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

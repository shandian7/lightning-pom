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
package com.lightningpom.core.credential;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The ring the rotation use case moves forward one version at a time.
 *
 * <p>The rules here are the ones that keep an old row openable: every version names a real 32-byte key, and the
 * active version is itself in the ring, so a seal can never name a key this deployment cannot produce.
 */
class CredentialKeyringTest {

    private static final byte[] KEY_1 = new byte[32];
    private static final byte[] KEY_2 = new byte[32];

    @Test
    void refusesARingThatCannotOpenAnything() {
        assertThrows(IllegalArgumentException.class, () -> new CredentialKeyring(Map.of(), 1));
        assertThrows(IllegalArgumentException.class, () -> new CredentialKeyring(null, 1));
    }

    @Test
    void refusesAVersionThatIsNotAPositiveIntegerOrAKeyThatIsNotThirtyTwoBytes() {
        assertThrows(IllegalArgumentException.class, () -> new CredentialKeyring(Map.of(0, new byte[32]), 0));
        Map<Integer, byte[]> shortKey = new HashMap<>();
        shortKey.put(1, new byte[16]);
        assertThrows(IllegalArgumentException.class, () -> new CredentialKeyring(shortKey, 1));
        Map<Integer, byte[]> nullKey = new HashMap<>();
        nullKey.put(1, null);
        assertThrows(IllegalArgumentException.class, () -> new CredentialKeyring(nullKey, 1));
    }

    @Test
    void refusesAnActiveVersionTheRingDoesNotCarry() {
        assertThrows(IllegalArgumentException.class, () -> new CredentialKeyring(Map.of(1, KEY_1), 2));
    }

    @Test
    void servesTheActiveKeyForNewSealsAndTheNamedKeyForOldRows() {
        CredentialKeyring ring = new CredentialKeyring(Map.of(1, KEY_1, 2, KEY_2), 2);
        assertArrayEquals(KEY_2, ring.active());
        assertArrayEquals(KEY_1, ring.key(1));
        assertEquals(Set.of(1, 2), ring.versions());
        assertThrows(IllegalStateException.class, () -> ring.key(3));
    }

    @Test
    void handsOutACopyNobodyCanExtend() {
        Map<Integer, byte[]> mutable = new HashMap<>();
        mutable.put(1, KEY_1);
        CredentialKeyring ring = new CredentialKeyring(mutable, 1);
        mutable.put(2, KEY_2);
        assertEquals(Set.of(1), ring.versions());
        assertThrows(UnsupportedOperationException.class, () -> ring.keys().put(2, KEY_2));
    }
}

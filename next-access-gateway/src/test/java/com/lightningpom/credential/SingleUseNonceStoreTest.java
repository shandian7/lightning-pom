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
package com.lightningpom.credential;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.OpaqueBytes;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class SingleUseNonceStoreTest {

    private static final long TTL_SECONDS = 30;
    private final Instant now = Instant.parse("2026-11-01T00:00:00Z");

    @Test
    void aCapturedAnswerCannotBeReplayed() {
        SingleUseNonceStore store = new SingleUseNonceStore();
        OpaqueBytes nonce = store.issue("session-1", now);

        assertTrue(store.redeem("session-1", nonce, now, TTL_SECONDS));
        assertFalse(store.redeem("session-1", nonce, now.plusSeconds(1), TTL_SECONDS));
        assertEquals(0, store.pending());
    }

    @Test
    void nonceIsBoundToItsSession() {
        SingleUseNonceStore store = new SingleUseNonceStore();
        OpaqueBytes nonce = store.issue("session-1", now);

        assertFalse(store.redeem("session-2", nonce, now, TTL_SECONDS));
        assertTrue(store.redeem("session-1", nonce, now, TTL_SECONDS));
    }

    @Test
    void expiredChallengeIsRefusedAndNonceUnknownIsRefused() {
        SingleUseNonceStore store = new SingleUseNonceStore();
        OpaqueBytes nonce = store.issue("session-1", now);

        assertFalse(store.redeem("session-1", nonce, now.plusSeconds(TTL_SECONDS + 1), TTL_SECONDS));
        assertFalse(store.redeem("session-1", OpaqueBytes.fromHex("aabb"), now, TTL_SECONDS));
    }

    @Test
    void issuedNoncesAreDistinct() {
        SingleUseNonceStore store = new SingleUseNonceStore();
        OpaqueBytes first = store.issue("session-1", now);
        OpaqueBytes second = store.issue("session-1", now);

        assertFalse(first.equals(second));
        assertEquals(32, first.length());
        assertEquals(2, store.pending());
    }

    /**
     * Saturation is an answer, not an exception: the callers are handshake threads on a WebSocket, where an
     * exception tears the connection down as an internal error and tells the agent to give up rather than
     * retry. The store recovers on its own once the unredeemed challenges expire.
     */
    @Test
    void aSaturatedStoreAnswersNullAndRecoversOnceTheUnredeemedExpire() {
        SingleUseNonceStore store = new SingleUseNonceStore();
        for (int i = 0; i < SingleUseNonceStore.MAX_PENDING; i++) {
            assertNotNull(store.issue("filler-" + i, now));
        }

        assertNull(store.issue("one-too-many", now));

        OpaqueBytes recovered = store.issue("after-the-flood", now.plusSeconds(301));
        assertNotNull(recovered);
        assertTrue(store.redeem("after-the-flood", recovered, now.plusSeconds(301), TTL_SECONDS));
    }
}

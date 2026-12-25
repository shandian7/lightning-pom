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
package com.lightningpom.core.invite;

import static com.lightningpom.core.invite.CrossTenantInvite.InviteType;
import static com.lightningpom.core.invite.CrossTenantInvite.OfferedSide;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * One invite code's own arithmetic: how many times it may be redeemed, and whether it still may be.
 *
 * <p>The record is the whole rule - the store's conditional update reads what this says, so the boundaries a
 * redemption tests (expiry, revocation, the last use) are asserted here rather than trusted to a query.
 */
class CrossTenantInviteTest {

    private static final Instant CREATED = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant EXPIRES = Instant.parse("2026-12-08T00:00:00Z");

    private static CrossTenantInvite invite(int maxUses, int usedCount, Instant revokedAt) {
        return new CrossTenantInvite(
                UUID.randomUUID(),
                "hash",
                InviteType.GRANT,
                UUID.randomUUID(),
                "user-1",
                UUID.randomUUID(),
                OfferedSide.UPSTREAM,
                maxUses,
                usedCount,
                EXPIRES,
                revokedAt,
                CREATED);
    }

    @Test
    void usableWhileUnrevokedUnexpiredAndUnused() {
        assertTrue(invite(2, 0, null).usableAt(CREATED));
        assertTrue(invite(2, 1, null).usableAt(CREATED.plusSeconds(1)));
    }

    @Test
    void unusableOnceExpiredRevokedOrSpent() {
        assertFalse(invite(2, 0, null).usableAt(EXPIRES));
        assertFalse(invite(2, 0, null).usableAt(EXPIRES.plusSeconds(1)));
        assertFalse(invite(2, 0, CREATED.plusSeconds(1)).usableAt(CREATED.plusSeconds(2)));
        assertFalse(invite(1, 1, null).usableAt(CREATED));
    }

    @Test
    void refusesACountThatCannotBeRedeemedConsistently() {
        assertThrows(IllegalArgumentException.class, () -> invite(0, 0, null));
        assertThrows(IllegalArgumentException.class, () -> invite(2, 3, null));
        assertThrows(IllegalArgumentException.class, () -> invite(2, -1, null));
    }

    @Test
    void refusesARevocationThatPredatesTheInvitation() {
        assertThrows(IllegalArgumentException.class, () -> invite(2, 0, CREATED.minusSeconds(1)));
    }
}

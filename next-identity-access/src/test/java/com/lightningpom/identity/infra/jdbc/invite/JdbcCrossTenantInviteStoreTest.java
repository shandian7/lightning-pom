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
package com.lightningpom.identity.infra.jdbc.invite;

import static com.lightningpom.core.invite.CrossTenantInvite.InviteType;
import static com.lightningpom.core.invite.CrossTenantInvite.OfferedSide;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.invite.CrossTenantInvite;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcCrossTenantInviteStoreTest {

    private static final Instant NOW = Instant.parse("2026-12-07T00:00:00Z");
    private static final UUID ISSUER = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();

    @Test
    void roundTripsBothInviteShapesAndListsOnlyTheIssuer(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("invites.db"))) {
            JdbcCrossTenantInviteStore store = new JdbcCrossTenantInviteStore(fixture.jdbc());
            CrossTenantInvite grant = invite("hash-a", InviteType.GRANT, OfferedSide.UPSTREAM, NOW);
            CrossTenantInvite share = invite("hash-b", InviteType.TEMPLATE_SHARE, null, NOW.plusSeconds(1));
            store.create(grant);
            store.create(share);

            CrossTenantInvite found = store.findByTokenHash("hash-a").orElseThrow();
            assertEquals(grant.id(), found.id());
            assertEquals(InviteType.GRANT, found.inviteType());
            assertEquals(OfferedSide.UPSTREAM, found.offeredSide());
            assertEquals(2, store.countByIssuer(ISSUER));
            List<CrossTenantInvite> rows = store.listByIssuer(ISSUER, 10, 0);
            assertEquals(
                    List.of(share.id(), grant.id()),
                    rows.stream().map(CrossTenantInvite::id).toList());
            assertEquals(1, store.listByIssuer(ISSUER, 1, 0).size());
            assertEquals(0, store.countByIssuer(OTHER));
            assertTrue(store.findByTokenHash("missing").isEmpty());
            assertThrows(IllegalStateException.class, () -> store.create(grant));
        }
    }

    @Test
    void redemptionAndRevocationAreConditionalAndIssuerScoped(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("invite-claims.db"))) {
            JdbcCrossTenantInviteStore store = new JdbcCrossTenantInviteStore(fixture.jdbc());
            CrossTenantInvite invite = invite("hash-c", InviteType.GRANT, OfferedSide.DOWNSTREAM, NOW);
            store.create(invite);

            assertEquals(0, store.revoke(invite.id(), OTHER, NOW.plusSeconds(1)));
            assertEquals(1, store.redeem(invite.id(), OTHER, "receiver", NOW.plusSeconds(1)));
            assertEquals(0, store.redeem(invite.id(), OTHER, "receiver", NOW.plusSeconds(2)));
            assertEquals(1, store.revoke(invite.id(), ISSUER, NOW.plusSeconds(3)));
            assertEquals(0, store.revoke(invite.id(), ISSUER, NOW.plusSeconds(4)));
            assertEquals(0, store.redeem(invite.id(), OTHER, "receiver", NOW.plusSeconds(5)));

            CrossTenantInvite row = store.findByTokenHash("hash-c").orElseThrow();
            assertEquals(1, row.usedCount());
            assertEquals(NOW.plusSeconds(3), row.revokedAt());
        }
    }

    @Test
    void expiredCodesCannotBeRedeemed(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("invite-expiry.db"))) {
            JdbcCrossTenantInviteStore store = new JdbcCrossTenantInviteStore(fixture.jdbc());
            CrossTenantInvite invite = new CrossTenantInvite(
                    UUID.randomUUID(),
                    "hash-d",
                    InviteType.TEMPLATE_SHARE,
                    ISSUER,
                    "owner",
                    UUID.randomUUID(),
                    null,
                    3,
                    0,
                    NOW.plusSeconds(10),
                    null,
                    NOW);
            store.create(invite);

            assertEquals(0, store.redeem(invite.id(), OTHER, "receiver", NOW.plusSeconds(10)));
            assertFalse(store.findByTokenHash("hash-d").orElseThrow().usableAt(NOW.plusSeconds(10)));
        }
    }

    private static CrossTenantInvite invite(String hash, InviteType type, OfferedSide side, Instant createdAt) {
        return new CrossTenantInvite(
                UUID.randomUUID(),
                hash,
                type,
                ISSUER,
                "owner-1",
                UUID.randomUUID(),
                side,
                1,
                0,
                NOW.plusSeconds(3600),
                null,
                createdAt);
    }
}

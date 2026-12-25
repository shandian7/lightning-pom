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
package com.lightningpom.platform.infra.jdbc.script;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.script.ScriptTrigger;
import com.lightningpom.core.script.ScriptTriggerNameTakenException;
import com.lightningpom.core.script.ScriptTriggerTokens;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The public doors on the real engine. Four questions a map double cannot answer: the token digest is unique
 * across tenants, the name is unique only inside one script, the claim really is one conditional statement, and
 * the fixed parameter map survives the JSON column intact.
 */
class JdbcScriptTriggerStoreTest {

    private static final Instant BASE_INSTANT = Instant.parse("2026-11-18T12:00:00Z");

    private static ScriptTrigger trigger(
            UUID id, TenantId tenant, UUID scriptId, String name, String token, Instant now) {
        return new ScriptTrigger(
                id,
                tenant,
                scriptId,
                name,
                ScriptTriggerTokens.digest(token),
                ScriptTriggerTokens.prefix(token),
                AgentId.random(),
                Map.of("env", "prod", "tag", "2026-11-18"),
                60,
                null,
                null,
                null,
                now,
                "operator");
    }

    @Test
    void aTriggerRoundTripsIncludingTheFixedParameterMap(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("triggers.db"))) {
            JdbcScriptTriggerStore store = new JdbcScriptTriggerStore(fixture.jdbc());
            UUID scriptId = UUID.randomUUID();
            ScriptTrigger created =
                    trigger(UUID.randomUUID(), TenantId.STANDALONE, scriptId, "nightly", "st_abc123def", BASE_INSTANT);
            store.create(created);

            ScriptTrigger read =
                    store.find(TenantId.STANDALONE, scriptId, created.id()).orElseThrow();
            assertEquals(created, read);
            assertEquals(Map.of("env", "prod", "tag", "2026-11-18"), read.variables());
            assertEquals(
                    created,
                    store.findByTokenHash(ScriptTriggerTokens.digest("st_abc123def"))
                            .orElseThrow(),
                    "the public door resolves the row by the digest of the token it was given");
            assertEquals(
                    1,
                    store.page(TenantId.STANDALONE, scriptId, PageRequest.of(1, 20))
                            .total());
        }
    }

    @Test
    void oneNamePerScriptOnly(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("triggers.db"))) {
            JdbcScriptTriggerStore store = new JdbcScriptTriggerStore(fixture.jdbc());
            UUID scriptId = UUID.randomUUID();
            store.create(trigger(UUID.randomUUID(), TenantId.STANDALONE, scriptId, "same", "st_first", BASE_INSTANT));

            assertThrows(
                    ScriptTriggerNameTakenException.class,
                    () -> store.create(trigger(
                            UUID.randomUUID(), TenantId.STANDALONE, scriptId, "same", "st_second", BASE_INSTANT)),
                    "a second trigger with the same name under one script has to be refused by the engine");

            store.create(trigger(
                    UUID.randomUUID(), TenantId.STANDALONE, UUID.randomUUID(), "same", "st_third", BASE_INSTANT));
            assertTrue(
                    store.find(
                                    TenantId.STANDALONE,
                                    scriptId,
                                    store.page(TenantId.STANDALONE, scriptId, PageRequest.of(1, 20))
                                            .records()
                                            .getFirst()
                                            .id())
                            .isPresent(),
                    "the same name under a different script is a different door and must be accepted");
        }
    }

    @Test
    void oneDigestBelongsToOneTriggerOnlyAcrossTenants(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("triggers.db"))) {
            JdbcScriptTriggerStore store = new JdbcScriptTriggerStore(fixture.jdbc());
            String token = "st_collision";
            store.create(
                    trigger(UUID.randomUUID(), TenantId.STANDALONE, UUID.randomUUID(), "one", token, BASE_INSTANT));

            assertThrows(
                    ScriptTriggerNameTakenException.class,
                    () -> store.create(trigger(
                            UUID.randomUUID(),
                            new TenantId(UUID.randomUUID()),
                            UUID.randomUUID(),
                            "two",
                            token,
                            BASE_INSTANT)),
                    "the digest is the public address, so it cannot resolve to two rows in two tenants");
        }
    }

    @Test
    void theClaimSpendsOneWindowAndRefusesTheNextInsideIt(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("triggers.db"))) {
            JdbcScriptTriggerStore store = new JdbcScriptTriggerStore(fixture.jdbc());
            String token = "st_claim";
            ScriptTrigger created = new ScriptTrigger(
                    UUID.randomUUID(),
                    TenantId.STANDALONE,
                    UUID.randomUUID(),
                    "claim",
                    ScriptTriggerTokens.digest(token),
                    ScriptTriggerTokens.prefix(token),
                    AgentId.random(),
                    Map.of(),
                    60,
                    null,
                    null,
                    null,
                    BASE_INSTANT,
                    "operator");
            store.create(created);
            String digest = ScriptTriggerTokens.digest(token);

            assertTrue(store.claim(digest, BASE_INSTANT), "the first use has no previous window");
            assertFalse(store.claim(digest, BASE_INSTANT.plusSeconds(30)), "half the interval is still inside it");
            assertTrue(store.claim(digest, BASE_INSTANT.plusSeconds(60)), "the window elapsed at exactly the interval");
            assertFalse(
                    store.claim(digest, BASE_INSTANT.plusSeconds(90)), "and the new window started at the second use");
        }
    }

    @Test
    void aRevokedOrExpiredTriggerIsNeverClaimable(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("triggers.db"))) {
            JdbcScriptTriggerStore store = new JdbcScriptTriggerStore(fixture.jdbc());
            String revokedToken = "st_revoked";
            UUID revokedScript = UUID.randomUUID();
            ScriptTrigger revoked = trigger(
                    UUID.randomUUID(), TenantId.STANDALONE, revokedScript, "revoked", revokedToken, BASE_INSTANT);
            store.create(revoked);
            assertTrue(store.revoke(TenantId.STANDALONE, revokedScript, revoked.id(), BASE_INSTANT.plusSeconds(1)));
            assertFalse(
                    store.claim(ScriptTriggerTokens.digest(revokedToken), BASE_INSTANT.plusSeconds(120)),
                    "a closed door answers no claim, however long it has been idle");
            assertFalse(
                    store.revoke(TenantId.STANDALONE, revokedScript, revoked.id(), BASE_INSTANT.plusSeconds(2)),
                    "the second close reports that this call was not the one that closed it");

            String expiredToken = "st_expired";
            ScriptTrigger expired = new ScriptTrigger(
                    UUID.randomUUID(),
                    TenantId.STANDALONE,
                    UUID.randomUUID(),
                    "expired",
                    ScriptTriggerTokens.digest(expiredToken),
                    ScriptTriggerTokens.prefix(expiredToken),
                    AgentId.random(),
                    Map.of(),
                    0,
                    BASE_INSTANT.plusSeconds(10),
                    null,
                    null,
                    BASE_INSTANT,
                    "operator");
            store.create(expired);
            assertFalse(
                    store.claim(ScriptTriggerTokens.digest(expiredToken), BASE_INSTANT.plusSeconds(11)),
                    "the expiry is compared to the moment of the claim, not to the creation");
            assertTrue(
                    store.claim(ScriptTriggerTokens.digest(expiredToken), BASE_INSTANT.plusSeconds(9)),
                    "before the expiry the same row is claimable");
        }
    }

    @Test
    void anotherTenantCannotSeeOrCloseTheDoor(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("triggers.db"))) {
            JdbcScriptTriggerStore store = new JdbcScriptTriggerStore(fixture.jdbc());
            UUID scriptId = UUID.randomUUID();
            ScriptTrigger created =
                    trigger(UUID.randomUUID(), TenantId.STANDALONE, scriptId, "mine", "st_tenant", BASE_INSTANT);
            store.create(created);
            TenantId other = new TenantId(UUID.randomUUID());

            assertTrue(store.find(other, scriptId, created.id()).isEmpty());
            assertEquals(0, store.page(other, scriptId, PageRequest.of(1, 20)).total());
            assertFalse(store.revoke(other, scriptId, created.id(), BASE_INSTANT.plusSeconds(1)));
            assertTrue(
                    store.find(TenantId.STANDALONE, scriptId, created.id())
                                    .orElseThrow()
                                    .revokedAt()
                            == null,
                    "the refused cross-tenant revoke must not have written the row");
        }
    }
}

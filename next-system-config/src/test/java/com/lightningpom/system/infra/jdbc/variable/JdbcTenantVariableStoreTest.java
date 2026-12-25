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
package com.lightningpom.system.infra.jdbc.variable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.variable.TenantVariable;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;

/**
 * The variable table on the real engine. Four questions a map double cannot answer: a sealed row stores no
 * plaintext, a plaintext row carries no envelope, the name is unique per tenant, and a write replaces rather
 * than duplicates.
 */
class JdbcTenantVariableStoreTest {

    private static final Instant BASE_INSTANT = Instant.parse("2026-11-18T13:00:00Z");

    private static TenantVariable plain(TenantId tenant, String key, String value, Instant at) {
        return new TenantVariable(tenant, key, value, null, at, "owner", at, "owner");
    }

    private static TenantVariable sealed(TenantId tenant, String key, String ciphertext, Instant at) {
        return new TenantVariable(tenant, key, null, new SealedSecret(ciphertext, 1), at, "owner", at, "owner");
    }

    @Test
    void aPlaintextRowRoundTripsAndKeepsItsNameOrder(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("variables.db"))) {
            JdbcTenantVariableStore store = new JdbcTenantVariableStore(fixture.jdbc());
            store.save(plain(TenantId.STANDALONE, "ZONE", "eu-west", BASE_INSTANT));
            store.save(plain(TenantId.STANDALONE, "DB_HOST", "db.internal", BASE_INSTANT));

            assertEquals(
                    List.of("DB_HOST", "ZONE"),
                    store.listAll(TenantId.STANDALONE).stream()
                            .map(TenantVariable::key)
                            .toList(),
                    "the run path renders in a stable order, so two runs of one script look the same");
            TenantVariable read = store.find(TenantId.STANDALONE, "DB_HOST").orElseThrow();
            assertEquals("db.internal", read.plainValue());
            assertFalse(read.isSecret());
            assertEquals(BASE_INSTANT, read.createdAt());
            assertEquals(
                    2, store.page(TenantId.STANDALONE, PageRequest.of(1, 20)).total());
        }
    }

    @Test
    void aSealedRowStoresNoPlaintextAndCarriesItsKeyVersion(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("variables.db"))) {
            JdbcTenantVariableStore store = new JdbcTenantVariableStore(fixture.jdbc());
            store.save(sealed(TenantId.STANDALONE, "TOKEN", "v1:nonce:ciphertext", BASE_INSTANT));

            TenantVariable read = store.find(TenantId.STANDALONE, "TOKEN").orElseThrow();
            assertTrue(read.isSecret());
            assertEquals("v1:nonce:ciphertext", read.sealed().ciphertext());
            assertEquals(1, read.sealed().keyVersion());
            assertEquals(
                    null,
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT plain_value FROM tenant_variable WHERE var_key = 'TOKEN'", String.class),
                    "the sealed shape leaves the plaintext column null rather than storing a copy");
        }
    }

    @Test
    void theShapeCheckRefusesARowThatIsBothOrNeither(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("variables.db"))) {
            JdbcTenantVariableStore store = new JdbcTenantVariableStore(fixture.jdbc());
            store.save(plain(TenantId.STANDALONE, "OK", "value", BASE_INSTANT));

            assertThrows(
                    DataAccessException.class,
                    () -> fixture.jdbc()
                            .update("UPDATE tenant_variable SET sealed_value = 'x', key_version = 1"
                                    + " WHERE var_key = 'OK'"),
                    "the engine refuses a row that is both plaintext and sealed");
        }
    }

    @Test
    void aSecondWriteReplacesTheRowInsteadOfDuplicatingIt(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("variables.db"))) {
            JdbcTenantVariableStore store = new JdbcTenantVariableStore(fixture.jdbc());
            store.save(plain(TenantId.STANDALONE, "DB_HOST", "old", BASE_INSTANT));
            store.save(plain(TenantId.STANDALONE, "DB_HOST", "new", BASE_INSTANT.plusSeconds(60)));

            assertEquals(
                    "new",
                    store.find(TenantId.STANDALONE, "DB_HOST").orElseThrow().plainValue());
            assertEquals(
                    1, store.page(TenantId.STANDALONE, PageRequest.of(1, 20)).total());
        }
    }

    @Test
    void oneTenantCannotSeeOrRemoveAnothersVariable(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("variables.db"))) {
            JdbcTenantVariableStore store = new JdbcTenantVariableStore(fixture.jdbc());
            store.save(plain(TenantId.STANDALONE, "SHARED", "mine", BASE_INSTANT));
            TenantId other = new TenantId(UUID.randomUUID());

            assertTrue(store.find(other, "SHARED").isEmpty());
            assertEquals(0, store.page(other, PageRequest.of(1, 20)).total());
            assertTrue(store.listAll(other).isEmpty());
            assertFalse(store.delete(other, "SHARED"));
            assertTrue(store.find(TenantId.STANDALONE, "SHARED").isPresent());
        }
    }

    @Test
    void aNameOutsideThePlaceholderRuleNeverReachesTheRow(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("variables.db"))) {
            JdbcTenantVariableStore store = new JdbcTenantVariableStore(fixture.jdbc());
            assertThrows(
                    IllegalArgumentException.class,
                    () -> store.save(plain(TenantId.STANDALONE, "not a name", "x", BASE_INSTANT)));
            assertEquals(
                    0, store.page(TenantId.STANDALONE, PageRequest.of(1, 20)).total());
        }
    }
}

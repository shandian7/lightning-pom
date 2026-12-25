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
package com.lightningpom.platform.infra.jdbc.enroll;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.enroll.EnrollmentRecord;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcEnrollmentCodeStoreTest {

    private final TenantId tenant = TenantId.STANDALONE;
    private final Instant now = Instant.parse("2026-11-01T00:00:00Z");

    @Test
    void redeemIsSingleUseEvenWhenBothCallersHoldTheRightDigest(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("enroll.db"))) {
            JdbcEnrollmentCodeStore store = new JdbcEnrollmentCodeStore(fixture.jdbc());
            store.save(record("digest-aa", now.plusSeconds(300)));

            assertTrue(store.redeem("digest-aa", now).isPresent());
            assertTrue(store.redeem("digest-aa", now).isEmpty());
            assertTrue(store.find("digest-aa").orElseThrow().isRedeemed());
        }
    }

    @Test
    void expiredCodeCannotRedeem(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("enroll.db"))) {
            JdbcEnrollmentCodeStore store = new JdbcEnrollmentCodeStore(fixture.jdbc());
            store.save(record("digest-bb", now.plusSeconds(10)));

            assertTrue(store.redeem("digest-bb", now.plusSeconds(11)).isEmpty());
            assertFalse(store.find("digest-bb").orElseThrow().isRedeemed());
        }
    }

    /**
     * The property the tenant-scoped lookup used to claim, restated for a code looked up by digest: nobody gets
     * to choose the tenant. Redemption answers with the tenant the code was minted in, so a machine presenting a
     * code minted for tenant A lands in A whether it meant to or not.
     */
    @Test
    void aCodeResolvesToTheTenantThatMintedItAndToNoOther(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("enroll-tenant.db"))) {
            JdbcEnrollmentCodeStore store = new JdbcEnrollmentCodeStore(fixture.jdbc());
            store.save(record("digest-cc", now.plusSeconds(300)));

            assertEquals(
                    tenant,
                    store.redeem("digest-cc", now).orElseThrow().tenant(),
                    "the record decides the tenant; the caller never names one");
        }
    }

    /**
     * Digest-only lookup is only safe while one digest means one code. The table's key was (tenant, digest),
     * which let two tenants mint the same digest and would have made the lookup a coin toss, so V8 adds a unique
     * index on the digest. This is the assertion that says the index holds: a second tenant minting the same
     * digest fails at the insert rather than silently sharing a key with the first.
     */
    @Test
    void oneDigestBelongsToOneTenantOnly(@TempDir Path dir) {
        TenantId elsewhere = new TenantId(UUID.randomUUID());
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("enroll-clash.db"))) {
            JdbcEnrollmentCodeStore store = new JdbcEnrollmentCodeStore(fixture.jdbc());
            store.save(record("digest-shared", now.plusSeconds(300)));

            assertThrows(
                    IllegalStateException.class,
                    () -> store.save(new EnrollmentRecord(
                            "digest-shared", elsewhere, "web-evil", "admin", now.plusSeconds(300), null)),
                    "a second tenant minting the same digest must not make the lookup ambiguous");
            assertEquals(tenant, store.find("digest-shared").orElseThrow().tenant());
        }
    }

    /**
     * Digests and hashes are matched byte for byte. This documents why the MySQL schema pins those
     * columns to utf8mb4_bin: under a case-insensitive collation "abcdef" would redeem "AbCdEf".
     */
    @Test
    void digestComparisonIsCaseSensitive(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("enroll.db"))) {
            JdbcEnrollmentCodeStore store = new JdbcEnrollmentCodeStore(fixture.jdbc());
            store.save(record("AbCdEf", now.plusSeconds(300)));

            assertTrue(store.find("AbCdEf").isPresent());
            assertTrue(store.find("abcdef").isEmpty());
            assertTrue(store.redeem("abcdef", now).isEmpty());
        }
    }

    private EnrollmentRecord record(String digest, Instant expiresAt) {
        return new EnrollmentRecord(digest, TenantId.STANDALONE, "web-01", "admin", expiresAt, null);
    }
}

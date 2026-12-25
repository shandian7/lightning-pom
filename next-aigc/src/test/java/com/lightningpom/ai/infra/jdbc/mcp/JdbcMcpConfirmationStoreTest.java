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
package com.lightningpom.ai.infra.jdbc.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The single-use memory: a token id is accepted exactly once while it lives, refused afterwards, and an expired
 * record neither consumes nor survives the next issue's sweep.
 */
class JdbcMcpConfirmationStoreTest {

    private static final Instant NOW = Instant.parse("2026-12-09T12:00:00Z");

    @Test
    void aTokenIsAcceptedOnceAndThenRefused(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("confirm.db"))) {
            JdbcMcpConfirmationStore store = new JdbcMcpConfirmationStore(fixture.jdbc());

            assertTrue(store.remember("token-a", NOW.plusSeconds(120), NOW));
            assertTrue(store.consume("token-a", NOW), "the first presentation spends the token");
            assertFalse(store.consume("token-a", NOW), "the second presentation finds nothing to delete");
            assertFalse(store.consume("never-issued", NOW), "an unknown id is not spendable");
        }
    }

    @Test
    void anExpiredTokenNeitherConsumesNorSurvivesTheNextIssue(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("confirm-expiry.db"))) {
            JdbcMcpConfirmationStore store = new JdbcMcpConfirmationStore(fixture.jdbc());

            assertTrue(store.remember("expired", NOW.plusSeconds(30), NOW));
            assertFalse(
                    store.consume("expired", NOW.plusSeconds(60)),
                    "an expired token is already useless, and consuming it must not report success");

            assertTrue(store.remember("fresh", NOW.plusSeconds(300), NOW.plusSeconds(60)));
            assertEquals(
                    1,
                    fixture.jdbc().queryForObject("SELECT COUNT(*) FROM mcp_confirmation", Integer.class),
                    "issuing sweeps the expired record, so the table stays bounded by the TTL");
            assertTrue(store.consume("fresh", NOW.plusSeconds(60)));
        }
    }
}

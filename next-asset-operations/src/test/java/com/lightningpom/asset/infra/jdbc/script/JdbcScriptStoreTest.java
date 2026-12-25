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
package com.lightningpom.asset.infra.jdbc.script;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.script.Script;
import com.lightningpom.asset.core.script.ScriptNameTakenException;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;

/**
 * The script library on the real engine, asked about the three things a map double cannot answer: the unique
 * index really refuses a duplicate name, the optimistic update really compares the snapshot in SQL, and the
 * tenant really is in every WHERE.
 */
class JdbcScriptStoreTest {

    private static final Instant BASE_INSTANT = Instant.parse("2026-11-11T08:00:00Z");

    private static Script script(UUID id, TenantId tenant, String name, String body, Instant at) {
        return script(id, tenant, name, body, ScriptKind.SHELL, at);
    }

    private static Script script(UUID id, TenantId tenant, String name, String body, ScriptKind kind, Instant at) {
        return new Script(id, tenant, name, "", body, "", at, "operator", at, "operator", kind);
    }

    @Test
    void aScriptRoundTripsWithItsBodyIntact(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("scripts.db"))) {
            JdbcScriptStore store = new JdbcScriptStore(fixture.jdbc());
            UUID id = UUID.randomUUID();
            String body = "#!/bin/sh\necho 'hello'\n";
            store.create(script(id, TenantId.STANDALONE, "deploy", body, BASE_INSTANT));

            Script read = store.find(TenantId.STANDALONE, id).orElseThrow();
            assertEquals(body, read.body(), "the body is stored as written, not trimmed or rendered");
            assertEquals("deploy", read.name());
            assertEquals(BASE_INSTANT, read.createdAt());
            assertEquals(read, store.findByName(TenantId.STANDALONE, "deploy").orElseThrow());
        }
    }

    @Test
    void theKindRoundTripsAndTheEngineRefusesOneJavaCannotRead(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("scripts.db"))) {
            JdbcScriptStore store = new JdbcScriptStore(fixture.jdbc());
            UUID id = UUID.randomUUID();
            store.create(
                    script(id, TenantId.STANDALONE, "restart", "systemctl\nrestart", ScriptKind.ARGV, BASE_INSTANT));

            Script read = store.find(TenantId.STANDALONE, id).orElseThrow();
            assertEquals(ScriptKind.ARGV, read.kind());
            assertEquals("systemctl\nrestart", read.body(), "the argument lines are stored as written");

            assertThrows(
                    DataAccessException.class,
                    () -> fixture.jdbc().update("UPDATE script SET kind = 'BOGUS'"),
                    "the CHECK is the engine's answer, not a Java enum lookup");
        }
    }

    @Test
    void oneNamePerTenantOnly(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("scripts.db"))) {
            JdbcScriptStore store = new JdbcScriptStore(fixture.jdbc());
            store.create(script(UUID.randomUUID(), TenantId.STANDALONE, "same", "echo", BASE_INSTANT));

            assertThrows(
                    ScriptNameTakenException.class,
                    () -> store.create(script(UUID.randomUUID(), TenantId.STANDALONE, "same", "echo", BASE_INSTANT)));

            TenantId other = new TenantId(UUID.randomUUID());
            store.create(script(UUID.randomUUID(), other, "same", "echo", BASE_INSTANT));
            assertEquals(
                    1,
                    store.page(TenantId.STANDALONE, ResolvedScope.all(), "caller", null, PageRequest.of(1, 200))
                            .records()
                            .size(),
                    "another tenant may reuse the name");
            assertEquals(
                    1,
                    store.page(other, ResolvedScope.all(), "caller", null, PageRequest.of(1, 200))
                            .records()
                            .size());
        }
    }

    @Test
    void anUpdateThatLostTheRaceChangesNothing(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("scripts.db"))) {
            JdbcScriptStore store = new JdbcScriptStore(fixture.jdbc());
            UUID id = UUID.randomUUID();
            store.create(script(id, TenantId.STANDALONE, "s", "echo one", BASE_INSTANT));

            Script winner = script(id, TenantId.STANDALONE, "s", "echo two", BASE_INSTANT.plusSeconds(1));
            assertTrue(store.update(winner, BASE_INSTANT));

            Script loser = script(id, TenantId.STANDALONE, "s", "echo three", BASE_INSTANT.plusSeconds(2));
            assertFalse(
                    store.update(loser, BASE_INSTANT), "the snapshot no longer matches, so the write must not land");
            assertEquals(
                    "echo two",
                    store.find(TenantId.STANDALONE, id).orElseThrow().body());
        }
    }

    /**
     * The defect the revision column exists for, on the script side too: two edits prepared from the same read,
     * both stamped with the same millisecond, so the timestamp predicate alone could not tell them apart. Only
     * one may land now.
     */
    @Test
    void twoWritesPreparedFromTheSameMillisecondCannotBothLand(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("scripts.db"))) {
            JdbcScriptStore store = new JdbcScriptStore(fixture.jdbc());
            UUID id = UUID.randomUUID();
            store.create(script(id, TenantId.STANDALONE, "s", "echo one", BASE_INSTANT));

            Script winner = script(id, TenantId.STANDALONE, "s", "echo two", BASE_INSTANT);
            Script loser = script(id, TenantId.STANDALONE, "s", "echo three", BASE_INSTANT);

            assertTrue(store.update(winner, BASE_INSTANT), "the first of the two writes has no reason to lose");
            assertFalse(
                    store.update(loser, BASE_INSTANT),
                    "the second write was prepared from the same snapshot, so it must lose rather than"
                            + " silently overwrite the first");
            assertEquals(
                    "echo two",
                    store.find(TenantId.STANDALONE, id).orElseThrow().body());
            assertEquals(
                    1L,
                    fixture.jdbc()
                            .queryForObject("SELECT revision FROM script WHERE id = ?", Long.class, id.toString()),
                    "the one write that landed advanced the row's revision exactly once");
        }
    }

    @Test
    void readsAndWritesNeverCrossTenants(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("scripts.db"))) {
            JdbcScriptStore store = new JdbcScriptStore(fixture.jdbc());
            TenantId other = new TenantId(UUID.randomUUID());
            UUID id = UUID.randomUUID();
            store.create(script(id, TenantId.STANDALONE, "mine", "echo", BASE_INSTANT));

            assertTrue(store.find(other, id).isEmpty());
            assertTrue(store.findByName(other, "mine").isEmpty());
            assertFalse(store.delete(other, id));
            assertFalse(store.update(script(id, other, "stolen", "echo", BASE_INSTANT.plusSeconds(1)), BASE_INSTANT));
            assertEquals(
                    "mine", store.find(TenantId.STANDALONE, id).orElseThrow().name());
        }
    }

    @Test
    void deleteReportsWhetherThereWasAnythingToDelete(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("scripts.db"))) {
            JdbcScriptStore store = new JdbcScriptStore(fixture.jdbc());
            UUID id = UUID.randomUUID();
            store.create(script(id, TenantId.STANDALONE, "s", "echo", BASE_INSTANT));

            assertTrue(store.delete(TenantId.STANDALONE, id));
            assertFalse(store.delete(TenantId.STANDALONE, id));
            assertTrue(store.find(TenantId.STANDALONE, id).isEmpty());
        }
    }

    @Test
    void renamingOntoAnotherScriptsNameIsRefused(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("scripts.db"))) {
            JdbcScriptStore store = new JdbcScriptStore(fixture.jdbc());
            UUID first = UUID.randomUUID();
            UUID second = UUID.randomUUID();
            store.create(script(first, TenantId.STANDALONE, "a", "echo", BASE_INSTANT));
            store.create(script(second, TenantId.STANDALONE, "b", "echo", BASE_INSTANT));

            assertThrows(
                    ScriptNameTakenException.class,
                    () -> store.update(
                            script(second, TenantId.STANDALONE, "a", "echo", BASE_INSTANT.plusSeconds(1)),
                            BASE_INSTANT));
            assertEquals(
                    "b", store.find(TenantId.STANDALONE, second).orElseThrow().name());
        }
    }
}

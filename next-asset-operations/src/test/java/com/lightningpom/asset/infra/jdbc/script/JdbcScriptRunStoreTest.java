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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.core.script.ScriptRunStatus;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;

/**
 * The run history on the real engine: the append-only row round-trips, the tenant is in every WHERE, the
 * page is newest first, and the engine refuses a status outside the enum.
 *
 * <p>The status refusal is the one a map-shaped double cannot answer. SQLite does enforce CHECK even though
 * it ignores widths, so this is a real engine-side fact rather than a Java-side valueOf waiting to throw.
 */
class JdbcScriptRunStoreTest {

    private static final Instant BASE_INSTANT = Instant.parse("2026-11-11T12:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final UUID SCRIPT = UUID.randomUUID();
    private static final AgentId AGENT = AgentId.random();

    private static ScriptRun run(TenantId tenant, UUID scriptId, Instant at, Integer exit, ScriptRunStatus status) {
        return new ScriptRun(
                UUID.randomUUID(), tenant, scriptId, AGENT, UUID.randomUUID().toString(), "operator", at, exit, status);
    }

    @Test
    void aRunRoundTripsWithItsNullableExitCode(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runs.db"))) {
            JdbcScriptRunStore store = new JdbcScriptRunStore(fixture.jdbc());
            ScriptRun run = run(TENANT, SCRIPT, BASE_INSTANT, null, ScriptRunStatus.ABORTED);
            store.record(run);

            ScriptRun read = store.list(TENANT, SCRIPT, 10).getFirst();
            assertEquals(run.id(), read.id());
            assertEquals(SCRIPT, read.scriptId());
            assertEquals(AGENT, read.agentId());
            assertEquals(run.commandId(), read.commandId());
            assertEquals("operator", read.actor());
            assertEquals(BASE_INSTANT, read.startedAt());
            assertNull(read.exitCode(), "an aborted run has no exit code");
            assertEquals(ScriptRunStatus.ABORTED, read.status());
        }
    }

    @Test
    void readsNeverCrossTenants(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runs.db"))) {
            JdbcScriptRunStore store = new JdbcScriptRunStore(fixture.jdbc());
            store.record(run(TENANT, SCRIPT, BASE_INSTANT, 0, ScriptRunStatus.COMPLETED));

            TenantId other = new TenantId(UUID.randomUUID());
            assertEquals(0, store.list(other, SCRIPT, 10).size());
            assertEquals(1, store.list(TENANT, SCRIPT, 10).size());
            assertEquals(0, store.list(TENANT, UUID.randomUUID(), 10).size());
        }
    }

    @Test
    void onePageCarriesTheExactTotal(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runs.db"))) {
            JdbcScriptRunStore store = new JdbcScriptRunStore(fixture.jdbc());
            store.record(run(TENANT, SCRIPT, BASE_INSTANT, 0, ScriptRunStatus.COMPLETED));
            store.record(run(TENANT, SCRIPT, BASE_INSTANT.plusSeconds(1), 1, ScriptRunStatus.FAILED));
            store.record(run(TENANT, SCRIPT, BASE_INSTANT.plusSeconds(2), null, ScriptRunStatus.TIMED_OUT));

            var page = store.page(TENANT, SCRIPT, new PageRequest(1, 2));
            assertEquals(2, page.records().size());
            assertEquals(3, page.total());
            assertEquals(2, page.pages());
        }
    }

    @Test
    void theHistoryIsNewestFirstAndStopsAtTheLimit(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runs.db"))) {
            JdbcScriptRunStore store = new JdbcScriptRunStore(fixture.jdbc());
            store.record(run(TENANT, SCRIPT, BASE_INSTANT, 0, ScriptRunStatus.COMPLETED));
            store.record(run(TENANT, SCRIPT, BASE_INSTANT.plusSeconds(1), 1, ScriptRunStatus.FAILED));
            store.record(run(TENANT, SCRIPT, BASE_INSTANT.plusSeconds(2), null, ScriptRunStatus.TIMED_OUT));
            store.record(run(TENANT, UUID.randomUUID(), BASE_INSTANT.plusSeconds(3), 0, ScriptRunStatus.COMPLETED));

            List<ScriptRun> page = store.list(TENANT, SCRIPT, 2);

            assertEquals(2, page.size());
            assertEquals(BASE_INSTANT.plusSeconds(2), page.getFirst().startedAt());
            assertEquals(BASE_INSTANT.plusSeconds(1), page.get(1).startedAt());
            assertEquals(3, store.list(TENANT, SCRIPT, 10).size(), "another script's run is not in this page");
        }
    }

    @Test
    void theEngineRefusesAStatusOutsideTheEnum(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runs.db"))) {
            assertThrows(
                    DataAccessException.class,
                    () -> fixture.jdbc()
                            .update(
                                    "INSERT INTO script_run (tenant_id, id, script_id, agent_id, command_id, actor,"
                                            + " started_at_epoch_millis, exit_code, status) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                                    TENANT.toString(),
                                    UUID.randomUUID().toString(),
                                    SCRIPT.toString(),
                                    AGENT.toString(),
                                    UUID.randomUUID().toString(),
                                    "operator",
                                    BASE_INSTANT.toEpochMilli(),
                                    0,
                                    "BOGUS"));
            assertEquals(
                    0,
                    new JdbcScriptRunStore(fixture.jdbc())
                            .list(TENANT, SCRIPT, 10)
                            .size(),
                    "the refused row is not there");
        }
    }
}

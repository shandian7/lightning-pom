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
package com.lightningpom.asset.infra.jdbc.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.command.CommandRun;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The asynchronous run rows on the real engine: the terminal row round-trips, the queued-to-running write is
 * compare-and-set, and retention deletes only terminal rows older than the window.
 */
class JdbcCommandRunStoreTest {

    private static final Instant BASE_INSTANT = Instant.parse("2026-11-16T12:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId AGENT = AgentId.random();

    private static CommandRun queued(UUID id, Instant at) {
        return new CommandRun(
                id,
                TENANT,
                AGENT,
                "operator",
                "cmd-" + id,
                null,
                CommandRunStatus.QUEUED,
                null,
                null,
                null,
                0,
                null,
                0,
                false,
                false,
                at,
                null,
                null);
    }

    @Test
    void aTerminalRunRoundTripsWithItsDigests(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runs.db"))) {
            JdbcCommandRunStore store = new JdbcCommandRunStore(fixture.jdbc());
            UUID id = UUID.randomUUID();
            store.create(queued(id, BASE_INSTANT));
            assertTrue(store.markRunning(TENANT, id, BASE_INSTANT.plusSeconds(1)));
            assertFalse(store.markRunning(TENANT, id, BASE_INSTANT.plusSeconds(2)), "a second mark loses the race");
            assertTrue(store.finish(
                    TENANT,
                    id,
                    CommandRunStatus.SUCCEEDED,
                    null,
                    0,
                    "abc",
                    12,
                    "def",
                    0,
                    false,
                    false,
                    BASE_INSTANT.plusSeconds(2)));

            CommandRun read = store.find(TENANT, id).orElseThrow();
            assertEquals(CommandRunStatus.SUCCEEDED, read.status());
            assertEquals(0, read.exitCode());
            assertEquals("abc", read.stdoutSha256());
            assertEquals(12, read.stdoutBytes());
            assertEquals(BASE_INSTANT.plusSeconds(2), read.finishedAt());
        }
    }

    @Test
    void theExecutionProofARefusedRunReportedSurvivesTheRow(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("proof.db"))) {
            JdbcCommandRunStore store = new JdbcCommandRunStore(fixture.jdbc());
            UUID id = UUID.randomUUID();
            store.create(queued(id, BASE_INSTANT));
            store.markRunning(TENANT, id, BASE_INSTANT.plusSeconds(1));
            assertTrue(store.finish(
                    TENANT,
                    id,
                    CommandRunStatus.FAILED,
                    CommandRun.POLICY_REFUSED + "EXEC_PATH_OUTSIDE_ROOTS",
                    null,
                    null,
                    0,
                    null,
                    0,
                    false,
                    false,
                    "default",
                    "build",
                    "sub/dir",
                    List.of("PATH", "HOME", "PATH"),
                    "deadbeef".repeat(8),
                    "EXEC_PATH_OUTSIDE_ROOTS",
                    "workingDirectory",
                    BASE_INSTANT.plusSeconds(2)));

            CommandRun row = store.find(TENANT, id).orElseThrow();
            assertEquals("default", row.policyId(), "which rulebook decided");
            assertEquals("build", row.cwdRootId());
            assertEquals("sub/dir", row.cwdRelative());
            assertEquals(List.of("HOME", "PATH"), row.envNames(), "names come back sorted and deduplicated");
            assertEquals("deadbeef".repeat(8), row.envSha256());
            assertEquals("EXEC_PATH_OUTSIDE_ROOTS", row.refusalCode());
            assertEquals("workingDirectory", row.refusalField());
        }
    }

    @Test
    void aLostResultKeepsItsReason(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("lost.db"))) {
            JdbcCommandRunStore store = new JdbcCommandRunStore(fixture.jdbc());
            UUID id = UUID.randomUUID();
            store.create(queued(id, BASE_INSTANT));
            store.markRunning(TENANT, id, BASE_INSTANT.plusSeconds(1));
            store.finish(
                    TENANT,
                    id,
                    CommandRunStatus.FAILED,
                    CommandRun.RESULT_LOST,
                    null,
                    null,
                    0,
                    null,
                    0,
                    false,
                    false,
                    BASE_INSTANT.plusSeconds(2));

            CommandRun read = store.find(TENANT, id).orElseThrow();
            assertEquals(CommandRunStatus.FAILED, read.status());
            assertEquals(CommandRun.RESULT_LOST, read.failureReason());
            assertNull(read.stdoutSha256(), "a transport failure has no output digest");
        }
    }

    @Test
    void retentionRemovesOldTerminalRowsButNotQueuedOnes(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("retention.db"))) {
            JdbcCommandRunStore store = new JdbcCommandRunStore(fixture.jdbc());
            UUID old = UUID.randomUUID();
            UUID fresh = UUID.randomUUID();
            UUID queued = UUID.randomUUID();
            store.create(queued(old, BASE_INSTANT));
            store.finish(
                    TENANT,
                    old,
                    CommandRunStatus.SUCCEEDED,
                    null,
                    0,
                    "a",
                    1,
                    "b",
                    0,
                    false,
                    false,
                    BASE_INSTANT.plusSeconds(1));
            store.create(queued(fresh, BASE_INSTANT));
            store.finish(
                    TENANT,
                    fresh,
                    CommandRunStatus.SUCCEEDED,
                    null,
                    0,
                    "a",
                    1,
                    "b",
                    0,
                    false,
                    false,
                    BASE_INSTANT.plusSeconds(8 * 24 * 60 * 60));
            store.create(queued(queued, BASE_INSTANT));

            int removed = store.collect(TENANT, BASE_INSTANT.plusSeconds(7 * 24 * 60 * 60));

            assertEquals(1, removed);
            assertTrue(store.find(TENANT, old).isEmpty());
            assertTrue(store.find(TENANT, fresh).isPresent());
            assertTrue(store.find(TENANT, queued).isPresent(), "a queued row is not history yet");
        }
    }
}

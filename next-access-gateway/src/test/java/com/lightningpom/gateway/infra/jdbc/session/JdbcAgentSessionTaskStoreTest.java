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
package com.lightningpom.gateway.infra.jdbc.session;

import static com.lightningpom.core.port.AgentSessionTaskStore.FailureKind;
import static com.lightningpom.core.port.AgentSessionTaskStore.NewTask;
import static com.lightningpom.core.port.AgentSessionTaskStore.State;
import static com.lightningpom.core.port.AgentSessionTaskStore.Task;
import static com.lightningpom.core.port.AgentSessionTaskStore.Type;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.port.AgentSessionTaskStore;
import com.lightningpom.gateway.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcAgentSessionTaskStoreTest {

    private static final Instant NOW = Instant.parse("2026-11-25T00:00:00Z");
    private static final SealedSecret PAYLOAD = new SealedSecret("v1:sealed", 1);

    @Test
    void aTaskIsClaimedOnceCompletedAndAcknowledged(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("task.db"))) {
            AgentSessionTaskStore store = new JdbcAgentSessionTaskStore(fixture.jdbc());
            UUID id = enqueue(store, NOW);

            assertEquals(1, store.dueForOwner("owner-b", NOW, 10).size());
            assertTrue(store.claim(id, "owner-b", NOW, NOW.plusSeconds(30)));
            assertFalse(store.claim(id, "owner-b", NOW, NOW.plusSeconds(30)));
            assertTrue(store.renewLease(id, "owner-b", NOW.plusSeconds(60)));
            assertFalse(
                    store.renewLease(id, "owner-c", NOW.plusSeconds(60)),
                    "a heartbeat from a worker that never claimed the task is ignored");
            assertTrue(store.succeed(id, "owner-b", PAYLOAD, NOW.plusSeconds(1)));

            assertEquals(State.SUCCEEDED, store.find(id).orElseThrow().state());
            assertEquals(1, store.terminalForOrigin("owner-a", 10).size());
            store.acknowledge(id);
            assertTrue(store.find(id).isEmpty());
        }
    }

    @Test
    void pendingAndLeasedExpiryHaveDifferentMeaningsAndTerminalRowsCanBeSwept(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("expiry.db"))) {
            AgentSessionTaskStore store = new JdbcAgentSessionTaskStore(fixture.jdbc());
            UUID pending = enqueue(store, NOW);
            UUID leased = enqueue(store, NOW);
            assertTrue(store.claim(leased, "owner-b", NOW, NOW.plusSeconds(1)));

            assertEquals(2, store.expire(NOW.plusSeconds(2)));
            assertEquals(
                    FailureKind.AGENT_UNREACHABLE,
                    store.find(pending).orElseThrow().failure());
            assertEquals(
                    FailureKind.RESULT_LOST, store.find(leased).orElseThrow().failure());
            assertTrue(
                    store.dueForOwner("owner-b", NOW.plusSeconds(2), 10).isEmpty(),
                    "an expired LEASED task was replayed instead of being failed as RESULT_LOST");
            assertEquals(2, store.sweep(NOW.plusSeconds(3)));
            assertTrue(store.find(pending).isEmpty());
            assertTrue(store.find(leased).isEmpty());
        }
    }

    /**
     * The machine's own answer rides in the sealed result columns when it refused, while a plain failure keeps
     * them empty; both transitions are one-way and only a PENDING row can still be cancelled.
     */
    @Test
    void failuresCarryTheirDetailOrNoneAndOnlyPendingTasksCanBeCancelled(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("fail.db"))) {
            AgentSessionTaskStore store = new JdbcAgentSessionTaskStore(fixture.jdbc());
            UUID plain = enqueue(store, NOW);
            UUID detailed = enqueue(store, NOW);
            UUID delegated = enqueue(store, NOW);
            UUID cancellable = enqueue(store, NOW);
            assertTrue(store.claim(plain, "owner-b", NOW, NOW.plusSeconds(30)));
            assertTrue(store.claim(detailed, "owner-b", NOW, NOW.plusSeconds(30)));
            assertTrue(store.claim(delegated, "owner-b", NOW, NOW.plusSeconds(30)));

            assertTrue(store.fail(plain, "owner-b", FailureKind.AGENT_UNREACHABLE, NOW.plusSeconds(1)));
            Task failed = store.find(plain).orElseThrow();
            assertEquals(State.FAILED, failed.state());
            assertEquals(FailureKind.AGENT_UNREACHABLE, failed.failure());
            assertNull(failed.result(), "a failure without detail leaves the result columns empty");

            assertTrue(store.fail(detailed, "owner-b", FailureKind.REFUSED, PAYLOAD, NOW.plusSeconds(1)));
            Task refused = store.find(detailed).orElseThrow();
            assertEquals(FailureKind.REFUSED, refused.failure());
            assertEquals("v1:sealed", refused.result().ciphertext(), "the refusal carries the machine's answer");

            assertTrue(
                    store.fail(delegated, "owner-b", FailureKind.COMMAND_TIMED_OUT, null, NOW.plusSeconds(1)),
                    "an explicit absent detail takes the same path as none at all");
            assertNull(store.find(delegated).orElseThrow().result());

            assertFalse(
                    store.fail(plain, "owner-b", FailureKind.RESULT_LOST, NOW.plusSeconds(2)),
                    "a terminal row does not transition twice");
            assertTrue(store.cancelIfPending(cancellable, NOW));
            assertEquals(State.CANCELLED, store.find(cancellable).orElseThrow().state());
            assertFalse(store.cancelIfPending(plain, NOW), "a FAILED row is no longer cancellable");
        }
    }

    private static UUID enqueue(AgentSessionTaskStore store, Instant now) {
        UUID id = UUID.randomUUID();
        return store.enqueue(new NewTask(
                id,
                TenantId.STANDALONE,
                AgentId.random(),
                Type.DISPATCH,
                "owner-a",
                "owner-b",
                "session-1",
                1,
                100,
                PAYLOAD,
                now,
                now));
    }
}

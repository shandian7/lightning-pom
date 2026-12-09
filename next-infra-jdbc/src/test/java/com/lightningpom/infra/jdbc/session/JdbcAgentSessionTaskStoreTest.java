package com.lightningpom.infra.jdbc.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.port.AgentSessionTaskStore;
import com.lightningpom.core.port.AgentSessionTaskStore.FailureKind;
import com.lightningpom.core.port.AgentSessionTaskStore.NewTask;
import com.lightningpom.core.port.AgentSessionTaskStore.State;
import com.lightningpom.core.port.AgentSessionTaskStore.Type;
import com.lightningpom.infra.jdbc.SqliteFixture;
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

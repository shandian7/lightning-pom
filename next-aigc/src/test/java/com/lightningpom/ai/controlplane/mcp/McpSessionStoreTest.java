package com.lightningpom.ai.controlplane.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class McpSessionStoreTest {

    private static final TenantId TENANT = new TenantId(java.util.UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");

    @Test
    void aSessionIsBoundToItsTenantAndClientAndExpires() {
        McpSessionStore store = new McpSessionStore();
        String id = store.create(TENANT, "cursor", NOW);

        assertTrue(store.find(id, TENANT, "cursor", NOW).isPresent());
        assertTrue(store.find(id, TENANT, "other", NOW).isEmpty());
        assertTrue(store.find(id, new TenantId(java.util.UUID.randomUUID()), "cursor", NOW)
                .isEmpty());
        assertTrue(store.find(id, TENANT, "cursor", NOW.plus(McpSessionStore.LIFETIME))
                .isEmpty());
    }

    @Test
    void removingASessionMakesItUnusable() {
        McpSessionStore store = new McpSessionStore();
        String id = store.create(TENANT, "cursor", NOW);

        store.remove(id);

        assertTrue(store.find(id, TENANT, "cursor", NOW).isEmpty());
        assertEquals(0, store.size());
    }

    @Test
    void creatingASessionPurgesExpiredOnes() {
        McpSessionStore store = new McpSessionStore();
        store.create(TENANT, "old", NOW);

        store.create(TENANT, "new", NOW.plus(McpSessionStore.LIFETIME));

        assertEquals(1, store.size());
    }
}

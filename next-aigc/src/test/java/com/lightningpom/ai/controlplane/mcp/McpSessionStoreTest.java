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

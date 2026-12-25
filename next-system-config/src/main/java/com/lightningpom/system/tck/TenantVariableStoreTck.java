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
package com.lightningpom.system.tck;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.variable.TenantVariable;
import com.lightningpom.core.variable.TenantVariableStore;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Conformance suite every {@link TenantVariableStore} implementation has to pass. The set is the merge a run
 * performs and the console reads, so the two deliveries must agree on the replace-keeps-createdAt rule, the
 * name ordering the run path relies on, the delete-once semantics, and tenant isolation.
 */
public abstract class TenantVariableStoreTck {

    protected static final Instant BASE_INSTANT = Instant.parse("2026-11-20T00:00:00Z");
    protected static final TenantId TENANT = TenantId.STANDALONE;
    protected static final TenantId OTHER = new TenantId(UUID.randomUUID());

    protected abstract TenantVariableStore freshStore();

    private static TenantVariable plain(TenantId tenant, String key, String value, Instant at) {
        return new TenantVariable(tenant, key, value, null, at, "owner", at, "owner");
    }

    @Test
    void saveThenFindAndListRoundTrip() {
        TenantVariableStore store = freshStore();
        store.save(plain(TENANT, "REGION", "edge", BASE_INSTANT));

        assertEquals("edge", store.find(TENANT, "REGION").orElseThrow().plainValue());
        assertEquals(
                List.of("REGION"),
                store.listAll(TENANT).stream().map(TenantVariable::key).toList());
        assertEquals(1, store.page(TENANT, PageRequest.of(1, 20)).total());
    }

    @Test
    void replaceKeepsTheOriginalCreatedAt() {
        TenantVariableStore store = freshStore();
        store.save(plain(TENANT, "REGION", "edge", BASE_INSTANT));
        store.save(plain(TENANT, "REGION", "core", BASE_INSTANT.plusSeconds(60)));

        TenantVariable replaced = store.find(TENANT, "REGION").orElseThrow();
        assertEquals("core", replaced.plainValue());
        assertEquals(BASE_INSTANT, replaced.createdAt(), "a replace is not a new row");
        assertEquals(BASE_INSTANT.plusSeconds(60), replaced.updatedAt());
        assertEquals(1, store.listAll(TENANT).size(), "the replace did not add a second row");
    }

    @Test
    void listAllIsOrderedByNameSoTwoRunsRenderIdentically() {
        TenantVariableStore store = freshStore();
        store.save(plain(TENANT, "ZULU", "z", BASE_INSTANT));
        store.save(plain(TENANT, "ALPHA", "a", BASE_INSTANT));
        store.save(plain(TENANT, "MIKE", "m", BASE_INSTANT));

        assertEquals(
                List.of("ALPHA", "MIKE", "ZULU"),
                store.listAll(TENANT).stream().map(TenantVariable::key).toList());
    }

    @Test
    void deleteIsTrueOnceThenFalse() {
        TenantVariableStore store = freshStore();
        store.save(plain(TENANT, "REGION", "edge", BASE_INSTANT));
        assertTrue(store.delete(TENANT, "REGION"));
        assertFalse(store.delete(TENANT, "REGION"));
        assertTrue(store.find(TENANT, "REGION").isEmpty());
    }

    @Test
    void oneTenantsVariablesAreInvisibleToAnother() {
        TenantVariableStore store = freshStore();
        store.save(plain(TENANT, "REGION", "mine", BASE_INSTANT));
        store.save(plain(OTHER, "REGION", "theirs", BASE_INSTANT));

        assertEquals("mine", store.find(TENANT, "REGION").orElseThrow().plainValue());
        assertEquals("theirs", store.find(OTHER, "REGION").orElseThrow().plainValue());
        // Deleting under one tenant leaves the other's same-named row alone.
        assertTrue(store.delete(TENANT, "REGION"));
        assertTrue(store.find(OTHER, "REGION").isPresent());
    }
}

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
package com.lightningpom.identity.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.SessionRegistry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * An in-memory registry for use-case tests. It records the calls a use case made, which is the thing those
 * tests are about: whether a role change asked for an eviction and in which scope, not how JDBC spells it.
 */
final class RecordingSessionRegistry implements SessionRegistry {

    private final Map<String, Row> rows = new LinkedHashMap<>();
    final List<String> calls = new ArrayList<>();

    @Override
    public void register(UUID id, UUID userId, TenantId tenant, String digest, Instant now) {
        calls.add("register " + userId + " " + tenant);
        rows.put(digest, new Row(id, userId, tenant, now, now));
    }

    @Override
    public boolean isLive(String digest) {
        calls.add("isLive");
        return rows.containsKey(digest);
    }

    @Override
    public void touch(String digest, Instant now) {
        calls.add("touch");
        Row row = rows.get(digest);
        if (row != null) {
            rows.put(digest, new Row(row.id, row.userId, row.tenant, row.createdAt, now));
        }
    }

    @Override
    public void move(String digest, TenantId tenant, Instant now) {
        calls.add("move " + tenant);
        Row row = rows.get(digest);
        if (row != null) {
            rows.put(digest, new Row(row.id, row.userId, tenant, row.createdAt, now));
        }
    }

    @Override
    public void remove(String digest) {
        calls.add("remove");
        rows.remove(digest);
    }

    @Override
    public int removeInTenant(UUID sessionId, TenantId tenant) {
        calls.add("removeInTenant " + sessionId + " " + tenant);
        return rows.entrySet()
                        .removeIf(entry -> entry.getValue().id.equals(sessionId)
                                && entry.getValue().tenant.equals(tenant))
                ? 1
                : 0;
    }

    @Override
    public int revokeAll(UUID userId) {
        calls.add("revokeAll " + userId);
        int before = rows.size();
        rows.entrySet().removeIf(entry -> entry.getValue().userId.equals(userId));
        return before - rows.size();
    }

    @Override
    public int revokeAllExcept(UUID userId, String digest) {
        calls.add("revokeAllExcept " + userId);
        int before = rows.size();
        rows.entrySet()
                .removeIf(entry -> entry.getValue().userId.equals(userId)
                        && !entry.getKey().equals(digest));
        return before - rows.size();
    }

    @Override
    public int revokeInTenant(UUID userId, TenantId tenant) {
        calls.add("revokeInTenant " + userId + " " + tenant);
        int before = rows.size();
        rows.entrySet()
                .removeIf(entry -> entry.getValue().userId.equals(userId)
                        && entry.getValue().tenant.equals(tenant));
        return before - rows.size();
    }

    @Override
    public int revokeTenant(TenantId tenant) {
        calls.add("revokeTenant " + tenant);
        int before = rows.size();
        rows.entrySet().removeIf(entry -> entry.getValue().tenant.equals(tenant));
        return before - rows.size();
    }

    @Override
    public List<Session> listInTenant(TenantId tenant, Instant activeSince) {
        calls.add("listInTenant " + tenant);
        return rows.values().stream()
                .filter(row -> row.tenant.equals(tenant) && !row.lastSeen.isBefore(activeSince))
                .map(row -> new Session(row.id, row.userId, row.userId.toString(), null, row.createdAt, row.lastSeen))
                .toList();
    }

    @Override
    public int deleteStale(Instant before) {
        calls.add("deleteStale");
        int size = rows.size();
        rows.entrySet().removeIf(entry -> entry.getValue().lastSeen.isBefore(before));
        return size - rows.size();
    }

    boolean hasRow(String digest) {
        return rows.containsKey(digest);
    }

    private record Row(UUID id, UUID userId, TenantId tenant, Instant createdAt, Instant lastSeen) {}
}

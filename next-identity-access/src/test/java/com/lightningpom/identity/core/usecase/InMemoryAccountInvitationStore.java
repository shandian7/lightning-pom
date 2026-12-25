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
import com.lightningpom.core.identity.AccountInvitationStore;
import com.lightningpom.core.identity.InvitationRecord;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.page.PageSlices;
import com.lightningpom.core.security.ResolvedScope;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An invitation table small enough to reason about. It keeps the one guarantee the use cases depend on -
 * {@code redeem} succeeds once - and records nothing else, because the statements themselves are measured
 * against a real engine in {@code JdbcAccountInvitationStoreTest}.
 */
final class InMemoryAccountInvitationStore implements AccountInvitationStore {

    /** Concurrent because the acceptance race is one of the things these tests exercise. */
    private final Map<UUID, InvitationRecord> rows = new ConcurrentHashMap<>();

    @Override
    public void save(InvitationRecord record) {
        rows.put(record.id(), record);
    }

    @Override
    public Optional<InvitationRecord> find(String digest) {
        return rows.values().stream()
                .filter(record -> record.digest().equals(digest))
                .findFirst();
    }

    @Override
    public Optional<InvitationRecord> findById(UUID id, TenantId tenant) {
        InvitationRecord record = rows.get(id);
        return record != null && record.tenant().equals(tenant) ? Optional.of(record) : Optional.empty();
    }

    @Override
    public PageResult<InvitationRecord> pageInTenant(
            TenantId tenant, ResolvedScope scope, String callerId, PageRequest request) {
        return PageSlices.of(
                listInTenant(tenant), record -> scope.allows(record.id(), record.createdBy(), callerId), request);
    }

    /** Not a port method: this is the double's own list, the one {@link #pageInTenant} slices. */
    public List<InvitationRecord> listInTenant(TenantId tenant) {
        List<InvitationRecord> out = new ArrayList<>();
        rows.values().stream()
                .filter(record -> record.tenant().equals(tenant))
                .filter(record -> record.acceptedAt() == null && record.revokedAt() == null)
                .sorted((a, b) -> b.createdAt().compareTo(a.createdAt()))
                .forEach(out::add);
        return out;
    }

    @Override
    public int revoke(UUID id, TenantId tenant, Instant now) {
        InvitationRecord record = rows.get(id);
        if (record == null
                || !record.tenant().equals(tenant)
                || record.acceptedAt() != null
                || record.revokedAt() != null) {
            return 0;
        }
        rows.put(id, with(record, record.acceptedAt(), now));
        return 1;
    }

    @Override
    public int redeem(UUID id, String digest, Instant now) {
        AtomicInteger claimed = new AtomicInteger();
        // compute is the stand-in for the conditional UPDATE: the decision and the write are one step, so two
        // acceptors cannot both read "usable" and both write.
        rows.compute(id, (key, record) -> {
            if (record == null || !record.digest().equals(digest) || !record.usable(now)) {
                return record;
            }
            claimed.set(1);
            return with(record, now, record.revokedAt());
        });
        return claimed.get();
    }

    /** Forces a row into a state the accepting path has to refuse. */
    void forceState(UUID id, Instant acceptedAt, Instant revokedAt) {
        InvitationRecord record = rows.get(id);
        rows.put(id, with(record, acceptedAt, revokedAt));
    }

    Optional<InvitationRecord> byId(UUID id) {
        return Optional.ofNullable(rows.get(id));
    }

    private static InvitationRecord with(InvitationRecord record, Instant acceptedAt, Instant revokedAt) {
        return new InvitationRecord(
                record.id(),
                record.digest(),
                record.tenant(),
                record.loginName(),
                record.displayName(),
                record.roles(),
                record.createdBy(),
                record.createdAt(),
                record.expiresAt(),
                acceptedAt,
                revokedAt);
    }
}

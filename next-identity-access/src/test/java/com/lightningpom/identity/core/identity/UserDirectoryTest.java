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
package com.lightningpom.identity.core.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The directory's two promises: a page of ids becomes one read with a readable name each, and an id that has
 * no account - including one that is not a uuid at all, which a stored row from an older shape can be - is
 * absence rather than a failure. A view that turned "no account" into a 500 would take the whole list down
 * over one legacy row.
 */
class UserDirectoryTest {

    private static final Instant AT = Instant.parse("2026-11-18T08:00:00Z");

    @Test
    void resolvesADisplayNameWhenOneIsSetAndFallsBackToTheLoginNameWhenNoneDoes() {
        UUID named = UUID.randomUUID();
        UUID unnamed = UUID.randomUUID();
        RecordingStore store = new RecordingStore();
        store.add(UserAccount.local(named, "alice", "Alice Adams", "hash", AT));
        store.add(UserAccount.local(unnamed, "bob", null, "hash", AT));

        UserDirectory directory = new UserDirectory(store);
        Map<String, String> names = directory.namesOf(List.of(named.toString(), unnamed.toString()));

        assertEquals("Alice Adams", names.get(named.toString()));
        assertEquals("bob", names.get(unnamed.toString()));
        assertEquals(1, store.batchReads);
    }

    @Test
    void leavesAnIdWithNoAccountAbsentRatherThanInventingAName() {
        UUID present = UUID.randomUUID();
        UUID absent = UUID.randomUUID();
        RecordingStore store = new RecordingStore();
        store.add(UserAccount.local(present, "alice", null, "hash", AT));

        UserDirectory directory = new UserDirectory(store);
        Map<String, String> names =
                directory.namesOf(List.of(present.toString(), absent.toString(), "not-a-uuid", "  "));

        assertEquals(Set.of(present.toString()), names.keySet());
        assertNull(directory.nameOf(absent.toString()));
        assertNull(directory.nameOf("not-a-uuid"));
        assertTrue(directory.namesOf(List.of()).isEmpty());
    }

    /** One read for the whole page; everything else a real deployment needs is out of this test's way. */
    private static final class RecordingStore implements UserStore {

        private final Map<UUID, UserAccount> accounts = new LinkedHashMap<>();
        private int batchReads;

        void add(UserAccount account) {
            accounts.put(account.id(), account);
        }

        @Override
        public Map<UUID, UserAccount> findByIds(List<UUID> ids) {
            batchReads += 1;
            Map<UUID, UserAccount> found = new LinkedHashMap<>();
            for (UUID id : ids) {
                UserAccount account = accounts.get(id);
                if (account != null) {
                    found.put(id, account);
                }
            }
            return Map.copyOf(found);
        }

        @Override
        public Optional<UserAccount> findById(UUID id) {
            return Optional.ofNullable(accounts.get(id));
        }

        @Override
        public void save(UserAccount account, TenantId homeTenant, Set<Role> roles, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<UserAccount> findByLogin(String loginName) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Set<Role> rolesOf(UUID userId, TenantId tenant) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void addMembership(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int removeRolesUnlessLastOwner(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<Membership> membershipsOf(UUID userId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<TenantMember> membersIn(TenantId tenant) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void updatePassword(UUID userId, String passwordHash, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void updatePasswordRequiringRotation(UUID userId, String passwordHash, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int suspendUnlessLastActiveOwner(UUID userId, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void reinstate(UUID userId, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean hasAnyUser() {
            return !accounts.isEmpty();
        }
    }
}

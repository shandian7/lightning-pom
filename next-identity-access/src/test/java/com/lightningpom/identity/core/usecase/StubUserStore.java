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
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The smallest store the invitation use cases need: names in, accounts out. Everything a real deployment cares
 * about but these refusals do not - roles, suspension, the last-owner guard - is deliberately absent so a test
 * cannot pass by exercising a rule that is not under test.
 */
final class StubUserStore implements UserStore {

    private final List<UserAccount> accounts = new ArrayList<>();
    private final Map<UUID, Map<TenantId, Set<Role>>> grants = new HashMap<>();

    UUID add(String loginName, String passwordHash) {
        UUID id = UUID.randomUUID();
        accounts.add(new UserAccount(
                id,
                loginName,
                loginName,
                passwordHash,
                UserAccount.Origin.LOCAL,
                UserAccount.Status.ACTIVE,
                false,
                Instant.EPOCH));
        return id;
    }

    Optional<UserAccount> account(UUID id) {
        return accounts.stream().filter(account -> account.id().equals(id)).findFirst();
    }

    Set<Role> grantedTo(UUID id, TenantId tenant) {
        return grants.getOrDefault(id, Map.of()).getOrDefault(tenant, Set.of());
    }

    void grant(UUID id, TenantId tenant, Set<Role> roles) {
        grants.computeIfAbsent(id, key -> new HashMap<>()).put(tenant, roles);
    }

    void disable(UUID id) {
        for (int index = 0; index < accounts.size(); index++) {
            UserAccount account = accounts.get(index);
            if (!account.id().equals(id)) {
                continue;
            }
            accounts.set(
                    index,
                    new UserAccount(
                            account.id(),
                            account.loginName(),
                            account.displayName(),
                            account.passwordHash(),
                            account.origin(),
                            UserAccount.Status.DISABLED,
                            account.passwordChangeRequired(),
                            account.createdAt()));
            return;
        }
    }

    @Override
    public void save(UserAccount account, TenantId homeTenant, Set<Role> roles, Instant at) {
        accounts.add(account);
        grants.computeIfAbsent(account.id(), key -> new HashMap<>()).put(homeTenant, roles);
    }

    @Override
    public Optional<UserAccount> findByLogin(String loginName) {
        return accounts.stream()
                .filter(account -> account.loginName().equals(loginName))
                .findFirst();
    }

    @Override
    public Optional<UserAccount> findById(UUID id) {
        return account(id);
    }

    @Override
    public Set<Role> rolesOf(UUID userId, TenantId tenant) {
        return grantedTo(userId, tenant);
    }

    @Override
    public List<TenantMember> membersIn(TenantId tenant) {
        throw new UnsupportedOperationException("not what these tests are about");
    }

    @Override
    public void addMembership(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
        throw new UnsupportedOperationException("not what these tests are about");
    }

    @Override
    public int removeRolesUnlessLastOwner(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
        throw new UnsupportedOperationException("not what these tests are about");
    }

    @Override
    public List<Membership> membershipsOf(UUID userId) {
        throw new UnsupportedOperationException("not what these tests are about");
    }

    @Override
    public void updatePassword(UUID userId, String passwordHash, Instant at) {
        throw new UnsupportedOperationException("not what these tests are about");
    }

    @Override
    public void updatePasswordRequiringRotation(UUID userId, String passwordHash, Instant at) {
        throw new UnsupportedOperationException("not what these tests are about");
    }

    @Override
    public int suspendUnlessLastActiveOwner(UUID userId, Instant at) {
        throw new UnsupportedOperationException("not what these tests are about");
    }

    @Override
    public void reinstate(UUID userId, Instant at) {
        throw new UnsupportedOperationException("not what these tests are about");
    }

    @Override
    public boolean hasAnyUser() {
        return !accounts.isEmpty();
    }
}

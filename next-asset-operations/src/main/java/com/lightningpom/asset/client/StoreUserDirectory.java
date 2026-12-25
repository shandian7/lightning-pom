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
package com.lightningpom.asset.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.Role;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The directory answered from this control plane's own account store.
 *
 * <p>The account table is part of the shared kernel, so this module can read it directly rather than
 * calling the identity service for a name it already has: the read is one statement for a whole page, and a
 * remote hop per page would buy nothing.
 */
public final class StoreUserDirectory implements UserDirectory {

    private final UserStore users;

    public StoreUserDirectory(UserStore users) {
        this.users = Objects.requireNonNull(users);
    }

    @Override
    public String nameOf(String userId) {
        if (userId == null || userId.isBlank()) {
            return null;
        }
        UUID id = parse(userId);
        if (id == null) {
            return null;
        }
        return users.findById(id).map(StoreUserDirectory::readable).orElse(null);
    }

    @Override
    public Map<String, String> namesOf(Collection<String> userIds) {
        Objects.requireNonNull(userIds, "userIds");
        List<UUID> ids = userIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .map(StoreUserDirectory::parse)
                .filter(Objects::nonNull)
                .toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<String, String> names = new HashMap<>();
        users.findByIds(ids).forEach((id, account) -> names.put(id.toString(), readable(account)));
        return Map.copyOf(names);
    }

    @Override
    public java.util.Set<Role> rolesOf(UUID userId, TenantId tenant) {
        return users.rolesOf(userId, tenant);
    }

    private static String readable(UserAccount account) {
        if (account.displayName() != null && !account.displayName().isBlank()) {
            return account.displayName();
        }
        return account.loginName();
    }

    /** A stored id is data, not a request: one this shape cannot read is "no name", never a 500. */
    private static UUID parse(String text) {
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException notAnId) {
            return null;
        }
    }
}

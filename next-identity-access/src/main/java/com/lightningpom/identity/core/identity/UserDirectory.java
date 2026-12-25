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

import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Who these account ids are, for the views that say who wrote a row.
 *
 * <p>The single-row reads ({@code createdBy}, {@code updatedBy}) are user ids, and an operator reading a
 * page wants the person, not the uuid. Resolving them one query per row is how a twenty-row page becomes
 * twenty queries, so the directory answers a whole page in one read through {@link UserStore#findByIds}.
 *
 * <p>An id with no account row - a suspended account whose membership is gone, or a row written before the
 * account carried a display name - is simply absent from the answer. Absence is not a fact the view invents
 * a value for: the caller keeps the id, which stays the handle support and audit need.
 */
public final class UserDirectory {

    private final UserStore users;

    public UserDirectory(UserStore users) {
        this.users = Objects.requireNonNull(users);
    }

    /** One id's readable name: the display name when one is set, else the login name, else {@code null}. */
    public String nameOf(String userId) {
        if (userId == null || userId.isBlank()) {
            return null;
        }
        UUID id = parse(userId);
        if (id == null) {
            return null;
        }
        return users.findById(id).map(UserDirectory::readable).orElse(null);
    }

    /**
     * The page form: one read for every id on the page. Keys are the ids exactly as the view carries them,
     * so a caller looks up {@code names.get(view.createdBy())} without re-parsing; an id that resolved to no
     * account, or that is not a uuid at all, is absent.
     */
    public Map<String, String> namesOf(Collection<String> userIds) {
        Objects.requireNonNull(userIds, "userIds");
        List<UUID> ids = userIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .map(UserDirectory::parse)
                .filter(Objects::nonNull)
                .toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<String, String> names = new HashMap<>();
        users.findByIds(ids).forEach((id, account) -> names.put(id.toString(), readable(account)));
        return Map.copyOf(names);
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

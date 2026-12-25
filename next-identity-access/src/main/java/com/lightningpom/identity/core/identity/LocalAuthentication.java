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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.util.Optional;
import java.util.Set;

/**
 * Proves a name and a password, then pairs them with the caller's role set in one tenant.
 *
 * <p>Every rejection path pays the hashing cost, so response timing cannot answer "does this account
 * exist", "is it disabled", or "does it sign in elsewhere" — all of which are enumeration results an
 * attacker can sell. Callers show one message for all of them.
 */
public final class LocalAuthentication {

    private final UserStore users;
    private final PasswordHasher hasher;
    private final TenantStore tenants;

    public LocalAuthentication(UserStore users, PasswordHasher hasher) {
        this(users, hasher, null);
    }

    public LocalAuthentication(UserStore users, PasswordHasher hasher, TenantStore tenants) {
        this.users = users;
        this.hasher = hasher;
        this.tenants = tenants;
    }

    public Optional<Principal> authenticate(String loginName, char[] password, TenantId tenant) {
        Optional<UserAccount> found = users.findByLogin(loginName);

        if (found.isEmpty()) {
            hasher.burn(orEmpty(password));
            return Optional.empty();
        }

        if (tenants != null && tenants.statusOf(tenant) != TenantStatus.ACTIVE) {
            hasher.burn(orEmpty(password));
            return Optional.empty();
        }

        UserAccount account = found.get();
        if (!account.isActive() || !account.hasLocalSecret() || password == null) {
            hasher.burn(orEmpty(password));
            return Optional.empty();
        }

        if (!hasher.matches(password, account.passwordHash())) {
            return Optional.empty();
        }

        Set<Role> roles = users.rolesOf(account.id(), tenant);
        if (roles.isEmpty()) {
            return Optional.empty();
        }

        return Optional.of(new Principal(account.id().toString(), tenant, roles));
    }

    private static char[] orEmpty(char[] password) {
        return password == null ? new char[0] : password;
    }
}

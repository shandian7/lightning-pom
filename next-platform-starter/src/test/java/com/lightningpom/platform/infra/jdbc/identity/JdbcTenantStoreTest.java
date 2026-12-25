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
package com.lightningpom.platform.infra.jdbc.identity;

import static com.lightningpom.core.identity.UserStore.Membership;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.TenantAlreadyExistsException;
import com.lightningpom.core.identity.TenantDisplayNameTakenException;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStatusUnavailableException;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.security.Role;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;

/**
 * The tenant registry, and the membership rows that are not the account's home tenant.
 *
 * <p>{@code tenant} has been a table since V1 with nothing writing to it, so this is also the first test that
 * inserts a second tenant into a real schema — the same reason {@code app_membership} has a (user, tenant, role)
 * key rather than one row per user.
 */
class JdbcTenantStoreTest {

    private static final Instant AT = Instant.parse("2026-11-02T10:00:00Z");

    @Test
    void aTenantIsRegisteredOnceAndItsNameIsWhatComesBack(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("tenants.db"))) {
            JdbcTenantStore tenants = new JdbcTenantStore(fixture.jdbc());
            TenantId id = new TenantId(UUID.randomUUID());

            tenants.create(id, "plant one", AT);

            assertEquals("plant one", tenants.displayNameOf(id).orElseThrow());
            assertEquals(TenantStatus.ACTIVE, tenants.statusOf(id));
            tenants.setStatus(id, TenantStatus.SUSPENDED);
            assertEquals(TenantStatus.SUSPENDED, tenants.statusOf(id));
            assertEquals(TenantStatus.SUSPENDED, tenants.listAll().getFirst().status());
            tenants.setStatus(id, TenantStatus.ACTIVE);
            assertEquals(TenantStatus.ACTIVE, tenants.statusOf(id));
            TenantAlreadyExistsException twice =
                    assertThrows(TenantAlreadyExistsException.class, () -> tenants.create(id, "second meaning", AT));
            assertTrue(twice.getMessage().contains(id.toString()), twice.getMessage());
            assertEquals(
                    "plant one",
                    tenants.displayNameOf(id).orElseThrow(),
                    "a collision refuses rather than overwriting: the old chain and agents still point here");
        }
    }

    @Test
    void statusReadFailuresAreTranslatedAndSupervisionFailsOpen(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("status-unavailable.db"))) {
            JdbcTenantStore tenants = new JdbcTenantStore(fixture.jdbc());
            TenantId id = new TenantId(UUID.randomUUID());
            fixture.close();

            TenantStatusUnavailableException unavailable =
                    assertThrows(TenantStatusUnavailableException.class, () -> tenants.statusOf(id));
            assertInstanceOf(DataAccessException.class, unavailable.getCause());

            List<RuntimeException> failures = new ArrayList<>();
            assertFalse(tenants.isSuspendedSafely(id, failures::add));
            assertEquals(1, failures.size());
            assertInstanceOf(TenantStatusUnavailableException.class, failures.getFirst());
        }
    }

    @Test
    void displayNamesAreUniqueExactAndCaseSensitive(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("names.db"))) {
            JdbcTenantStore tenants = new JdbcTenantStore(fixture.jdbc());
            TenantId first = new TenantId(UUID.randomUUID());
            TenantId duplicate = new TenantId(UUID.randomUUID());
            TenantId differentCase = new TenantId(UUID.randomUUID());

            tenants.create(first, "Plant", AT);
            assertThrows(TenantDisplayNameTakenException.class, () -> tenants.create(duplicate, "Plant", AT));
            tenants.create(differentCase, "plant", AT);

            assertEquals("Plant", tenants.displayNameOf(first).orElseThrow());
            assertEquals("plant", tenants.displayNameOf(differentCase).orElseThrow());
        }
    }

    @Test
    void aPersonHoldsRolesInMoreThanOneTenantAndEachIsReadSeparately(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("memberships.db"))) {
            JdbcUserStore users = new JdbcUserStore(fixture.jdbc());
            UUID person = UUID.randomUUID();
            TenantId abroad = new TenantId(UUID.randomUUID());
            users.save(
                    UserAccount.local(person, "multi", "Multi", "hash", AT),
                    TenantId.STANDALONE,
                    Set.of(Role.OWNER),
                    AT);

            users.addMembership(person, abroad, Set.of(Role.OPERATOR), AT);
            // The same role twice must not become an error, because a retried request would otherwise look like
            // damage; and a second role in the same tenant unions rather than replaces.
            users.addMembership(person, abroad, Set.of(Role.OPERATOR), AT);
            users.addMembership(person, abroad, Set.of(Role.OBSERVER), AT);

            assertEquals(Set.of(Role.OPERATOR, Role.OBSERVER), users.rolesOf(person, abroad));
            assertEquals(
                    Set.of(Role.OWNER),
                    users.rolesOf(person, TenantId.STANDALONE),
                    "a role in one tenant is not a role in another");

            List<UserStoreRow> rows = UserStoreRow.from(users.membershipsOf(person));
            assertEquals(2, rows.size(), "one row per tenant, with the roles inside it unioned");
            List<String> order = rows.stream().map(UserStoreRow::tenant).toList();
            assertEquals(
                    order.stream().sorted().toList(),
                    order,
                    "ordered by tenant id by the store itself, so the same list looks the same twice");
            assertEquals(
                    Set.of(Role.OWNER),
                    rolesOf(rows, TenantId.STANDALONE),
                    "the home tenant's row is the one save() wrote, not a copy of the new grant");
            assertEquals(Set.of(Role.OPERATOR, Role.OBSERVER), rolesOf(rows, abroad));
        }
    }

    private static Set<Role> rolesOf(List<UserStoreRow> rows, TenantId tenant) {
        return rows.stream()
                .filter(row -> row.tenant().equals(tenant.toString()))
                .findFirst()
                .orElseThrow()
                .roles();
    }

    /**
     * Flattened for the assertions above: comparing a list of membership records element-wise would make the
     * ordering assertion about the wrong thing.
     */
    private record UserStoreRow(String tenant, Set<Role> roles) {

        static List<UserStoreRow> from(List<Membership> memberships) {
            return memberships.stream()
                    .map(membership -> new UserStoreRow(membership.tenant().toString(), membership.roles()))
                    .toList();
        }
    }
}

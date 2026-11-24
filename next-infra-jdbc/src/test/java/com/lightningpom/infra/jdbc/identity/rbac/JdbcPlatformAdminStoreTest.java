package com.lightningpom.infra.jdbc.identity.rbac;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.security.LastPlatformAdminException;
import com.lightningpom.core.security.PlatformAdminAlreadyExistsException;
import com.lightningpom.core.security.PlatformAdminUserNotFoundException;
import com.lightningpom.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcPlatformAdminStoreTest {

    private static final Instant AT = Instant.parse("2026-11-15T00:00:00Z");

    @Test
    void grantListCountAndRevoke(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("admins.db"))) {
            UUID user = UUID.randomUUID();
            seedUser(fixture, user);
            JdbcPlatformAdminStore store = new JdbcPlatformAdminStore(fixture.jdbc());

            assertFalse(store.exists(user));
            store.grant(user, "bootstrap", AT);
            assertTrue(store.exists(user));
            assertEquals(1, store.count());
            assertEquals(List.of(user), store.list());
            assertThrows(PlatformAdminAlreadyExistsException.class, () -> store.grant(user, "bootstrap", AT));

            assertThrows(LastPlatformAdminException.class, () -> store.revokeUnlessLast(user));
            UUID second = UUID.randomUUID();
            seedUser(fixture, second);
            store.grant(second, "bootstrap", AT);
            store.revokeUnlessLast(user);
            assertFalse(store.exists(user));
            assertTrue(store.exists(second));
            assertThrows(LastPlatformAdminException.class, () -> store.revokeUnlessLast(second));
        }
    }

    @Test
    void grantingAnUnknownAccountIsRefused(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("admins.db"))) {
            assertThrows(
                    PlatformAdminUserNotFoundException.class,
                    () -> new JdbcPlatformAdminStore(fixture.jdbc()).grant(UUID.randomUUID(), "bootstrap", AT));
        }
    }

    private static void seedUser(SqliteFixture fixture, UUID id) {
        fixture.jdbc()
                .update(
                        "INSERT INTO app_user (id, login_name, display_name, identity_source, status, created_at_epoch_millis)"
                                + " VALUES (?, ?, ?, 'LOCAL', 'ACTIVE', ?)",
                        id.toString(),
                        "admin-" + id,
                        "admin",
                        AT.toEpochMilli());
    }
}

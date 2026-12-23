package com.lightningpom.identity.infra.jdbc.identity.rbac;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcResourceDirectoryTest {

    private static final Instant AT = Instant.parse("2026-11-15T00:00:00Z");

    @Test
    void anAgentIdMustBelongToTheTenantAndHistoricalTypesAreNotChecked(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("directory.db"))) {
            TenantId tenant = new TenantId(UUID.randomUUID());
            UUID agent = UUID.randomUUID();
            UUID foreign = UUID.randomUUID();
            fixture.jdbc()
                    .update(
                            "INSERT INTO tenant (id, display_name, created_at_epoch_millis) VALUES (?, ?, ?)",
                            tenant.toString(),
                            "directory",
                            AT.toEpochMilli());
            fixture.jdbc()
                    .update(
                            "INSERT INTO agent (tenant_id, id, name, public_key, agent_version,"
                                    + " enrolled_at_epoch_millis, last_seen_at_epoch_millis)"
                                    + " VALUES (?, ?, ?, ?, ?, ?, ?)",
                            tenant.toString(),
                            agent.toString(),
                            "agent-one",
                            "00",
                            "1.0",
                            AT.toEpochMilli(),
                            AT.toEpochMilli());

            JdbcResourceDirectory directory = new JdbcResourceDirectory(fixture.jdbc());
            assertTrue(
                    directory.missing(tenant, ResourceType.AGENT, Set.of(agent)).isEmpty());
            assertEquals(Set.of(foreign), directory.missing(tenant, ResourceType.AGENT, Set.of(agent, foreign)));
            assertTrue(directory.missing(tenant, ResourceType.AGENT, Set.of()).isEmpty());
            assertTrue(directory
                    .missing(tenant, ResourceType.BUILD_RUN, Set.of(foreign))
                    .isEmpty());
        }
    }
}

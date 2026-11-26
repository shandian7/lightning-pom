package com.lightningpom.infra.jdbc.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineNameTakenException;
import com.lightningpom.core.pipeline.PipelineRunIf;
import com.lightningpom.core.pipeline.PipelineStageConfig;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.core.pipeline.PipelineTemplate;
import com.lightningpom.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

/** SQLite semantics for tenant-local template persistence and optimistic versions. */
class JdbcPipelineTemplateStoreTest {

    private static final Instant AT = Instant.parse("2026-11-26T10:00:00Z");

    @Test
    void templatesRoundTripVersionsSoftDeleteAndTenantIsolation(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("templates.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            JdbcPipelineTemplateStore store = new JdbcPipelineTemplateStore(jdbc);
            UUID tenant = UUID.randomUUID();
            PipelineTemplate template = template(tenant, "release");
            store.create(template);

            PipelineTemplate loaded = store.find(tenant, template.id()).orElseThrow();
            assertEquals(template.stages(), loaded.stages());
            assertTrue(store.find(UUID.randomUUID(), template.id()).isEmpty());

            PipelineTemplate renamed = new PipelineTemplate(
                    template.id(),
                    tenant,
                    "release-v2",
                    template.description(),
                    2,
                    template.stages(),
                    template.createdBy(),
                    template.updatedBy(),
                    template.createdAt(),
                    AT.plusSeconds(1),
                    null);
            assertTrue(store.update(renamed, 1));
            assertFalse(store.update(renamed, 1));
            assertEquals(2, store.find(tenant, template.id()).orElseThrow().templateVersion());

            assertTrue(store.softDelete(tenant, template.id(), AT.plusSeconds(2)));
            assertTrue(store.find(tenant, template.id()).isEmpty());
            assertTrue(store.findByName(tenant, "release-v2").isPresent());
            assertThrows(PipelineNameTakenException.class, () -> store.create(template(tenant, "release-v2")));
            assertEquals(0, store.countTemplates(tenant, null));
        }
    }

    @Test
    void templateNamesAreTenantScoped(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("template-tenants.db"))) {
            JdbcPipelineTemplateStore store = new JdbcPipelineTemplateStore(fixture.jdbc());
            UUID first = UUID.randomUUID();
            UUID second = UUID.randomUUID();
            store.create(template(first, "shared-name"));
            store.create(template(second, "shared-name"));
            assertEquals(1, store.templates(first, null, 10, 0).size());
            assertEquals(1, store.templates(second, null, 10, 0).size());
        }
    }

    private static PipelineTemplate template(UUID tenant, String name) {
        PipelineStageConfig config = PipelineStageConfig.notify(UUID.randomUUID(), "PIPELINE_RUN_RESULT", Map.of());
        PipelineStageSnapshot stage = new PipelineStageSnapshot(
                "notify",
                PipelineStageKind.NOTIFY,
                0,
                1,
                config,
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ALWAYS,
                60,
                true,
                null);
        return new PipelineTemplate(
                UUID.randomUUID(), tenant, name, "tenant template", 1, List.of(stage), "owner", "owner", AT, AT, null);
    }
}

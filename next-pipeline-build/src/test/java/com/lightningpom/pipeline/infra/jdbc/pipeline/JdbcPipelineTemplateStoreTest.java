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
package com.lightningpom.pipeline.infra.jdbc.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.pipeline.core.pipeline.PipelineNameTakenException;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageOrchestration;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplate;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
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
    void v2TemplateOptionsAndStageGraphRoundTrip(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("templates-v2.db"))) {
            JdbcPipelineTemplateStore store = new JdbcPipelineTemplateStore(fixture.jdbc());
            UUID tenant = UUID.randomUUID();
            PipelineStageConfig config = PipelineStageConfig.build(UUID.randomUUID());
            PipelineStageSnapshot stage = new PipelineStageSnapshot(
                    "build",
                    PipelineStageKind.BUILD,
                    0,
                    1,
                    config,
                    PipelineFailurePolicy.STOP_PIPELINE,
                    PipelineRunIf.ON_SUCCESS,
                    60,
                    true,
                    null,
                    List.of(),
                    new PipelineStageOrchestration(
                            null,
                            com.lightningpom.core.pipeline.PipelineJoin.all(),
                            new PipelineRetry(
                                    2, PipelineRetry.Backoff.FIXED, 10, 10, List.of(PipelineRetry.On.FAILED), null),
                            null,
                            null,
                            null,
                            List.of(),
                            null,
                            null));
            PipelineDefinitionOptions options = new PipelineDefinitionOptions(
                    2,
                    12,
                    150,
                    PipelineFailurePolicy.STOP_PIPELINE,
                    3600,
                    List.of(new PipelineParameter(
                            "env", PipelineParameter.Type.STRING, true, null, List.of(), "", false)),
                    new PipelineConcurrency(null, 1, null, PipelineConcurrency.OnLimit.QUEUE, 3600, 5));
            PipelineTemplate template = new PipelineTemplate(
                    UUID.randomUUID(), tenant, "v2", "", 1, List.of(stage), "owner", "owner", AT, AT, null, options);

            store.create(template);
            PipelineTemplate loaded = store.find(tenant, template.id()).orElseThrow();

            assertEquals(options, loaded.options());
            assertEquals(stage.failurePolicy(), loaded.stages().getFirst().failurePolicy());
            assertEquals(
                    stage.orchestration().retry(),
                    loaded.stages().getFirst().orchestration().retry());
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

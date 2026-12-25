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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevision;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

class JdbcPipelineDefinitionRevisionStoreTest {

    private static final Instant AT = Instant.parse("2026-11-28T10:00:00Z");
    private static final UUID TENANT = UUID.randomUUID();

    @Test
    void revisionsArePagedNewestFirstAndScopedToTheirDefinition(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("revisions.db"))) {
            PipelineStore pipelines = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition();
            PipelineDefinition other = definition();
            pipelines.createDefinition(definition);
            pipelines.createDefinition(other);
            JdbcPipelineDefinitionRevisionStore store =
                    new JdbcPipelineDefinitionRevisionStore(fixture.jdbc(), DatabaseVendor.SQLITE);
            store.create(revision(definition, 1, AT));
            store.create(revision(definition, 2, AT.plusSeconds(1)));
            store.create(revision(definition, 3, AT.plusSeconds(2)));
            store.create(revision(other, 1, AT));

            assertEquals(
                    List.of(3, 2),
                    store.revisions(TENANT, definition.id(), null, 2, 0).stream()
                            .map(PipelineDefinitionRevision::version)
                            .toList());
            assertEquals(
                    List.of(2, 1),
                    store.revisions(TENANT, definition.id(), 3L, 2, 0).stream()
                            .map(PipelineDefinitionRevision::version)
                            .toList());
            assertEquals(
                    List.of(1),
                    store.revisions(TENANT, definition.id(), null, 2, 2).stream()
                            .map(PipelineDefinitionRevision::version)
                            .toList());
            assertEquals(3, store.count(TENANT, definition.id(), null));
            assertEquals(2, store.count(TENANT, definition.id(), 3L));
            assertEquals(0, store.count(UUID.randomUUID(), definition.id(), null));
            assertThrows(DataAccessException.class, () -> store.create(revision(definition, 1, AT)));
        }
    }

    @Test
    void pruningDropsExpiredRowsAndKeepsTheNewestHundred(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("revision-pruning.db"))) {
            PipelineStore pipelines = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition();
            pipelines.createDefinition(definition);
            JdbcPipelineDefinitionRevisionStore store =
                    new JdbcPipelineDefinitionRevisionStore(fixture.jdbc(), DatabaseVendor.SQLITE);
            store.create(revision(definition, 1, AT.minusSeconds(1)));
            store.create(revision(definition, 2, AT));
            for (int version = 3; version <= 102; version++) {
                store.create(revision(definition, version, AT.plusSeconds(version)));
            }

            assertEquals(1, store.deleteOlderThan(TENANT, definition.id(), AT));
            assertTrue(store.find(TENANT, definition.id(), 1).isEmpty());
            assertEquals(1, store.deleteExcess(TENANT, definition.id(), 100));
            assertEquals(100, store.count(TENANT, definition.id(), null));
            assertEquals(
                    102,
                    store.revisions(TENANT, definition.id(), null, 1, 0)
                            .getFirst()
                            .version());
            assertEquals(
                    3,
                    store.revisions(TENANT, definition.id(), null, 1, 99)
                            .getFirst()
                            .version());
        }
    }

    private static PipelineDefinition definition() {
        return new PipelineDefinition(
                UUID.randomUUID(),
                TENANT,
                "revision-test-" + UUID.randomUUID(),
                "",
                true,
                1,
                1,
                "owner",
                AT,
                "owner",
                AT,
                null,
                List.of(),
                PipelineDefinitionOptions.v1Defaults());
    }

    private static PipelineDefinitionRevision revision(PipelineDefinition definition, int version, Instant at) {
        return new PipelineDefinitionRevision(
                TENANT, definition.id(), version, "{\"version\":" + version + "}", "change-" + version, "owner", at);
    }
}

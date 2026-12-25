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
package com.lightningpom.pipeline.infra.jdbc.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.build.BuildReleaseStepKind;
import com.lightningpom.core.build.BuildReleaseStepStatus;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseStep;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.build.JdbcBuildRunStore;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The release step log: the engine assigns the cursor, reads are tenant/batch/target scoped, and the schema
 * refuses a line that names no batch or a vocabulary value Java never writes.
 */
class JdbcBuildReleaseStepStoreTest {

    private static final Instant AT = Instant.parse("2026-11-15T09:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final TenantId OTHER_TENANT = new TenantId(UUID.randomUUID());
    private static final AgentId RUNNER = new AgentId(UUID.randomUUID());
    private static final AgentId TARGET = new AgentId(UUID.randomUUID());

    @Test
    void appendWritesAndReadUsesTheEngineSequence(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("steps.db"))) {
            Seeded seeded = seed(fixture);
            JdbcBuildReleaseStepStore steps = new JdbcBuildReleaseStepStore(fixture.jdbc());

            steps.append(
                    TENANT,
                    seeded.batch.id(),
                    null,
                    BuildReleaseStepKind.PULL,
                    BuildReleaseStepStatus.SUCCEEDED,
                    "manifest.txt (9 bytes)",
                    AT);
            steps.append(
                    TENANT,
                    seeded.batch.id(),
                    seeded.target.id(),
                    BuildReleaseStepKind.PUSH,
                    BuildReleaseStepStatus.FAILED,
                    "PUSH_FAILED: no such root",
                    AT.plusSeconds(1));
            steps.append(
                    TENANT,
                    seeded.batch.id(),
                    seeded.target.id(),
                    BuildReleaseStepKind.FINISH,
                    BuildReleaseStepStatus.FAILED,
                    "PUSH_FAILED: no such root",
                    AT.plusSeconds(2));

            List<BuildReleaseStep> all = steps.read(TENANT, seeded.batch.id(), null, 0, 100);
            assertEquals(3, all.size());
            assertTrue(all.getFirst().sequence() < all.get(1).sequence(), "the cursor is monotonic");
            assertEquals(BuildReleaseStepKind.PULL, all.getFirst().kind());
            assertEquals(null, all.getFirst().targetId(), "a shared pull names no target");
            assertEquals(seeded.target.id(), all.get(1).targetId());

            List<BuildReleaseStep> afterFirst =
                    steps.read(TENANT, seeded.batch.id(), null, all.getFirst().sequence(), 100);
            assertEquals(2, afterFirst.size(), "the cursor excludes the row it names");

            List<BuildReleaseStep> onlyTarget = steps.read(TENANT, seeded.batch.id(), seeded.target.id(), 0, 100);
            assertEquals(2, onlyTarget.size());
            assertEquals(
                    1,
                    steps.read(TENANT, seeded.batch.id(), seeded.target.id(), 0, 1)
                            .size(),
                    "the page limit is applied by the query");
        }
    }

    @Test
    void theRollbackStepKindsTheReleaseWritesAreAcceptedToo(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("steps.db"))) {
            Seeded seeded = seed(fixture);
            JdbcBuildReleaseStepStore steps = new JdbcBuildReleaseStepStore(fixture.jdbc());

            steps.append(
                    TENANT,
                    seeded.batch.id(),
                    seeded.target.id(),
                    BuildReleaseStepKind.CAPTURE,
                    BuildReleaseStepStatus.SUCCEEDED,
                    "apps/widget.jar (10 bytes kept)",
                    AT);
            steps.append(
                    TENANT,
                    seeded.batch.id(),
                    seeded.target.id(),
                    BuildReleaseStepKind.DELETE,
                    BuildReleaseStepStatus.SUCCEEDED,
                    "apps/widget.jar removed",
                    AT.plusSeconds(1));

            List<BuildReleaseStep> rows = steps.read(TENANT, seeded.batch.id(), null, 0, 100);
            assertEquals(
                    List.of(BuildReleaseStepKind.CAPTURE, BuildReleaseStepKind.DELETE),
                    rows.stream().map(BuildReleaseStep::kind).toList(),
                    "V88 widened the step CHECK: the two kinds a rollback writes are storable");
        }
    }

    @Test
    void anotherTenantOrBatchSeesNothing(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("steps.db"))) {
            Seeded seeded = seed(fixture);
            JdbcBuildReleaseStepStore steps = new JdbcBuildReleaseStepStore(fixture.jdbc());
            steps.append(
                    TENANT,
                    seeded.batch.id(),
                    null,
                    BuildReleaseStepKind.PULL,
                    BuildReleaseStepStatus.SUCCEEDED,
                    "manifest.txt",
                    AT);

            assertEquals(List.of(), steps.read(OTHER_TENANT, seeded.batch.id(), null, 0, 100));
            assertEquals(List.of(), steps.read(TENANT, UUID.randomUUID(), null, 0, 100));
        }
    }

    @Test
    void theEngineRefusesAStepThatNamesNoBatchOrAnUnknownVocabulary(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("steps.db"))) {
            Seeded seeded = seed(fixture);
            assertThrows(
                    DataAccessException.class,
                    () -> fixture.jdbc()
                            .update(
                                    "INSERT INTO build_release_step (tenant_id, batch_id, target_id, step, status,"
                                            + " detail, occurred_at_epoch_millis)"
                                            + " VALUES (?, ?, NULL, 'PULL', 'SUCCEEDED', 'x', ?)",
                                    TENANT.toString(),
                                    UUID.randomUUID().toString(),
                                    AT.toEpochMilli()),
                    "a step without its batch is a line nobody can place");
            assertThrows(
                    DataAccessException.class,
                    () -> fixture.jdbc()
                            .update(
                                    "INSERT INTO build_release_step (tenant_id, batch_id, target_id, step, status,"
                                            + " detail, occurred_at_epoch_millis)"
                                            + " VALUES (?, ?, NULL, 'UPLOAD', 'SUCCEEDED', 'x', ?)",
                                    TENANT.toString(),
                                    seeded.batch.id().toString(),
                                    AT.toEpochMilli()),
                    "a step kind outside the enum would be a row the console cannot label");
            assertThrows(
                    DataAccessException.class,
                    () -> fixture.jdbc()
                            .update(
                                    "INSERT INTO build_release_step (tenant_id, batch_id, target_id, step, status,"
                                            + " detail, occurred_at_epoch_millis)"
                                            + " VALUES (?, ?, NULL, 'PULL', 'RUNNING', 'x', ?)",
                                    TENANT.toString(),
                                    seeded.batch.id().toString(),
                                    AT.toEpochMilli()),
                    "a step is written when it ends; there is no RUNNING state");
        }
    }

    private record Seeded(BuildReleaseBatch batch, BuildRelease target) {}

    private static Seeded seed(SqliteFixture fixture) {
        JdbcGitRepositoryStore repositories = new JdbcGitRepositoryStore(fixture.jdbc());
        GitRepository repository = new GitRepository(
                UUID.randomUUID(),
                TENANT,
                "https://git.example.com/acme/widget-" + UUID.randomUUID() + ".git",
                "ops",
                new SealedSecret("sealed-1", 1),
                "owner-1",
                AT);
        repositories.create(repository);
        BuildConfig config = new BuildConfig(
                UUID.randomUUID(),
                TENANT,
                "widget-" + UUID.randomUUID(),
                repository.id(),
                "main",
                "mvn -B package",
                List.of("target/app.jar"),
                14,
                AT,
                "owner-1",
                AT,
                "owner-1");
        new JdbcBuildConfigStore(fixture.jdbc()).create(config);
        BuildRun run = new JdbcBuildRunStore(fixture.jdbc())
                .createQueued(TENANT, UUID.randomUUID(), config.id(), RUNNER, "owner-1", AT);
        UUID batchId = UUID.randomUUID();
        BuildRelease target = new BuildRelease(
                UUID.randomUUID(),
                batchId,
                TENANT,
                config.id(),
                run.id(),
                BuildReleaseStatus.RUNNING,
                TARGET,
                "artifacts",
                "apps/widget",
                false,
                null,
                null,
                "operator-1",
                AT,
                null,
                null,
                0,
                0,
                null,
                null);
        BuildReleaseBatch batch = new BuildReleaseBatch(
                batchId,
                TENANT,
                config.id(),
                run.id(),
                BuildReleaseBatchStatus.RUNNING,
                1,
                0,
                0,
                null,
                null,
                "operator-1",
                AT,
                null,
                0,
                0,
                null,
                null);
        JdbcBuildReleaseStore releases = new JdbcBuildReleaseStore(
                fixture.jdbc(), new TransactionTemplate(new DataSourceTransactionManager(fixture.dataSource())));
        assertTrue(releases.createRunning(batch, List.of(target)));
        return new Seeded(batch, target);
    }
}

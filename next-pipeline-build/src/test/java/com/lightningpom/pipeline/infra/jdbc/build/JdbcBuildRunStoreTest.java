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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigHasRunsException;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.build.JdbcBuildRunStore;
import com.lightningpom.protocol.StageExitResult;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;

/**
 * The run rows: the per-configuration number, and the two compare-and-set writes that make the state machine
 * safe when a cancel and an end race.
 *
 * <p>The reference is the engine's (V51): a run for a configuration that does not exist is refused, and a
 * configuration whose runs still name it cannot be deleted - both paths end in the exception the routes
 * already speak, which is why the last case drives them through the two stores that own the translation.
 */
class JdbcBuildRunStoreTest {

    private static final Instant AT = Instant.parse("2026-11-14T09:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId RUNNER = new AgentId(UUID.randomUUID());

    @Test
    void numbersArePerConfigurationAndStartAtOne(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runs.db"))) {
            JdbcBuildRunStore runs = new JdbcBuildRunStore(fixture.jdbc());
            UUID first = seedConfig(fixture);
            UUID second = seedConfig(fixture);

            BuildRun one = runs.createQueued(TENANT, UUID.randomUUID(), first, RUNNER, "owner-1", AT);
            BuildRun two = runs.createQueued(TENANT, UUID.randomUUID(), first, RUNNER, "owner-1", AT);
            BuildRun other = runs.createQueued(TENANT, UUID.randomUUID(), second, RUNNER, "owner-1", AT);

            assertEquals(1, one.buildNo());
            assertEquals(2, two.buildNo(), "the counter is per configuration, not global");
            assertEquals(1, other.buildNo(), "another configuration starts its own counter");
            assertEquals(BuildRunStatus.QUEUED, one.status());
            assertEquals(first + "/1", one.workspace());
        }
    }

    @Test
    void onePageOfTheHistoryCarriesTheExactTotal(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runs.db"))) {
            JdbcBuildRunStore runs = new JdbcBuildRunStore(fixture.jdbc());
            UUID config = seedConfig(fixture);
            runs.createQueued(TENANT, UUID.randomUUID(), config, RUNNER, "owner-1", AT);
            runs.createQueued(TENANT, UUID.randomUUID(), config, RUNNER, "owner-1", AT);
            runs.createQueued(TENANT, UUID.randomUUID(), config, RUNNER, "owner-1", AT);

            var page = runs.pageRecent(TENANT, config, new PageRequest(1, 2));
            assertEquals(2, page.records().size());
            assertEquals(3, page.total());
            assertEquals(2, page.pages());
        }
    }

    @Test
    void runningIsWrittenOnceAndFromTheQueueOnly(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runs.db"))) {
            JdbcBuildRunStore runs = new JdbcBuildRunStore(fixture.jdbc());
            UUID config = seedConfig(fixture);
            BuildRun run = runs.createQueued(TENANT, UUID.randomUUID(), config, RUNNER, "owner-1", AT);

            assertTrue(runs.markRunning(TENANT, run.id(), AT.plusSeconds(1)));
            assertFalse(runs.markRunning(TENANT, run.id(), AT.plusSeconds(2)), "a second start is not a transition");
            BuildRun read = runs.find(TENANT, run.id()).orElseThrow();
            assertEquals(BuildRunStatus.RUNNING, read.status());
            assertEquals(AT.plusSeconds(1), read.startedAt());
        }
    }

    @Test
    void cancellationKeepsTheActualAckResultAndMapsUnreachableToRunnerLost(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("cancel-ack.db"))) {
            JdbcBuildRunStore runs = new JdbcBuildRunStore(fixture.jdbc());
            UUID config = seedConfig(fixture);
            BuildRun run = runs.createQueued(TENANT, UUID.randomUUID(), config, RUNNER, "owner-1", AT);
            runs.markRunning(TENANT, run.id(), AT.plusSeconds(1));
            assertTrue(runs.requestCancel(TENANT, run.id(), "ack-token", AT.plusSeconds(60), AT.plusSeconds(2)));
            assertTrue(runs.acknowledgeCancel(
                    TENANT, run.id(), "ack-token", StageExitResult.UNREACHABLE, true, AT.plusSeconds(3)));

            BuildRun read = runs.find(TENANT, run.id()).orElseThrow();
            assertEquals(BuildRunStatus.FAILED, read.status());
            assertEquals(BuildRun.RUNNER_LOST, read.failureReason());
            assertEquals(StageExitResult.UNREACHABLE.name(), read.cancelAckResult());
        }
    }

    @Test
    void theFirstTerminalWinsAndTheSecondWriteIsRefused(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runs.db"))) {
            JdbcBuildRunStore runs = new JdbcBuildRunStore(fixture.jdbc());
            UUID config = seedConfig(fixture);
            BuildRun run = runs.createQueued(TENANT, UUID.randomUUID(), config, RUNNER, "owner-1", AT);
            runs.markRunning(TENANT, run.id(), AT.plusSeconds(1));

            String sha = "0123456789abcdef0123456789abcdef01234567";
            assertTrue(runs.finish(TENANT, run.id(), BuildRunStatus.SUCCEEDED, 0, null, sha, false, AT.plusSeconds(9)));
            assertFalse(
                    runs.finish(
                            TENANT, run.id(), BuildRunStatus.CANCELLED, null, null, null, false, AT.plusSeconds(10)),
                    "the cancel that raced the end frame does not rewrite the history");
            BuildRun read = runs.find(TENANT, run.id()).orElseThrow();
            assertEquals(BuildRunStatus.SUCCEEDED, read.status());
            assertEquals(0, read.exitCode());
            assertEquals(sha, read.commitSha(), "the commit the run built is part of the history");
            assertEquals(AT.plusSeconds(9), read.finishedAt());
        }
    }

    @Test
    void theLastSucceededCommitIsTheOneTheNextAutomaticStartComparesAgainst(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runs.db"))) {
            JdbcBuildRunStore runs = new JdbcBuildRunStore(fixture.jdbc());
            UUID config = seedConfig(fixture);
            String first = "1111111111111111111111111111111111111111";
            String failed = "2222222222222222222222222222222222222222";
            String cancelled = "3333333333333333333333333333333333333333";

            assertTrue(runs.findLastSucceededCommit(TENANT, config).isEmpty(), "no history means nothing to compare");

            BuildRun one = runs.createQueued(TENANT, UUID.randomUUID(), config, RUNNER, "owner-1", AT);
            runs.markRunning(TENANT, one.id(), AT);
            runs.finish(TENANT, one.id(), BuildRunStatus.SUCCEEDED, 0, null, first, false, AT.plusSeconds(1));

            BuildRun two = runs.createQueued(TENANT, UUID.randomUUID(), config, RUNNER, "owner-1", AT);
            runs.markRunning(TENANT, two.id(), AT);
            runs.finish(TENANT, two.id(), BuildRunStatus.FAILED, 1, null, failed, false, AT.plusSeconds(2));

            BuildRun three = runs.createQueued(TENANT, UUID.randomUUID(), config, RUNNER, "owner-1", AT);
            runs.markRunning(TENANT, three.id(), AT);
            runs.finish(TENANT, three.id(), BuildRunStatus.CANCELLED, null, null, cancelled, false, AT.plusSeconds(3));

            assertEquals(
                    first,
                    runs.findLastSucceededCommit(TENANT, config).orElseThrow(),
                    "a failed or cancelled attempt must not make the next automatic start skip the commit");
        }
    }

    @Test
    void anSvnRunStoresTheRevisionInItsOwnColumn(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runs.db"))) {
            JdbcBuildRunStore runs = new JdbcBuildRunStore(fixture.jdbc());
            UUID config = seedConfig(fixture);
            BuildRun run = runs.createQueued(TENANT, UUID.randomUUID(), config, RUNNER, "owner-1", AT);
            runs.markRunning(TENANT, run.id(), AT);

            assertTrue(runs.finish(
                    TENANT, run.id(), BuildRunStatus.SUCCEEDED, 0, null, null, "42", false, AT.plusSeconds(1)));

            BuildRun read = runs.find(TENANT, run.id()).orElseThrow();
            assertEquals("42", read.sourceRevision());
            assertNull(read.commitSha());
            assertEquals("42", runs.findLastSucceededRevision(TENANT, config).orElseThrow());
            assertTrue(runs.findLastSucceededCommit(TENANT, config).isEmpty(), "the git column stays a git column");
        }
    }

    @Test
    void aRunOfAnotherTenantIsNotVisible(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runs.db"))) {
            JdbcBuildRunStore runs = new JdbcBuildRunStore(fixture.jdbc());
            UUID config = seedConfig(fixture);
            BuildRun run = runs.createQueued(TENANT, UUID.randomUUID(), config, RUNNER, "owner-1", AT);

            assertTrue(runs.find(new TenantId(UUID.randomUUID()), run.id()).isEmpty());
            assertFalse(runs.markRunning(new TenantId(UUID.randomUUID()), run.id(), AT));
        }
    }

    @Test
    void theHistoryReadsOneConfigurationNewestFirstAndCapped(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runs.db"))) {
            JdbcBuildRunStore runs = new JdbcBuildRunStore(fixture.jdbc());
            UUID config = seedConfig(fixture);
            UUID other = seedConfig(fixture);
            runs.createQueued(TENANT, UUID.randomUUID(), config, RUNNER, "owner-1", AT);
            runs.createQueued(TENANT, UUID.randomUUID(), config, RUNNER, "owner-1", AT);
            runs.createQueued(TENANT, UUID.randomUUID(), config, RUNNER, "owner-1", AT);
            runs.createQueued(TENANT, UUID.randomUUID(), other, RUNNER, "owner-1", AT);

            assertEquals(
                    List.of(3L, 2L),
                    runs.recent(TENANT, config, 2).stream()
                            .map(BuildRun::buildNo)
                            .toList(),
                    "the history is the configuration's own, newest first, cut at the caller's page");
            assertEquals(3, runs.recent(TENANT, config, 10).size());
            assertTrue(
                    runs.recent(new TenantId(UUID.randomUUID()), config, 10).isEmpty(), "another tenant reads nothing");
        }
    }

    @Test
    void aRunMustNameAConfigurationAndAConfigurationWithRunsCannotBeDeleted(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runs.db"))) {
            JdbcBuildRunStore runs = new JdbcBuildRunStore(fixture.jdbc());
            assertThrows(
                    BuildConfigNotFoundException.class,
                    () -> runs.createQueued(TENANT, UUID.randomUUID(), UUID.randomUUID(), RUNNER, "owner-1", AT),
                    "the trigger refuses the orphan and the store translates it into the 404 the route speaks");

            UUID config = seedConfig(fixture);
            runs.createQueued(TENANT, UUID.randomUUID(), config, RUNNER, "owner-1", AT);
            JdbcBuildConfigStore configs = new JdbcBuildConfigStore(fixture.jdbc());
            assertThrows(
                    BuildConfigHasRunsException.class,
                    () -> configs.delete(TENANT, config),
                    "a configuration whose runs are the tenant's history is refused, not cascaded");
            assertTrue(configs.find(TENANT, config).isPresent());
        }
    }

    @Test
    void theUniqueNumberRefusesADuplicate(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runs.db"))) {
            JdbcBuildRunStore runs = new JdbcBuildRunStore(fixture.jdbc());
            UUID config = seedConfig(fixture);
            BuildRun first = runs.createQueued(TENANT, UUID.randomUUID(), config, RUNNER, "owner-1", AT);

            // The allocation retries a collision, so the index itself is driven through a raw insert: the same
            // configuration and number the first run took, without the retry that would hide the refusal.
            assertThrows(
                    DataAccessException.class,
                    () -> fixture.jdbc()
                            .update(
                                    "INSERT INTO build_run (tenant_id, id, config_id, build_no, status, runner_id,"
                                            + " requested_by, requested_at_epoch_millis, log_truncated)"
                                            + " VALUES (?, ?, ?, ?, 'QUEUED', ?, 'owner-1', ?, 0)",
                                    TENANT.toString(),
                                    UUID.randomUUID().toString(),
                                    config.toString(),
                                    first.buildNo(),
                                    RUNNER.toString(),
                                    AT.toEpochMilli()),
                    "two runs of one configuration may not share a number - the workspace is the directory");
        }
    }

    /** Seeds one repository and one configuration and answers the configuration's id. */
    private static UUID seedConfig(SqliteFixture fixture) {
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
        return config.id();
    }
}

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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildScheduleStore;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcBuildScheduleStoreTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant AT = Instant.parse("2026-11-14T10:00:00Z");

    @Test
    void aDueRowIsClaimedOnceThenAdvanced(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("schedule.db"))) {
            JdbcBuildScheduleStore schedules = new JdbcBuildScheduleStore(fixture.jdbc());
            UUID configId = seedConfig(fixture);
            schedules.upsert(TENANT, configId, "*/5 * * * *", AT);

            List<BuildScheduleStore.DueSchedule> due = schedules.due(AT, 10);
            assertEquals(1, due.size());
            assertEquals(configId, due.getFirst().configId());
            assertTrue(schedules.claim(TENANT, configId, AT, AT.plusSeconds(60), "instance-a"));
            assertFalse(schedules.claim(TENANT, configId, AT, AT.plusSeconds(60), "instance-b"));
            assertTrue(schedules.due(AT, 10).isEmpty(), "a live lease keeps the row out of the next scan");

            schedules.advance(TENANT, configId, AT.plusSeconds(300));
            assertTrue(schedules.due(AT.plusSeconds(1), 10).isEmpty());
            assertEquals(1, schedules.due(AT.plusSeconds(300), 10).size());
        }
    }

    @Test
    void anExpiredLeaseIsTakenOver(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("schedule.db"))) {
            JdbcBuildScheduleStore schedules = new JdbcBuildScheduleStore(fixture.jdbc());
            UUID configId = seedConfig(fixture);
            schedules.upsert(TENANT, configId, "*/5 * * * *", AT);
            assertTrue(schedules.claim(TENANT, configId, AT, AT.plusSeconds(10), "dead-instance"));

            Instant later = AT.plusSeconds(11);
            assertEquals(1, schedules.due(later, 10).size());
            assertTrue(schedules.claim(TENANT, configId, later, later.plusSeconds(60), "replacement"));
            assertFalse(schedules.claim(TENANT, configId, later, later.plusSeconds(60), "loser"));
        }
    }

    @Test
    void clearingTheCronDeletesTheRow(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("schedule.db"))) {
            JdbcBuildScheduleStore schedules = new JdbcBuildScheduleStore(fixture.jdbc());
            UUID configId = seedConfig(fixture);
            schedules.upsert(TENANT, configId, "*/5 * * * *", AT);
            schedules.upsert(TENANT, configId, null, AT);
            assertTrue(schedules.due(AT, 10).isEmpty());
        }
    }

    private UUID seedConfig(SqliteFixture fixture) {
        JdbcGitRepositoryStore repositories = new JdbcGitRepositoryStore(fixture.jdbc());
        JdbcBuildConfigStore configs = new JdbcBuildConfigStore(fixture.jdbc());
        UUID repositoryId = UUID.randomUUID();
        repositories.create(new GitRepository(
                repositoryId,
                TENANT,
                "https://example.test/repo.git",
                "ops",
                new SealedSecret("sealed", 1),
                "owner-1",
                AT));
        UUID configId = UUID.randomUUID();
        BuildConfig config = new BuildConfig(
                configId,
                TENANT,
                "nightly-" + configId,
                repositoryId,
                "main",
                "mvn verify",
                List.of("target/app.jar"),
                7,
                AT,
                "owner-1",
                AT,
                "owner-1",
                "*/5 * * * *");
        configs.create(config);
        return configId;
    }
}

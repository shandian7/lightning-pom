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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.platform.infra.jdbc.build.JdbcBuildRunStore;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The release tables carry foreign keys into the build domain, so a conformance run cannot insert a batch
 * against a run id that does not exist. This seeds the minimum chain both adapters need — a repository, a
 * configuration, and a finished run — and hands back the run and configuration ids the batch must name.
 */
final class BuildReleaseTckSeed {

    private BuildReleaseTckSeed() {}

    /**
     * Deletes the seeded chain child-first across the whole dependency line: the release tables name the
     * run, the run names the config, the config names the repository. A shared MySQL schema that keeps
     * them after the TCK finishes blocks another test's table-wide cleanup with a RESTRICT violation;
     * SQLite per-test files never see that, which is why the residue stayed invisible until the chain ran
     * against InnoDB.
     */
    static void cleanup(JdbcTemplate jdbc) {
        jdbc.update("DELETE FROM build_release");
        jdbc.update("DELETE FROM build_release_batch");
        jdbc.update("DELETE FROM build_run");
        jdbc.update("DELETE FROM build_config");
        jdbc.update("DELETE FROM git_repository");
    }

    /** Returns {runId, configId}. */
    static UUID[] seed(JdbcTemplate jdbc, TenantId tenant, Instant at) {
        GitRepository repository = new GitRepository(
                UUID.randomUUID(),
                tenant,
                "https://git.example.com/acme/widget-" + UUID.randomUUID() + ".git",
                "ops",
                new SealedSecret("sealed-1", 1),
                "owner-1",
                at);
        new JdbcGitRepositoryStore(jdbc).create(repository);
        BuildConfig config = new BuildConfig(
                UUID.randomUUID(),
                tenant,
                "widget-" + UUID.randomUUID(),
                repository.id(),
                "main",
                "mvn -B package",
                List.of("target/app.jar"),
                14,
                at,
                "owner-1",
                at,
                "owner-1");
        new JdbcBuildConfigStore(jdbc).create(config);
        JdbcBuildRunStore runs = new JdbcBuildRunStore(jdbc);
        BuildRun queued = runs.createQueued(tenant, UUID.randomUUID(), config.id(), AgentId.random(), "owner-1", at);
        runs.markRunning(tenant, queued.id(), at);
        runs.finish(
                tenant,
                queued.id(),
                BuildRunStatus.SUCCEEDED,
                0,
                null,
                "0123456789abcdef0123456789abcdef01234567",
                false,
                at.plusSeconds(1));
        return new UUID[] {queued.id(), config.id()};
    }
}

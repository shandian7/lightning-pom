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
package com.lightningpom.system.infra.jdbc.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.lightningpom.core.system.UpgradeJobStore;
import com.lightningpom.core.system.UpgradeStage;
import com.lightningpom.core.system.UpgradeTarget;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcUpgradeJobStoreTest {

    @Test
    void aPlatformJobIsAddressedByIdAndListedWithoutATenant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("jobs.db"))) {
            JdbcUpgradeJobStore store = new JdbcUpgradeJobStore(fixture.jdbc());
            UUID id = UUID.randomUUID();
            store.record(job(id, UpgradeTarget.PLATFORM, null, null, UpgradeStage.PENDING));

            UpgradeJobStore.UpgradeJob found = store.find(id);
            assertEquals(id, found.id());
            assertNull(found.tenantId(), "a platform job belongs to the installation, not a tenant");
            assertEquals(
                    List.of(id),
                    store.list("PLATFORM", null, 20).stream()
                            .map(UpgradeJobStore.UpgradeJob::id)
                            .toList());
            assertEquals(List.of(), store.list("AGENT", null, 20), "the two targets do not mix");
        }
    }

    @Test
    void recordingTheSameIdAgainMovesTheStageInsteadOfCreatingASecondRow(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("jobs.db"))) {
            JdbcUpgradeJobStore store = new JdbcUpgradeJobStore(fixture.jdbc());
            UUID id = UUID.randomUUID();
            store.record(job(id, UpgradeTarget.PLATFORM, null, null, UpgradeStage.PENDING));
            store.record(job(id, UpgradeTarget.PLATFORM, null, null, UpgradeStage.DOWNLOADING));

            assertEquals(UpgradeStage.DOWNLOADING, store.find(id).stage());
            assertEquals(
                    List.of(id),
                    store.list("PLATFORM", null, 20).stream()
                            .map(UpgradeJobStore.UpgradeJob::id)
                            .toList(),
                    "progress is one row, rewritten in place");
        }
    }

    @Test
    void anAgentJobIsScopedToItsTenant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("jobs.db"))) {
            JdbcUpgradeJobStore store = new JdbcUpgradeJobStore(fixture.jdbc());
            String tenant = UUID.randomUUID().toString();
            UUID ours = UUID.randomUUID();
            UUID theirs = UUID.randomUUID();
            store.record(job(ours, UpgradeTarget.AGENT, tenant, "ag-1", UpgradeStage.DOWNLOADING));
            store.record(job(theirs, UpgradeTarget.AGENT, UUID.randomUUID().toString(), "ag-2", UpgradeStage.PENDING));

            assertEquals(
                    List.of(ours),
                    store.list("AGENT", tenant, 20).stream()
                            .map(UpgradeJobStore.UpgradeJob::id)
                            .toList(),
                    "a tenant sees its own machine's job and not another tenant's");
            assertEquals(
                    2,
                    store.list("AGENT", null, 20).size(),
                    "a platform sweep asks with a null tenant and sees the fleet");
            assertEquals(UpgradeStage.DOWNLOADING, store.find(ours).stage());
        }
    }

    private static UpgradeJobStore.UpgradeJob job(
            UUID id, UpgradeTarget target, String tenant, String agent, UpgradeStage stage) {
        Instant now = Instant.parse("2026-11-21T00:00:00Z");
        return new UpgradeJobStore.UpgradeJob(
                id,
                target,
                tenant,
                agent,
                "1.0.0",
                "1.1.0",
                stage,
                20,
                "",
                "lightningpom-control-plane-1.1.0.tar.gz",
                "a".repeat(64),
                "admin",
                now,
                now);
    }
}

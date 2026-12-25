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

import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcPipelineCrossTenantRunLinkStoreTest {

    @TempDir
    Path dir;

    @Test
    void linkIsIdempotentAndRejectsADifferentRelationship() {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("run-link.db"))) {
            CrossTenantPipelineTestSeed.Seed seed = CrossTenantPipelineTestSeed.seed(fixture);
            JdbcPipelineCrossTenantRunLinkStore store = new JdbcPipelineCrossTenantRunLinkStore(fixture.jdbc());
            PipelineCrossTenantRunLink link = link(seed, PipelineCrossTenantRunLink.Mode.ASYNC);

            assertEquals(link.id(), store.link(link).id());
            assertEquals(link.id(), store.link(withId(link, UUID.randomUUID())).id());
            assertThrows(PipelineConflictException.class, () -> store.link(withGrant(link, UUID.randomUUID())));
            assertEquals(
                    link.id(),
                    store.find(
                                    seed.parent().tenantId(),
                                    seed.parent().run().id(),
                                    seed.parent().stage().id())
                            .orElseThrow()
                            .id());
            assertEquals(
                    link.id(),
                    store.findByChild(
                                    seed.child().tenantId(), seed.child().run().id())
                            .orElseThrow()
                            .id());
        }
    }

    @Test
    void asyncClaimRetryLeaseRecoveryAndFencingAreCasGuarded() {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("run-claim.db"))) {
            CrossTenantPipelineTestSeed.Seed seed = CrossTenantPipelineTestSeed.seed(fixture);
            JdbcPipelineCrossTenantRunLinkStore store = new JdbcPipelineCrossTenantRunLinkStore(fixture.jdbc());
            PipelineCrossTenantRunLink link = store.link(link(seed, PipelineCrossTenantRunLink.Mode.ASYNC));
            Instant now = CrossTenantPipelineTestSeed.AT.plusSeconds(1);

            assertEquals(1, store.due(now, 10).size());
            assertTrue(store.claim(
                    link.parentTenantId(),
                    link.parentRunId(),
                    link.parentStageRunId(),
                    "one",
                    now.plusSeconds(30),
                    now));
            assertFalse(store.claim(
                    link.parentTenantId(),
                    link.parentRunId(),
                    link.parentStageRunId(),
                    "two",
                    now.plusSeconds(60),
                    now));
            assertTrue(store.retry(
                    link.parentTenantId(),
                    link.parentRunId(),
                    link.parentStageRunId(),
                    "one",
                    "temporary",
                    now.plusSeconds(10),
                    now));
            assertTrue(store.due(now.plusSeconds(9), 10).isEmpty());
            assertEquals(1, store.due(now.plusSeconds(10), 10).size());
            assertTrue(store.claim(
                    link.parentTenantId(),
                    link.parentRunId(),
                    link.parentStageRunId(),
                    "two",
                    now.plusSeconds(40),
                    now.plusSeconds(10)));
            assertFalse(store.applied(
                    link.parentTenantId(), link.parentRunId(), link.parentStageRunId(), "one", now.plusSeconds(11)));
            assertTrue(store.claim(
                    link.parentTenantId(),
                    link.parentRunId(),
                    link.parentStageRunId(),
                    "three",
                    now.plusSeconds(80),
                    now.plusSeconds(41)));
            assertTrue(store.failed(
                    link.parentTenantId(),
                    link.parentRunId(),
                    link.parentStageRunId(),
                    "three",
                    "permanent",
                    now.plusSeconds(42)));
            assertEquals(
                    PipelineCrossTenantRunLink.State.FAILED,
                    store.find(link.parentTenantId(), link.parentRunId(), link.parentStageRunId())
                            .orElseThrow()
                            .state());
        }
    }

    @Test
    void syncLinkIsMarkedAppliedWithoutEnteringTheAsyncDueSet() {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("run-sync.db"))) {
            CrossTenantPipelineTestSeed.Seed seed = CrossTenantPipelineTestSeed.seed(fixture);
            JdbcPipelineCrossTenantRunLinkStore store = new JdbcPipelineCrossTenantRunLinkStore(fixture.jdbc());
            PipelineCrossTenantRunLink link = store.link(link(seed, PipelineCrossTenantRunLink.Mode.SYNC));
            Instant now = CrossTenantPipelineTestSeed.AT.plusSeconds(1);

            assertTrue(store.due(now, 10).isEmpty());
            assertTrue(store.markApplied(link.parentTenantId(), link.parentRunId(), link.parentStageRunId(), now));
            assertFalse(store.markApplied(link.parentTenantId(), link.parentRunId(), link.parentStageRunId(), now));
            assertEquals(
                    PipelineCrossTenantRunLink.State.APPLIED,
                    store.find(link.parentTenantId(), link.parentRunId(), link.parentStageRunId())
                            .orElseThrow()
                            .state());
        }
    }

    private static PipelineCrossTenantRunLink link(
            CrossTenantPipelineTestSeed.Seed seed, PipelineCrossTenantRunLink.Mode mode) {
        return new PipelineCrossTenantRunLink(
                UUID.randomUUID(),
                seed.parent().tenantId(),
                seed.parent().run().id(),
                seed.parent().stage().id(),
                seed.parent().definitionId(),
                seed.child().tenantId(),
                seed.child().run().id(),
                seed.child().definitionId(),
                UUID.randomUUID(),
                "instance-1",
                1,
                mode,
                PipelineCrossTenantRunLink.State.PENDING,
                0,
                CrossTenantPipelineTestSeed.AT,
                null,
                null,
                null,
                null,
                CrossTenantPipelineTestSeed.AT,
                CrossTenantPipelineTestSeed.AT);
    }

    private static PipelineCrossTenantRunLink withId(PipelineCrossTenantRunLink link, UUID id) {
        return new PipelineCrossTenantRunLink(
                id,
                link.parentTenantId(),
                link.parentRunId(),
                link.parentStageRunId(),
                link.parentDefinitionId(),
                link.childTenantId(),
                link.childRunId(),
                link.childDefinitionId(),
                link.grantId(),
                link.instanceKey(),
                link.callDepth(),
                link.mode(),
                link.state(),
                link.attempts(),
                link.nextAttemptAt(),
                link.claimToken(),
                link.claimExpiresAt(),
                link.lastError(),
                link.appliedAt(),
                link.createdAt(),
                link.updatedAt());
    }

    private static PipelineCrossTenantRunLink withGrant(PipelineCrossTenantRunLink link, UUID grantId) {
        return new PipelineCrossTenantRunLink(
                link.id(),
                link.parentTenantId(),
                link.parentRunId(),
                link.parentStageRunId(),
                link.parentDefinitionId(),
                link.childTenantId(),
                link.childRunId(),
                link.childDefinitionId(),
                grantId,
                link.instanceKey(),
                link.callDepth(),
                link.mode(),
                link.state(),
                link.attempts(),
                link.nextAttemptAt(),
                link.claimToken(),
                link.claimExpiresAt(),
                link.lastError(),
                link.appliedAt(),
                link.createdAt(),
                link.updatedAt());
    }
}

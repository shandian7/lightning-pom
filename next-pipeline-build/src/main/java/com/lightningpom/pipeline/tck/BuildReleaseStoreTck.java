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
package com.lightningpom.pipeline.tck;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Conformance suite every {@link BuildReleaseStore} implementation has to pass. A release batch outlives the
 * request that asked for it and may be driven by another instance, so the two deliveries must agree on the
 * batch-and-targets round trip, the cancel compare-and-set, the history ordering, and tenant isolation.
 *
 * <p>The release tables carry foreign keys into the build domain, so each fixture seeds a finished run and
 * hands back the run and configuration ids a batch must name; the suite never inserts against a run that does
 * not exist.
 */
public abstract class BuildReleaseStoreTck {

    protected static final Instant BASE_INSTANT = Instant.parse("2026-11-20T00:00:00Z");
    protected static final TenantId TENANT = TenantId.STANDALONE;
    protected static final TenantId OTHER = new TenantId(UUID.randomUUID());

    /** A fresh store plus the seeded run and configuration its batches must reference. */
    public record Fixture(BuildReleaseStore store, UUID runId, UUID configId) {}

    protected abstract Fixture freshFixture();

    private static BuildReleaseBatch batch(UUID id, TenantId tenant, Fixture f, int targets, Instant at) {
        return new BuildReleaseBatch(
                id,
                tenant,
                f.configId(),
                f.runId(),
                BuildReleaseBatchStatus.RUNNING,
                targets,
                0,
                0,
                null,
                null,
                "operator",
                at,
                null,
                0,
                0L,
                null,
                null);
    }

    private static BuildRelease target(UUID batchId, TenantId tenant, Fixture f, AgentId agent, Instant at) {
        return new BuildRelease(
                UUID.randomUUID(),
                batchId,
                tenant,
                f.configId(),
                f.runId(),
                BuildReleaseStatus.RUNNING,
                agent,
                "root",
                "app",
                true,
                null,
                null,
                "operator",
                at,
                null,
                null,
                0,
                0L,
                null,
                null);
    }

    @Test
    void createRunningReadsBackTheBatchAndItsTargets() {
        Fixture f = freshFixture();
        UUID batchId = UUID.randomUUID();
        AgentId agent = AgentId.random();
        assertTrue(f.store()
                .createRunning(
                        batch(batchId, TENANT, f, 1, BASE_INSTANT),
                        List.of(target(batchId, TENANT, f, agent, BASE_INSTANT))));

        BuildReleaseBatch found = f.store().findBatch(TENANT, batchId).orElseThrow();
        assertEquals(BuildReleaseBatchStatus.RUNNING, found.status());
        assertEquals(1, found.targetCount());
        List<BuildRelease> targets = f.store().targets(TENANT, batchId);
        assertEquals(1, targets.size());
        assertEquals(agent, targets.getFirst().targetAgentId());
    }

    @Test
    void cancelIsACompareAndSetThatFlipsOnce() {
        Fixture f = freshFixture();
        UUID batchId = UUID.randomUUID();
        f.store()
                .createRunning(
                        batch(batchId, TENANT, f, 1, BASE_INSTANT),
                        List.of(target(batchId, TENANT, f, AgentId.random(), BASE_INSTANT)));

        assertFalse(f.store().cancelRequested(TENANT, batchId));
        assertTrue(f.store().requestCancel(TENANT, batchId, BASE_INSTANT.plusSeconds(1)));
        assertTrue(f.store().cancelRequested(TENANT, batchId));
        assertFalse(
                f.store().requestCancel(TENANT, batchId, BASE_INSTANT.plusSeconds(2)), "the second cancel is a no-op");
    }

    @Test
    void recentForRunIsNewestFirst() {
        Fixture f = freshFixture();
        UUID older = UUID.randomUUID();
        UUID newer = UUID.randomUUID();
        f.store()
                .createRunning(
                        batch(older, TENANT, f, 1, BASE_INSTANT),
                        List.of(target(older, TENANT, f, AgentId.random(), BASE_INSTANT)));
        // A run carries one running batch at a time, so the older one must reach a terminal before the newer
        // one is created; the history then reads both, newest first.
        assertTrue(f.store()
                .finishBatch(
                        TENANT,
                        older,
                        BuildReleaseBatchStatus.SUCCEEDED,
                        1,
                        0,
                        0,
                        0L,
                        null,
                        null,
                        BASE_INSTANT.plusSeconds(30)));
        f.store()
                .createRunning(
                        batch(newer, TENANT, f, 1, BASE_INSTANT.plusSeconds(60)),
                        List.of(target(newer, TENANT, f, AgentId.random(), BASE_INSTANT.plusSeconds(60))));

        List<BuildReleaseBatch> recent = f.store().recentForRun(TENANT, f.runId(), 10);
        assertEquals(
                List.of(newer, older),
                recent.stream().map(BuildReleaseBatch::id).toList());
    }

    @Test
    void oneTenantsBatchIsInvisibleToAnother() {
        Fixture f = freshFixture();
        UUID batchId = UUID.randomUUID();
        f.store()
                .createRunning(
                        batch(batchId, TENANT, f, 1, BASE_INSTANT),
                        List.of(target(batchId, TENANT, f, AgentId.random(), BASE_INSTANT)));

        assertTrue(f.store().findBatch(OTHER, batchId).isEmpty());
        assertTrue(f.store().targets(OTHER, batchId).isEmpty());
        assertFalse(
                f.store().requestCancel(OTHER, batchId, BASE_INSTANT.plusSeconds(1)),
                "another tenant cannot cancel it");
        assertFalse(f.store().cancelRequested(OTHER, batchId));
    }
}

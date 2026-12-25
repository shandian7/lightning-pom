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

import static com.lightningpom.pipeline.tck.support.PipelineTckFixtures.BASE_INSTANT;
import static com.lightningpom.pipeline.tck.support.PipelineTckFixtures.definition;
import static com.lightningpom.pipeline.tck.support.PipelineTckFixtures.queuedRun;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunCreation;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Conformance suite for the pipeline aggregate: the definition/run persistence every dialect must agree on.
 *
 * <p>The pipeline domain was the largest one without a suite, and the chain store's soft-delete divergence
 * showed what that costs. These cases pin the contract the use cases read: a definition is tenant-scoped and
 * soft deletion keeps its name without keeping it live, run numbers are allocated once and replayed by
 * idempotency key, and the lease/fencing token is the only way a run moves.
 */
public abstract class PipelineStoreTck {

    protected abstract PipelineStore store();

    @Test
    void definitionsRoundTripAndStayInsideTheirTenant() {
        PipelineStore store = store();
        UUID tenant = UUID.randomUUID();
        PipelineDefinition definition = definition(tenant, "release");

        store.createDefinition(definition);

        assertEquals(
                definition.id(),
                store.findDefinition(tenant, definition.id()).orElseThrow().id());
        assertEquals(
                definition.id(),
                store.findDefinitionByName(tenant, "release").orElseThrow().id());
        assertEquals(1, store.definitions(tenant, "release", null, null, 10, 0).size());
        assertEquals(1, store.countDefinitions(tenant, "release", null, null));
        assertTrue(store.findDefinition(UUID.randomUUID(), definition.id()).isEmpty());
        assertEquals(0, store.countDefinitions(UUID.randomUUID(), null, null, null));
    }

    @Test
    void softDeleteKeepsTheNameButHidesTheDefinitionFromLiveReads() {
        PipelineStore store = store();
        UUID tenant = UUID.randomUUID();
        PipelineDefinition definition = definition(tenant, "soft-delete");
        store.createDefinition(definition);

        assertTrue(store.softDeleteDefinition(tenant, definition.id(), BASE_INSTANT.plusSeconds(1)));

        assertTrue(store.findDefinition(tenant, definition.id()).isEmpty());
        assertTrue(store.findDefinitionIncludingDeleted(tenant, definition.id()).isPresent());
        assertEquals(
                definition.id(),
                store.findDefinitionByName(tenant, "soft-delete").orElseThrow().id(),
                "a soft-deleted name stays reserved");
        assertFalse(store.setDefinitionEnabled(tenant, definition.id(), false, BASE_INSTANT.plusSeconds(2)));
    }

    @Test
    void createRunAllocatesOnceAndReplaysTheIdempotencyKey() {
        PipelineStore store = store();
        UUID tenant = UUID.randomUUID();
        PipelineDefinition definition = definition(tenant, "runs");
        store.createDefinition(definition);

        PipelineRunCreation first = store.createRun(definition, queuedRun(definition, "idem-1"));
        assertFalse(first.replayed());
        assertEquals(1, first.run().runNo());

        PipelineRunCreation replay = store.createRun(definition, queuedRun(definition, "idem-1"));
        assertTrue(replay.replayed());
        assertEquals(first.run().id(), replay.run().id());

        assertTrue(
                store.claimRun(tenant, first.run().id(), 0, "instance-a", BASE_INSTANT.plusSeconds(90), BASE_INSTANT));
        assertTrue(store.finishRun(
                tenant, first.run().id(), 1, PipelineRunStatus.SUCCEEDED, null, null, BASE_INSTANT.plusSeconds(1)));

        PipelineRunCreation second = store.createRun(definition, queuedRun(definition, "idem-2"));
        assertFalse(second.replayed());
        assertEquals(2, second.run().runNo());
        assertEquals(
                first.run().id(),
                store.findRunByIdempotency(tenant, definition.id(), "idem-1")
                        .orElseThrow()
                        .id());
        assertTrue(store.findRunByIdempotency(UUID.randomUUID(), definition.id(), "idem-1")
                .isEmpty());
    }

    @Test
    void aRunIsClaimedFinishedAndOnlyVisibleInsideItsTenant() {
        PipelineStore store = store();
        UUID tenant = UUID.randomUUID();
        PipelineDefinition definition = definition(tenant, "lease");
        store.createDefinition(definition);
        PipelineRun run =
                store.createRun(definition, queuedRun(definition, null)).run();

        assertTrue(store.claimRun(tenant, run.id(), 0, "instance-a", BASE_INSTANT.plusSeconds(90), BASE_INSTANT));
        assertFalse(store.claimRun(tenant, run.id(), 0, "instance-b", BASE_INSTANT.plusSeconds(90), BASE_INSTANT));
        PipelineRun claimed = store.findRun(tenant, run.id()).orElseThrow();
        assertEquals(1, claimed.fencingToken());
        assertEquals("instance-a", claimed.leaseOwnerInstanceId());
        assertEquals(1, store.countActiveRuns(tenant));
        assertTrue(store.findRun(UUID.randomUUID(), run.id()).isEmpty());

        assertFalse(store.finishRun(
                tenant, run.id(), 0, PipelineRunStatus.SUCCEEDED, null, null, BASE_INSTANT.plusSeconds(5)));
        assertTrue(store.finishRun(
                tenant, run.id(), 1, PipelineRunStatus.SUCCEEDED, null, null, BASE_INSTANT.plusSeconds(5)));
        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                store.findRun(tenant, run.id()).orElseThrow().status());
        assertTrue(store.activeRun(tenant, definition.id()).isEmpty());
        assertEquals(0, store.countActiveRuns(tenant));
    }

    @Test
    void runHistoryPagesNeverStarveOlderRuns() {
        PipelineStore store = store();
        UUID tenant = UUID.randomUUID();
        PipelineDefinition definition = definition(tenant, "history");
        store.createDefinition(definition);
        PipelineRun first =
                store.createRun(definition, queuedRun(definition, null)).run();
        claimAndFinish(store, tenant, first, BASE_INSTANT.plusSeconds(1));
        PipelineRun second =
                store.createRun(definition, queuedRun(definition, null)).run();
        claimAndFinish(store, tenant, second, BASE_INSTANT.plusSeconds(2));
        PipelineRun third =
                store.createRun(definition, queuedRun(definition, null)).run();
        claimAndFinish(store, tenant, third, BASE_INSTANT.plusSeconds(3));

        assertEquals(
                3, store.runHistory(tenant, definition.id(), null, 10).records().size());
        assertEquals(
                3,
                store.runHistory(tenant, definition.id(), null, 10)
                        .records()
                        .getFirst()
                        .runNo());
    }

    private static void claimAndFinish(PipelineStore store, UUID tenant, PipelineRun run, Instant endedAt) {
        assertTrue(store.claimRun(tenant, run.id(), 0, "instance-a", endedAt.plusSeconds(90), endedAt));
        assertTrue(store.finishRun(tenant, run.id(), 1, PipelineRunStatus.SUCCEEDED, null, null, endedAt));
    }
}

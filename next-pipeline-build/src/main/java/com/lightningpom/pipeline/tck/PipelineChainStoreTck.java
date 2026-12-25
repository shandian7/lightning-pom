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
import static com.lightningpom.pipeline.tck.support.PipelineTckFixtures.chain;
import static com.lightningpom.pipeline.tck.support.PipelineTckFixtures.definition;
import static com.lightningpom.pipeline.tck.support.PipelineTckFixtures.pendingEvent;
import static com.lightningpom.pipeline.tck.support.PipelineTckFixtures.queuedRun;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.pipeline.core.pipeline.PipelineChainEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineChainStore;
import com.lightningpom.pipeline.core.pipeline.PipelineChainTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Conformance suite for chain configuration and its dispatch outbox.
 *
 * <p>{@code lockDownstream} is the case that motivated this suite: the SQLite statement filtered a
 * soft-deleted definition while the MySQL one did not, and every test stayed green because no suite held
 * the two engines to the same sentence. The remaining cases pin the live/deleted read boundary and the
 * claim-once outbox the reconciler depends on.
 */
public abstract class PipelineChainStoreTck {

    protected abstract PipelineChainStore chains();

    protected abstract PipelineStore pipelines();

    @Test
    void aLiveEdgeRoundTripsAndSoftDeleteHidesItFromTheLiveReads() {
        PipelineChainStore chains = chains();
        PipelineStore pipelines = pipelines();
        UUID tenant = UUID.randomUUID();
        PipelineDefinition upstream = definition(tenant, "chain-upstream");
        PipelineDefinition downstream = definition(tenant, "chain-downstream");
        pipelines.createDefinition(upstream);
        pipelines.createDefinition(downstream);
        PipelineChainTrigger edge = chain(tenant, upstream.id(), downstream.id());
        chains.create(edge);

        assertEquals(edge, chains.find(tenant, edge.id()).orElseThrow());
        assertEquals(
                edge.id(),
                chains.findByEdge(tenant, upstream.id(), downstream.id(), edge.onStatus())
                        .orElseThrow()
                        .id());
        assertEquals(1, chains.graph(tenant).size());
        assertEquals(1, chains.chains(tenant, downstream.id()).size());
        assertEquals(1, chains.enabledForUpstream(tenant, upstream.id()).size());
        assertTrue(chains.find(UUID.randomUUID(), edge.id()).isEmpty());
        assertTrue(chains.graph(UUID.randomUUID()).isEmpty());

        assertTrue(chains.delete(tenant, edge.id(), BASE_INSTANT.plusSeconds(1)));
        assertTrue(chains.find(tenant, edge.id()).isEmpty());
        assertTrue(chains.graph(tenant).isEmpty());
        assertTrue(chains.chains(tenant, downstream.id()).isEmpty());
        assertTrue(chains.enabledForUpstream(tenant, upstream.id()).isEmpty());
        assertTrue(
                chains.findByEdge(tenant, upstream.id(), downstream.id(), edge.onStatus())
                        .isPresent(),
                "the historical edge identity stays readable so a later create can restore it");
    }

    @Test
    void lockDownstreamRefusesASoftDeletedDefinitionOnEveryEngine() {
        PipelineChainStore chains = chains();
        PipelineStore pipelines = pipelines();
        UUID tenant = UUID.randomUUID();
        PipelineDefinition upstream = definition(tenant, "lock-upstream");
        PipelineDefinition downstream = definition(tenant, "lock-downstream");
        pipelines.createDefinition(upstream);
        pipelines.createDefinition(downstream);

        assertTrue(chains.lockDownstream(tenant, downstream.id()));
        assertFalse(chains.lockDownstream(UUID.randomUUID(), downstream.id()));

        assertTrue(pipelines.softDeleteDefinition(tenant, downstream.id(), BASE_INSTANT.plusSeconds(1)));
        assertFalse(
                chains.lockDownstream(tenant, downstream.id()),
                "a soft-deleted definition must not be locked as a downstream target on any dialect");
    }

    @Test
    void aDisabledEdgeStaysInTheGraphButNotInTheEnabledRead() {
        PipelineChainStore chains = chains();
        PipelineStore pipelines = pipelines();
        UUID tenant = UUID.randomUUID();
        PipelineDefinition upstream = definition(tenant, "disabled-upstream");
        PipelineDefinition downstream = definition(tenant, "disabled-downstream");
        pipelines.createDefinition(upstream);
        pipelines.createDefinition(downstream);
        PipelineChainTrigger disabled = chain(tenant, upstream.id(), downstream.id(), false);
        chains.create(disabled);

        assertEquals(1, chains.graph(tenant).size());
        assertTrue(chains.enabledForUpstream(tenant, upstream.id()).isEmpty());
    }

    @Test
    void eventsAreUniqueTenantScopedAndClaimedExactlyOnce() {
        PipelineChainStore chains = chains();
        PipelineStore pipelines = pipelines();
        UUID tenant = UUID.randomUUID();
        PipelineDefinition upstream = definition(tenant, "event-upstream");
        PipelineDefinition downstream = definition(tenant, "event-downstream");
        pipelines.createDefinition(upstream);
        pipelines.createDefinition(downstream);
        PipelineChainTrigger edge = chain(tenant, upstream.id(), downstream.id());
        chains.create(edge);
        PipelineRun upstreamRun =
                pipelines.createRun(upstream, queuedRun(upstream, null)).run();
        PipelineChainEvent event = pendingEvent(edge, upstreamRun.id());

        assertTrue(chains.createEvent(event));
        assertFalse(chains.createEvent(event), "one edge fires once per upstream run");
        assertEquals(
                1,
                chains.events(tenant, upstreamRun.id(), PageRequest.of(1, 10)).total());
        assertEquals(
                0,
                chains.events(UUID.randomUUID(), upstreamRun.id(), PageRequest.of(1, 10))
                        .total());
        assertEquals(
                1,
                chains.eventsForChain(tenant, edge.id(), PageRequest.of(1, 10)).total());

        PipelineChainEvent claimed = chains.claimDueEvents(BASE_INSTANT, BASE_INSTANT.plusSeconds(30), 1000).stream()
                .filter(candidate -> candidate.id().equals(event.id()))
                .findFirst()
                .orElseThrow();
        assertEquals(1, claimed.attempts());
        assertTrue(claimed.claimToken() != null);
        assertTrue(chains.claimDueEvents(BASE_INSTANT, BASE_INSTANT.plusSeconds(30), 1000).stream()
                .noneMatch(candidate -> candidate.id().equals(event.id())));

        PipelineChainEvent reclaimed =
                chains.claimDueEvents(BASE_INSTANT.plusSeconds(31), BASE_INSTANT.plusSeconds(61), 1000).stream()
                        .filter(candidate -> candidate.id().equals(event.id()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(2, reclaimed.attempts());
        // The downstream id is a real row: InnoDB and PostgreSQL enforce the event's foreign key to
        // pipeline_run, and SQLite - whose enforcement is off unless the connection asks for it - must not be
        // the only reason this sentence looked fine.
        PipelineRun downstreamRun = pipelines
                .createRun(downstream, queuedRun(downstream, "event-downstream-run"))
                .run();
        assertTrue(chains.startEvent(
                tenant, event.id(), reclaimed.claimToken(), downstreamRun.id(), BASE_INSTANT.plusSeconds(31)));
    }
}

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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.core.pipeline.PipelineChainEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineChainStore;
import com.lightningpom.pipeline.core.pipeline.PipelineChainTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

/** SQLite semantics for chain soft deletion, tenant scope and outbox CAS. */
class JdbcPipelineChainStoreTest {

    private static final Instant AT = Instant.parse("2026-11-28T10:00:00Z");
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID OTHER_TENANT = UUID.randomUUID();

    @Test
    void chainsRoundTripSoftDeleteAndRestoreTheirHistoricalIdentity(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("chain.db"))) {
            PipelineChainStore chains = new JdbcPipelineChainStore(fixture.jdbc(), DatabaseVendor.SQLITE);
            PipelineStore runs = new JdbcPipelineStore(
                    fixture.jdbc(),
                    DatabaseVendor.SQLITE,
                    new org.springframework.jdbc.datasource.DataSourceTransactionManager(fixture.dataSource()));
            UUID upstream = UUID.randomUUID();
            UUID downstream = UUID.randomUUID();
            runs.createDefinition(definition(upstream));
            runs.createDefinition(definition(downstream));
            PipelineChainTrigger chain = chain(upstream, downstream);
            chains.create(chain);

            assertEquals(chain, chains.find(TENANT, chain.id()).orElseThrow());
            assertEquals(1, chains.chains(TENANT, downstream).size());
            assertTrue(chains.find(OTHER_TENANT, chain.id()).isEmpty());
            assertTrue(chains.lockDownstream(TENANT, downstream));
            assertFalse(chains.lockDownstream(OTHER_TENANT, downstream));

            assertTrue(chains.delete(TENANT, chain.id(), AT.plusSeconds(1)));
            assertTrue(chains.find(TENANT, chain.id()).isEmpty());
            assertTrue(chains.graph(TENANT).isEmpty());
            assertTrue(chains.findByEdge(TENANT, upstream, downstream, chain.onStatus())
                    .isPresent());

            PipelineChainTrigger restored = new PipelineChainTrigger(
                    chain.id(),
                    TENANT,
                    upstream,
                    downstream,
                    null,
                    Map.of("env", "'prod'"),
                    chain.onStatus(),
                    "true",
                    PipelineChainTrigger.OnBusy.QUEUE,
                    120,
                    null,
                    true,
                    chain.createdBy(),
                    chain.createdAt(),
                    "operator",
                    AT.plusSeconds(2),
                    null);
            chains.create(restored);
            PipelineChainTrigger loaded = chains.find(TENANT, chain.id()).orElseThrow();
            assertEquals(chain.createdAt(), loaded.createdAt());
            assertEquals(Map.of("env", "'prod'"), loaded.parameterMapping());
            assertEquals(PipelineChainTrigger.OnBusy.QUEUE, loaded.onBusy());
            assertNull(loaded.deletedAt());
        }
    }

    @Test
    void eventsAreUniqueTenantScopedAndMoveThroughClaimRetryAndStart(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("chain-events.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            PipelineStore runs = new JdbcPipelineStore(
                    jdbc,
                    DatabaseVendor.SQLITE,
                    new org.springframework.jdbc.datasource.DataSourceTransactionManager(fixture.dataSource()));
            PipelineChainStore chains = new JdbcPipelineChainStore(jdbc, DatabaseVendor.SQLITE);
            PipelineDefinition definition = definition();
            runs.createDefinition(definition);
            PipelineRun upstream = runs.createRun(definition, run(definition)).run();
            assertTrue(runs.claimRun(TENANT, upstream.id(), 0, "owner", AT.plusSeconds(90), AT));
            assertTrue(runs.finishRun(TENANT, upstream.id(), 1, PipelineRunStatus.SUCCEEDED, null, null, AT));
            PipelineChainTrigger chain = chain(definition.id(), UUID.randomUUID());
            chains.create(chain);
            PipelineChainEvent event = event(chain, upstream);

            assertTrue(chains.createEvent(event));
            assertFalse(chains.createEvent(event));
            assertEquals(
                    0,
                    chains.events(OTHER_TENANT, upstream.id(), PageRequest.of(1, 10))
                            .total());
            assertEquals(
                    1,
                    chains.events(TENANT, upstream.id(), PageRequest.of(1, 10)).total());
            assertEquals(1, chains.terminalRunsAwaitingChain(AT, null, null, 10).size());
            assertTrue(chains.markChainEnqueued(TENANT, upstream.id(), AT));
            assertFalse(chains.markChainEnqueued(TENANT, upstream.id(), AT));
            assertTrue(chains.terminalRunsAwaitingChain(AT, null, null, 10).isEmpty());
            assertTrue(chains.terminalRunsAwaitingChain(AT, null, null, 10).isEmpty());

            assertEquals(List.of(event), chains.dueEvents(AT, 10));
            assertTrue(chains.claimEvent(TENANT, event.id(), "token-a", AT.plusSeconds(30), AT));
            assertFalse(chains.claimEvent(TENANT, event.id(), "token-b", AT.plusSeconds(30), AT));
            assertEquals(
                    1, storedEvent(chains, upstream, event.id()).orElseThrow().attempts());
            assertTrue(chains.dueEvents(AT, 10).isEmpty());
            assertTrue(chains.claimEvent(TENANT, event.id(), "token-c", AT.plusSeconds(60), AT.plusSeconds(31)));
            assertFalse(chains.startEvent(TENANT, event.id(), "token-a", UUID.randomUUID(), AT.plusSeconds(31)));
            assertTrue(chains.startEvent(TENANT, event.id(), "token-c", UUID.randomUUID(), AT.plusSeconds(31)));
            assertEquals(
                    PipelineChainEvent.State.STARTED,
                    storedEvent(chains, upstream, event.id()).orElseThrow().state());
            assertTrue(chains.dueEvents(AT.plusSeconds(60), 10).isEmpty());
        }
    }

    @Test
    void claimDueEventsClaimsOnceAndReclaimsAnExpiredLease(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("chain-claim.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            PipelineStore runs = new JdbcPipelineStore(
                    jdbc,
                    DatabaseVendor.SQLITE,
                    new org.springframework.jdbc.datasource.DataSourceTransactionManager(fixture.dataSource()));
            PipelineChainStore chains = new JdbcPipelineChainStore(jdbc, DatabaseVendor.SQLITE);
            PipelineDefinition definition = definition();
            runs.createDefinition(definition);
            PipelineRun upstream = runs.createRun(definition, run(definition)).run();
            PipelineChainTrigger chain = chain(definition.id(), UUID.randomUUID());
            chains.create(chain);
            PipelineChainEvent event = event(chain, upstream);
            assertTrue(chains.createEvent(event));

            List<PipelineChainEvent> first = chains.claimDueEvents(AT, AT.plusSeconds(30), 10);
            assertEquals(1, first.size());
            assertEquals(1, first.getFirst().attempts());
            assertTrue(first.getFirst().claimToken() != null);
            assertTrue(chains.claimDueEvents(AT, AT.plusSeconds(30), 10).isEmpty());
            assertEquals(
                    1, storedEvent(chains, upstream, event.id()).orElseThrow().attempts());

            List<PipelineChainEvent> again = chains.claimDueEvents(AT.plusSeconds(31), AT.plusSeconds(61), 10);
            assertEquals(1, again.size());
            assertEquals(2, again.getFirst().attempts());
            assertEquals(
                    2, storedEvent(chains, upstream, event.id()).orElseThrow().attempts());
            assertEquals(
                    1,
                    chains.eventsForChain(TENANT, chain.id(), PageRequest.of(1, 10))
                            .total());
            assertEquals(
                    0,
                    chains.eventsForChain(OTHER_TENANT, chain.id(), PageRequest.of(1, 10))
                            .total());
        }
    }

    @Test
    void skipFailRetryAndRetentionOnlyTouchTerminalEvents(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("chain-terminal.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            PipelineStore runs = new JdbcPipelineStore(
                    jdbc,
                    DatabaseVendor.SQLITE,
                    new org.springframework.jdbc.datasource.DataSourceTransactionManager(fixture.dataSource()));
            PipelineChainStore chains = new JdbcPipelineChainStore(jdbc, DatabaseVendor.SQLITE);
            PipelineDefinition definition = definition();
            runs.createDefinition(definition);
            PipelineRun upstream = runs.createRun(definition, run(definition)).run();
            PipelineChainTrigger skippedChain = chain(definition.id(), UUID.randomUUID());
            PipelineChainTrigger failedChain = chain(definition.id(), UUID.randomUUID());
            PipelineChainTrigger pendingChain = chain(definition.id(), UUID.randomUUID());
            chains.create(skippedChain);
            chains.create(failedChain);
            chains.create(pendingChain);
            PipelineChainEvent skipped = event(skippedChain, upstream);
            PipelineChainEvent failed = event(failedChain, upstream);
            PipelineChainEvent pending = event(pendingChain, upstream);
            assertTrue(chains.createEvent(skipped));
            assertTrue(chains.createEvent(failed));
            assertTrue(chains.createEvent(pending));
            assertTrue(chains.claimEvent(TENANT, skipped.id(), "skip", AT.plusSeconds(30), AT));
            assertTrue(chains.claimEvent(TENANT, failed.id(), "fail", AT.plusSeconds(30), AT));
            assertTrue(chains.skipEvent(TENANT, skipped.id(), "skip", "CHAIN_STALE", AT));
            assertTrue(chains.failEvent(TENANT, failed.id(), "fail", "DISPATCH_FAILED", AT));
            assertTrue(chains.claimEvent(TENANT, pending.id(), "retry", AT.plusSeconds(30), AT));
            assertTrue(chains.retryEvent(TENANT, pending.id(), "retry", 2, AT.plusSeconds(5), AT));
            assertEquals(
                    2, storedEvent(chains, upstream, pending.id()).orElseThrow().attempts());

            assertEquals(2, chains.deleteEventsBefore(AT.plusSeconds(1)));
            assertTrue(storedEvent(chains, upstream, pending.id()).isPresent());
            assertTrue(storedEvent(chains, upstream, skipped.id()).isEmpty());
            assertTrue(storedEvent(chains, upstream, failed.id()).isEmpty());
        }
    }

    private static PipelineChainTrigger chain(UUID upstream, UUID downstream) {
        return new PipelineChainTrigger(
                UUID.randomUUID(),
                TENANT,
                upstream,
                downstream,
                null,
                Map.of(),
                PipelineChainTrigger.OnStatus.SUCCEEDED,
                null,
                PipelineChainTrigger.OnBusy.SKIP,
                3600,
                null,
                true,
                "owner",
                AT,
                "owner",
                AT,
                null);
    }

    private static PipelineChainEvent event(PipelineChainTrigger chain, PipelineRun upstream) {
        return new PipelineChainEvent(
                TENANT,
                UUID.randomUUID(),
                chain.id(),
                chain.upstreamDefinitionId(),
                chain.downstreamDefinitionId(),
                upstream.id(),
                PipelineRunStatus.SUCCEEDED,
                chain.onStatus(),
                PipelineChainEvent.State.PENDING,
                null,
                null,
                0,
                AT,
                null,
                null,
                AT,
                AT);
    }

    private static Optional<PipelineChainEvent> storedEvent(
            PipelineChainStore chains, PipelineRun upstream, UUID eventId) {
        return chains.events(TENANT, upstream.id(), PageRequest.of(1, 200)).records().stream()
                .filter(event -> event.id().equals(eventId))
                .findFirst();
    }

    private static PipelineDefinition definition() {
        return definition(UUID.randomUUID());
    }

    private static PipelineDefinition definition(UUID id) {
        return new PipelineDefinition(
                id,
                TENANT,
                "chain-" + id,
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
                new PipelineDefinitionOptions(2, 8, 100, PipelineFailurePolicy.STOP_PIPELINE, 86400, List.of(), null));
    }

    private static PipelineRun run(PipelineDefinition definition) {
        PipelineDefinitionSnapshot snapshot = PipelineDefinitionSnapshot.ofAll(definition);
        return new PipelineRun(
                UUID.randomUUID(),
                TENANT,
                definition.id(),
                1,
                PipelineJson.writeSnapshot(snapshot),
                1,
                PipelineRunStatus.QUEUED,
                PipelineTriggerSource.MANUAL,
                "owner",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                0,
                AT,
                AT,
                PipelineRunExecution.v2(
                        "definition:" + definition.id(),
                        "{}",
                        PipelineQueueState.WAITING,
                        5,
                        AT,
                        AT.plusSeconds(3600)));
    }
}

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
package com.lightningpom.pipeline.controlplane.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.pipeline.core.pipeline.PipelineChainEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineChainStore;
import com.lightningpom.pipeline.core.pipeline.PipelineChainTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineChainValidator;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevisionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineExecutionMode;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStartResult;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import com.lightningpom.pipeline.core.usecase.RunPipelineDeps;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineChainStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineDefinitionRevisionStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineGrantStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineStore;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.tx.SpringUnitOfWork;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/** Real SQLite coverage for terminal outbox, idempotent dispatch, busy policies and lineage guards. */
class PipelineChainReconcilerTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");
    private static final Principal OWNER = new Principal("owner-1", TENANT, Set.of(Role.OWNER));
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @TempDir
    Path directory;

    private Fixture fixture;

    @BeforeEach
    void setUp() {
        fixture = new Fixture(directory.resolve("chain-" + UUID.randomUUID() + ".db"));
    }

    @AfterEach
    void tearDown() {
        fixture.close();
    }

    @Test
    void terminalRunEnqueuesOnceAndDispatchStartsOneMappedDownstreamRun() {
        PipelineDefinition upstream = fixture.definition("upstream", true);
        PipelineDefinition downstream = fixture.definition("downstream", true);
        PipelineChainTrigger chain = fixture.chain(upstream, downstream, PipelineChainTrigger.OnBusy.SKIP, 3600);
        fixture.chains.create(chain);
        PipelineRun run = fixture.start(upstream, Map.of("env", "prod"), "manual-upstream");
        fixture.claim(run);
        fixture.runs.setRunOutputs(TENANT.value(), run.id(), "{\"digest\":\"abc\"}", NOW);
        assertTrue(fixture.runs.finishRun(TENANT.value(), run.id(), 1, PipelineRunStatus.SUCCEEDED, null, null, NOW));

        fixture.outbox.enqueue(TENANT.value(), run.id(), NOW);
        fixture.outbox.enqueue(TENANT.value(), run.id(), NOW);
        PipelineChainEvent event = onlyEvent(run.id());
        assertEquals(PipelineChainEvent.State.PENDING, event.state());
        assertNotNull(fixture.runs
                .findRun(TENANT.value(), run.id())
                .orElseThrow()
                .execution()
                .chainEnqueuedAt());

        fixture.reconciler.dispatchDue(NOW);
        PipelineChainEvent started = onlyEvent(run.id());
        assertEquals(PipelineChainEvent.State.STARTED, started.state());
        assertNotNull(started.downstreamRunId());
        PipelineRun downstreamRun =
                fixture.runs.findRun(TENANT.value(), started.downstreamRunId()).orElseThrow();
        assertEquals(PipelineTriggerSource.CHAIN, downstreamRun.triggerSource());
        assertEquals("pipeline-chain:" + chain.id(), downstreamRun.triggeredBy());
        assertEquals("chain:" + event.id(), downstreamRun.idempotencyKey());
        assertEquals(1, downstreamRun.execution().chainDepth());
        assertEquals(run.id(), downstreamRun.execution().parentRunId());
        assertEquals(run.id(), downstreamRun.execution().rootRunId());
        assertTrue(downstreamRun.execution().parametersJson().contains("\"env\":\"prod\""));

        fixture.reconciler.dispatchDue(NOW);
        assertEquals(
                1,
                fixture.runs
                        .runHistory(TENANT.value(), downstream.id(), null, 20)
                        .records()
                        .size());
    }

    @Test
    void chainDispatchP99StaysBelowThirtySeconds() throws IOException {
        PipelineDefinition upstream = fixture.definition("perf-upstream", true);
        PipelineDefinition downstream = fixture.definition("perf-downstream", true);
        fixture.chains.create(fixture.chain(upstream, downstream, PipelineChainTrigger.OnBusy.QUEUE, 3600));
        long[] samples = new long[100];
        for (int index = 0; index < samples.length; index++) {
            PipelineRun run = fixture.terminal(upstream, 0);
            fixture.outbox.enqueue(TENANT.value(), run.id(), NOW);
            long started = System.nanoTime();
            fixture.reconciler.dispatchDue(NOW);
            samples[index] = System.nanoTime() - started;
            assertEquals(PipelineChainEvent.State.STARTED, onlyEvent(run.id()).state());
        }
        Arrays.sort(samples);
        long p99 = samples[98];
        Files.writeString(
                Path.of("target", "pipeline-chain-slo.tsv"),
                "chain_dispatch_p99_ms\t" + p99 / 1_000_000 + "\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING);
        assertTrue(p99 < Duration.ofSeconds(30).toNanos(), "chain dispatch p99 was " + p99 / 1_000_000 + "ms");
    }

    @Test
    void busyDownstreamSkipsOrQueuesAccordingToTheEdge() {
        PipelineDefinition upstream = fixture.definition("skip-upstream", true);
        PipelineDefinition downstream = fixture.definition("skip-downstream", true);
        fixture.chains.create(fixture.chain(upstream, downstream, PipelineChainTrigger.OnBusy.SKIP, 3600));
        fixture.start(downstream, Map.of("env", "prod"), "already-active");
        PipelineRun run = fixture.terminal(upstream, 0);
        fixture.outbox.enqueue(TENANT.value(), run.id(), NOW);

        fixture.reconciler.dispatchDue(NOW);
        assertEquals(PipelineChainEvent.State.SKIPPED, onlyEvent(run.id()).state());
        assertEquals("DOWNSTREAM_ACTIVE", onlyEvent(run.id()).reason());
        assertEquals(
                1,
                fixture.runs
                        .runHistory(TENANT.value(), downstream.id(), null, 20)
                        .records()
                        .size());

        PipelineDefinition queuedUpstream = fixture.definition("queue-upstream", true);
        PipelineDefinition queuedDownstream = fixture.definition("queue-downstream", true);
        fixture.chains.create(fixture.chain(queuedUpstream, queuedDownstream, PipelineChainTrigger.OnBusy.QUEUE, 3600));
        fixture.start(queuedDownstream, Map.of("env", "prod"), "queue-active");
        PipelineRun queuedSource = fixture.terminal(queuedUpstream, 0);
        fixture.outbox.enqueue(TENANT.value(), queuedSource.id(), NOW);
        fixture.reconciler.dispatchDue(NOW);
        assertEquals(
                PipelineChainEvent.State.STARTED, onlyEvent(queuedSource.id()).state());
        assertEquals(
                2,
                fixture.runs
                        .runHistory(TENANT.value(), queuedDownstream.id(), null, 20)
                        .records()
                        .size());
        assertEquals(2, fixture.chains.queuedRunCount(TENANT.value(), queuedDownstream.id()));
    }

    @Test
    void retargetedChainsDoNotDispatchAnAlreadyCreatedEventToTheOldTarget() {
        PipelineDefinition upstream = fixture.definition("retarget-upstream", true);
        PipelineDefinition oldDownstream = fixture.definition("old-downstream", true);
        PipelineDefinition newDownstream = fixture.definition("new-downstream", true);
        PipelineChainTrigger chain = fixture.chain(upstream, oldDownstream, PipelineChainTrigger.OnBusy.SKIP, 3600);
        fixture.chains.create(chain);
        PipelineRun run = fixture.terminal(upstream, 0);
        fixture.outbox.enqueue(TENANT.value(), run.id(), NOW);
        PipelineChainTrigger retargeted = new PipelineChainTrigger(
                chain.id(),
                TENANT.value(),
                upstream.id(),
                newDownstream.id(),
                null,
                chain.parameterMapping(),
                chain.onStatus(),
                null,
                chain.onBusy(),
                3600,
                null,
                true,
                "owner",
                NOW,
                "owner",
                NOW,
                null);
        assertTrue(fixture.chains.update(retargeted));

        fixture.reconciler.dispatchDue(NOW);

        assertEquals("CHAIN_STATUS_CHANGED", onlyEvent(run.id()).reason());
        assertTrue(fixture.runs
                .runHistory(TENANT.value(), oldDownstream.id(), null, 20)
                .records()
                .isEmpty());
        assertTrue(fixture.runs
                .runHistory(TENANT.value(), newDownstream.id(), null, 20)
                .records()
                .isEmpty());
    }

    @Test
    void staleDepthCycleAndInvalidPayloadEventsAreSkippedWithReasons() {
        PipelineDefinition staleUpstream = fixture.definition("stale-upstream", true);
        PipelineDefinition staleDownstream = fixture.definition("stale-downstream", true);
        fixture.chains.create(fixture.chain(staleUpstream, staleDownstream, PipelineChainTrigger.OnBusy.SKIP, 1));
        PipelineRun stale = fixture.terminal(staleUpstream, 0);
        fixture.outbox.enqueue(TENANT.value(), stale.id(), NOW);
        fixture.reconciler.dispatchDue(NOW.plusSeconds(2));
        assertEquals("CHAIN_STALE", onlyEvent(stale.id()).reason());

        PipelineDefinition deepUpstream = fixture.definition("deep-upstream", true);
        PipelineDefinition deepDownstream = fixture.definition("deep-downstream", true);
        fixture.chains.create(fixture.chain(deepUpstream, deepDownstream, PipelineChainTrigger.OnBusy.SKIP, 3600));
        PipelineRun deep = fixture.terminal(deepUpstream, PipelineChainValidator.MAX_CHAIN_DEPTH);
        fixture.outbox.enqueue(TENANT.value(), deep.id(), NOW);
        fixture.reconciler.dispatchDue(NOW);
        assertEquals("CHAIN_DEPTH_EXCEEDED", onlyEvent(deep.id()).reason());

        PipelineDefinition ancestor = fixture.definition("ancestor", true);
        PipelineDefinition cyclicUpstream = fixture.definition("cyclic-upstream", true);
        PipelineDefinition cyclicDownstream = fixture.definition("cyclic-downstream", true);
        PipelineRun ancestorRun = fixture.start(ancestor, Map.of("env", "prod"), "ancestor");
        PipelineRun cyclic = fixture.terminal(cyclicUpstream, 0, ancestorRun.id(), ancestorRun.id());
        fixture.chains.create(fixture.chain(cyclicUpstream, ancestor, PipelineChainTrigger.OnBusy.SKIP, 3600));
        fixture.outbox.enqueue(TENANT.value(), cyclic.id(), NOW);
        fixture.reconciler.dispatchDue(NOW);
        assertEquals("CHAIN_CYCLE", onlyEvent(cyclic.id()).reason());

        PipelineDefinition invalidUpstream = fixture.definition("invalid-upstream", true);
        PipelineDefinition invalidDownstream = fixture.definition("invalid-downstream", true);
        PipelineChainTrigger invalid =
                fixture.chain(invalidUpstream, invalidDownstream, PipelineChainTrigger.OnBusy.SKIP, 3600);
        PipelineChainTrigger badMapping = new PipelineChainTrigger(
                invalid.id(),
                TENANT.value(),
                invalidUpstream.id(),
                invalidDownstream.id(),
                null,
                Map.of("env", "params.missing"),
                invalid.onStatus(),
                null,
                invalid.onBusy(),
                3600,
                null,
                true,
                "owner",
                NOW,
                "owner",
                NOW,
                null);
        fixture.chains.create(badMapping);
        PipelineRun invalidRun = fixture.terminal(invalidUpstream, 0);
        fixture.outbox.enqueue(TENANT.value(), invalidRun.id(), NOW);
        fixture.reconciler.dispatchDue(NOW);
        assertEquals("CHAIN_PAYLOAD_INVALID", onlyEvent(invalidRun.id()).reason());
        assertNull(onlyEvent(invalidRun.id()).downstreamRunId());
    }

    @Test
    void invalidConditionsCreateAuditedSkippedOutboxRows() {
        PipelineDefinition upstream = fixture.definition("condition-upstream", true);
        PipelineDefinition downstream = fixture.definition("condition-downstream", true);
        PipelineChainTrigger base = fixture.chain(upstream, downstream, PipelineChainTrigger.OnBusy.SKIP, 3600);
        PipelineChainTrigger conditional = new PipelineChainTrigger(
                base.id(),
                TENANT.value(),
                upstream.id(),
                downstream.id(),
                null,
                Map.of(),
                base.onStatus(),
                "outputs.missing + 1 > 0",
                base.onBusy(),
                3600,
                null,
                true,
                "owner",
                NOW,
                "owner",
                NOW,
                null);
        fixture.chains.create(conditional);
        PipelineRun run = fixture.terminal(upstream, 0);

        fixture.outbox.enqueue(TENANT.value(), run.id(), NOW);

        assertEquals(PipelineChainEvent.State.SKIPPED, onlyEvent(run.id()).state());
        assertEquals("CHAIN_PAYLOAD_INVALID", onlyEvent(run.id()).reason());
        verify(fixture.audit).append(argThat(event -> event.action().equals("pipeline.chain.skip")));
    }

    @Test
    void statusMismatchDisabledChainsAndDryRunsDoNotStartDownstreamWork() {
        PipelineDefinition upstream = fixture.definition("status-upstream", true);
        PipelineDefinition downstream = fixture.definition("status-downstream", true);
        PipelineChainTrigger failed = fixture.chain(upstream, downstream, PipelineChainTrigger.OnBusy.SKIP, 3600);
        PipelineChainTrigger onFailure = new PipelineChainTrigger(
                failed.id(),
                TENANT.value(),
                upstream.id(),
                downstream.id(),
                null,
                Map.of(),
                PipelineChainTrigger.OnStatus.FAILED,
                null,
                failed.onBusy(),
                3600,
                null,
                true,
                "owner",
                NOW,
                "owner",
                NOW,
                null);
        fixture.chains.create(onFailure);
        PipelineRun succeeded = fixture.terminal(upstream, 0);
        fixture.outbox.enqueue(TENANT.value(), succeeded.id(), NOW);
        assertTrue(fixture.chains
                .events(TENANT.value(), succeeded.id(), PageRequest.of(1, 10))
                .records()
                .isEmpty());

        PipelineDefinition disabledUpstream = fixture.definition("disabled-upstream", true);
        PipelineDefinition disabledDownstream = fixture.definition("disabled-downstream", true);
        PipelineChainTrigger disabled =
                fixture.chain(disabledUpstream, disabledDownstream, PipelineChainTrigger.OnBusy.SKIP, 3600);
        PipelineChainTrigger off = new PipelineChainTrigger(
                disabled.id(),
                TENANT.value(),
                disabledUpstream.id(),
                disabledDownstream.id(),
                null,
                Map.of(),
                disabled.onStatus(),
                null,
                disabled.onBusy(),
                3600,
                null,
                false,
                "owner",
                NOW,
                "owner",
                NOW,
                null);
        fixture.chains.create(off);
        PipelineRun disabledRun = fixture.terminal(disabledUpstream, 0);
        fixture.outbox.enqueue(TENANT.value(), disabledRun.id(), NOW);
        assertTrue(fixture.chains
                .events(TENANT.value(), disabledRun.id(), PageRequest.of(1, 10))
                .records()
                .isEmpty());

        PipelineDefinition dryUpstream = fixture.definition("dry-upstream", true);
        PipelineDefinition dryDownstream = fixture.definition("dry-downstream", true);
        fixture.chains.create(fixture.chain(dryUpstream, dryDownstream, PipelineChainTrigger.OnBusy.SKIP, 3600));
        PipelineStartResult dryStart =
                fixture.starts.startDryRun(OWNER, TENANT, dryUpstream.id(), Map.of("env", "prod"), 5, "dry", NOW);
        fixture.claim(dryStart.run());
        assertTrue(fixture.runs.finishRun(
                TENANT.value(), dryStart.run().id(), 1, PipelineRunStatus.SUCCEEDED, null, null, NOW));
        fixture.outbox.enqueue(TENANT.value(), dryStart.run().id(), NOW);
        assertTrue(fixture.chains
                .events(TENANT.value(), dryStart.run().id(), PageRequest.of(1, 10))
                .records()
                .isEmpty());
        assertFalse(fixture.runs
                        .runHistory(TENANT.value(), dryDownstream.id(), null, 20)
                        .records()
                        .size()
                > 0);
    }

    private PipelineChainEvent onlyEvent(UUID runId) {
        List<PipelineChainEvent> events = fixture.chains
                .events(TENANT.value(), runId, PageRequest.of(1, 10))
                .records();
        assertEquals(1, events.size());
        return events.getFirst();
    }

    private static final class Fixture implements AutoCloseable {
        private final HikariDataSource dataSource;
        private final DataSourceTransactionManager transactions;
        private final SpringUnitOfWork unitOfWork;
        private final PipelineStore runs;
        private final PipelineChainStore chains;
        private final PipelineDefinitionRevisionStore revisions;
        private final AuditRecorder audit = mock(AuditRecorder.class);
        private final RunPipelineUseCase starts;
        private final PipelineChainOutbox outbox;
        private final PipelineChainReconciler reconciler;

        private Fixture(Path database) {
            HikariConfig config = new HikariConfig();
            config.setJdbcUrl("jdbc:sqlite:" + database);
            config.setMaximumPoolSize(4);
            dataSource = new HikariDataSource(config);
            new FlywayMigrator(dataSource);
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            transactions = new DataSourceTransactionManager(dataSource);
            unitOfWork = new SpringUnitOfWork(transactions);
            runs = new JdbcPipelineStore(jdbc, DatabaseVendor.SQLITE, transactions);
            chains = new JdbcPipelineChainStore(jdbc, DatabaseVendor.SQLITE);
            revisions = new JdbcPipelineDefinitionRevisionStore(jdbc, DatabaseVendor.SQLITE);
            PipelineFeatures features =
                    new PipelineFeatures(true, true, true, true, false, false, true, true, false, false, false);
            starts = new RunPipelineUseCase(RunPipelineDeps.minimal(
                            runs,
                            runs,
                            runs,
                            mock(PipelineValidator.class),
                            audit,
                            unitOfWork,
                            Duration.ofSeconds(60),
                            Duration.ofSeconds(60))
                    .withFeatures(features));
            outbox = new PipelineChainOutbox(
                    runs, chains, features, unitOfWork, audit, new PipelineMetrics(new SimpleMeterRegistry()), CLOCK);
            reconciler = new PipelineChainReconciler(
                    chains,
                    runs,
                    revisions,
                    new JdbcPipelineGrantStore(jdbc, DatabaseVendor.SQLITE),
                    starts,
                    features,
                    audit,
                    unitOfWork,
                    new PipelineMetrics(new SimpleMeterRegistry()),
                    CLOCK,
                    Duration.ofSeconds(60),
                    Duration.ofDays(30),
                    Duration.ofSeconds(1),
                    16,
                    false);
        }

        private PipelineDefinition definition(String name, boolean enabled) {
            PipelineDefinition definition = new PipelineDefinition(
                    UUID.randomUUID(),
                    TENANT.value(),
                    name,
                    "",
                    enabled,
                    1,
                    1,
                    "owner",
                    NOW,
                    "owner",
                    NOW,
                    null,
                    List.of(),
                    new PipelineDefinitionOptions(
                            2,
                            8,
                            100,
                            PipelineFailurePolicy.STOP_PIPELINE,
                            86400,
                            List.of(new PipelineParameter(
                                    "env", PipelineParameter.Type.STRING, true, null, List.of(), "", false)),
                            null));
            runs.createDefinition(definition);
            return definition;
        }

        private PipelineChainTrigger chain(
                PipelineDefinition upstream,
                PipelineDefinition downstream,
                PipelineChainTrigger.OnBusy onBusy,
                int ttl) {
            return new PipelineChainTrigger(
                    UUID.randomUUID(),
                    TENANT.value(),
                    upstream.id(),
                    downstream.id(),
                    null,
                    Map.of("env", "params.env"),
                    PipelineChainTrigger.OnStatus.SUCCEEDED,
                    null,
                    onBusy,
                    ttl,
                    null,
                    true,
                    "owner",
                    NOW,
                    "owner",
                    NOW,
                    null);
        }

        private PipelineRun start(PipelineDefinition definition, Map<String, Object> parameters, String key) {
            return starts.start(OWNER, TENANT, definition.id(), parameters, 5, key, NOW)
                    .run();
        }

        private PipelineRun terminal(PipelineDefinition definition, int chainDepth) {
            return terminal(definition, chainDepth, null, null);
        }

        private PipelineRun terminal(PipelineDefinition definition, int chainDepth, UUID parentRunId, UUID rootRunId) {
            PipelineDefinitionSnapshot snapshot = PipelineDefinitionSnapshot.ofAll(definition);
            PipelineRun requested = new PipelineRun(
                    UUID.randomUUID(),
                    TENANT.value(),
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
                    NOW,
                    NOW,
                    new PipelineRunExecution(
                            parentRunId,
                            rootRunId,
                            null,
                            0,
                            chainDepth,
                            null,
                            "{\"env\":\"prod\"}",
                            "{}",
                            "definition:" + definition.id(),
                            PipelineQueueState.WAITING,
                            5,
                            NOW,
                            NOW.plusSeconds(3600),
                            null,
                            1,
                            2,
                            PipelineExecutionMode.EXECUTE));
            PipelineRun created = runs.createRun(definition, requested).run();
            claim(created);
            assertTrue(runs.finishRun(TENANT.value(), created.id(), 1, PipelineRunStatus.SUCCEEDED, null, null, NOW));
            return created;
        }

        private void claim(PipelineRun run) {
            assertTrue(runs.claimRun(TENANT.value(), run.id(), 0, "owner", NOW.plusSeconds(90), NOW));
        }

        @Override
        public void close() {
            dataSource.close();
        }
    }
}

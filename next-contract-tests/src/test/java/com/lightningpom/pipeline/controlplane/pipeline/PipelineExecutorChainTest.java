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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.controlplane.session.PipelineProgressEvent;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelKind;
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.pipeline.client.CommandRun;
import com.lightningpom.pipeline.client.CommandRunStore;
import com.lightningpom.pipeline.client.RunScriptUseCase;
import com.lightningpom.pipeline.client.Script;
import com.lightningpom.pipeline.client.ScriptStore;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineApproval;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelResult;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevision;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineMatrix;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineOutput;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueItem;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineRepeat;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineStageOrchestration;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineSubPipelineCallResolver;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import com.lightningpom.pipeline.core.usecase.RunPipelineDeps;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import com.lightningpom.pipeline.core.usecase.StartBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.StartBuildRunUseCase;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineAdmissionStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineCrossTenantArtifactLinkStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineCrossTenantRunLinkStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineDefinitionRevisionStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineGrantStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineSubRunEventStore;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.tx.SpringUnitOfWork;
import com.lightningpom.protocol.StageExitAck;
import com.lightningpom.protocol.StageExitResult;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/**
 * The executor as the state machine it is, driven tick by tick against a real schema.
 *
 * <p>Every claim in the runbook ("a chain of builds, a release and a notification", "a cancelled run
 * converges", "a dead delivery fails the run only when the snapshot says so") was previously only provable by
 * reading the code. This harness hands the executor a real {@link JdbcPipelineStore} over SQLite, mocks the
 * edges it does not own (the build/release/notification gateways), and calls {@code drive()} the same way the
 * scheduler does. The rows afterwards are the evidence.
 */
class PipelineExecutorChainTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant AT = Instant.parse("2026-11-26T00:00:00Z");
    private static final AgentId RUNNER = AgentId.random();
    private static final Map<String, Long> SLO_MILLIS = new LinkedHashMap<>();

    @TempDir
    Path directory;

    private HikariDataSource dataSource;
    private JdbcPipelineStore store;
    private com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore approvals;
    private SpringUnitOfWork unitOfWork;
    private MutableClock clock;
    private PipelineExecutor executor;
    private JdbcPipelineSubRunEventStore subRunEvents;
    private RunPipelineUseCase subRuns;

    private final BuildConfigStore buildConfigs = mock(BuildConfigStore.class);
    private final GitRepositoryStore repositories = mock(GitRepositoryStore.class);
    private final ScriptStore scripts = mock(ScriptStore.class);
    private final AgentStore agents = mock(AgentStore.class);
    private final AssetStore assets = mock(AssetStore.class);
    private final BuildRunStore buildRuns = mock(BuildRunStore.class);
    private final BuildGateway buildGateway = mock(BuildGateway.class);
    private final StartBuildRunUseCase startBuild = mock(StartBuildRunUseCase.class);
    private final RunScriptUseCase startScript = mock(RunScriptUseCase.class);
    private final CommandRunStore commandRuns = mock(CommandRunStore.class);
    private final StartBuildReleaseUseCase startRelease = mock(StartBuildReleaseUseCase.class);
    private final BuildReleaseStore releases = mock(BuildReleaseStore.class);
    private final AlertChannelStore channels = mock(AlertChannelStore.class);
    private final AlertChannelCipher channelCipher = mock(AlertChannelCipher.class);
    private final AlertChannelSender channelSender = mock(AlertChannelSender.class);
    private final AuditRecorder audit = mock(AuditRecorder.class);
    private final PipelineMetrics metrics = new PipelineMetrics(new SimpleMeterRegistry());
    private final PipelineCancellationDispatcher cancellations = mock(PipelineCancellationDispatcher.class);
    private final PipelineFiles files = mock(PipelineFiles.class);

    @BeforeEach
    void bootTheSchema() throws Exception {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:sqlite:" + directory.resolve("executor.db"));
        config.setMaximumPoolSize(4);
        dataSource = new HikariDataSource(config);
        new FlywayMigrator(dataSource);
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
        store = new JdbcPipelineStore(new JdbcTemplate(dataSource), DatabaseVendor.SQLITE, transactions);
        approvals = new com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineApprovalStore(
                new JdbcTemplate(dataSource));
        unitOfWork = new SpringUnitOfWork(transactions);
        clock = new MutableClock(AT);
        executor = new PipelineExecutor(
                store,
                approvals,
                unitOfWork,
                clock,
                "instance-a",
                Duration.ofSeconds(90),
                Duration.ofSeconds(15),
                new PipelineExecutionIdentity(),
                new PipelineLogSink(store, store, store, unitOfWork, clock, 0),
                files,
                metrics,
                cancellations,
                new PipelineValidator(buildConfigs, repositories, scripts, channels, agents, assets),
                buildConfigs,
                repositories,
                scripts,
                buildRuns,
                buildGateway,
                startBuild,
                startScript,
                commandRuns,
                startRelease,
                releases,
                channels,
                channelCipher,
                channelSender,
                audit);

        when(files.openManifest(any(), any())).thenAnswer(invocation -> {
            // One spooled file per call: the executor closes it, which deletes both the file and its directory,
            // exactly as the real spool does after a build's artifact index has been written.
            Path directory = Files.createTempDirectory(PipelineExecutorChainTest.this.directory, "manifest-");
            Path manifest = directory.resolve("manifest.txt");
            Files.writeString(manifest, "v2\nfile app.jar 9\n");
            return new PipelineFiles.ManifestFile(manifest, "a".repeat(64), 9);
        });
        when(buildConfigs.find(any(), any())).thenReturn(java.util.Optional.of(buildConfig()));
        when(repositories.find(any(), any())).thenReturn(java.util.Optional.of(repository()));
        when(buildGateway.chunks(any(), anyLong(), anyInt())).thenReturn(List.of());
        when(channels.find(any(), any())).thenReturn(java.util.Optional.of(channel()));
        when(agents.findById(any(), any())).thenReturn(Optional.of(runner()));
        when(channelSender.send(any(), any(), any(), any(), any()))
                .thenReturn(new AlertChannelSender.Delivery(true, "ok", false));
    }

    @AfterEach
    void closeSchema() {
        dataSource.close();
    }

    @AfterAll
    static void writeSloSamples() throws IOException {
        if (SLO_MILLIS.isEmpty()) {
            return;
        }
        String rows = SLO_MILLIS.entrySet().stream()
                .map(entry -> entry.getKey() + "\t" + entry.getValue())
                .reduce((left, right) -> left + "\n" + right)
                .orElseThrow();
        Files.writeString(
                Path.of("target", "pipeline-slo.tsv"),
                rows + "\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING);
    }

    @Test
    void everyV2StageAdmissionLeavesADurableQueueFact() {
        executor.configureGraph(
                new PipelineFeatures(true, true, false, true, false, false, false, false, false, false, false),
                Duration.ofMillis(100));
        PipelineAdmissionStore admission = admissionStore();
        executor.configureAdmission(admission, Duration.ofSeconds(300), 1000);
        PipelineDefinition definition = definitionV2(stageV2("build", 0, List.of(), null, null));
        PipelineRun run = seedV2Run(definition);
        stubBuilds();

        executor.drive();

        PipelineStageRun attempt = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .findFirst()
                .orElseThrow();
        assertEquals(PipelineStageStatus.RUNNING, attempt.status());
        assertEquals(
                PipelineQueueItem.State.ADMITTED,
                admission
                        .findQueueItemForSubject(TENANT.value(), PipelineQueueItem.SubjectType.STAGE, attempt.id())
                        .orElseThrow()
                        .state());
    }

    @Test
    void aFullTenantQueueFailsTheBlockedStageInsteadOfGrowingPastTheLimit() {
        executor.configureGraph(
                new PipelineFeatures(true, true, false, true, false, false, false, false, false, false, false),
                Duration.ofMillis(100));
        PipelineAdmissionStore admission = admissionStore();
        executor.configureAdmission(admission, Duration.ofSeconds(300), 1);
        PipelineDefinitionOptions options = new PipelineDefinitionOptions(
                2,
                1,
                100,
                PipelineFailurePolicy.STOP_PIPELINE,
                86400,
                List.of(),
                new PipelineConcurrency("run-key", 1, 1, PipelineConcurrency.OnLimit.QUEUE, 3600, 5));
        PipelineDefinition definition = definitionV2(
                options,
                stageV2Orchestrated(
                        "build",
                        0,
                        List.of(),
                        new PipelineStageOrchestration(
                                null, PipelineJoin.all(), null, null, null, null, List.of(), "shared-lock", null)));
        PipelineRun run = seedV2Run(definition);
        assertTrue(admission.acquireResourceLock(
                TENANT.value(), "shared-lock", PipelineQueueItem.SubjectType.STAGE, UUID.randomUUID(), 1, AT));
        UUID waitingSubject = UUID.randomUUID();
        admission.createQueueItem(new PipelineQueueItem(
                UUID.randomUUID(),
                TENANT.value(),
                PipelineQueueItem.SubjectType.RUN,
                waitingSubject,
                waitingSubject,
                null,
                "waiting-run",
                5,
                PipelineQueueItem.State.WAITING,
                AT,
                AT.plusSeconds(3600),
                null,
                null,
                AT,
                AT));

        executor.drive();

        PipelineStageRun attempt = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .findFirst()
                .orElseThrow();
        assertEquals(PipelineStageStatus.FAILED, attempt.status());
        assertEquals("PIPELINE_QUEUE_FULL", attempt.errorCode());
        assertEquals(1, admission.countWaitingQueueItems(TENANT.value()));
    }

    @Test
    void schedulerTickP99StaysBelowTwoSecondsForAOneHundredStageGraph() {
        executor.configureGraph(
                new PipelineFeatures(true, true, false, true, false, false, false, false, false, false, false),
                Duration.ofMillis(100));
        executor.configureAdmission(admissionStore(), Duration.ofSeconds(300), 1000);
        List<List<String>> dependencies = new ArrayList<>();
        for (int index = 0; index < 100; index++) {
            dependencies.add(index == 0 ? List.of() : new ArrayList<>(List.of("s" + (index - 1))));
        }
        int edges = 99;
        for (int index = 1; index < 100 && edges < 512; index++) {
            for (int dependency = Math.max(0, index - 6); dependency < index - 1 && edges < 512; dependency++) {
                dependencies.get(index).add("s" + dependency);
                edges++;
            }
        }
        assertEquals(512, edges);
        List<PipelineStageSnapshot> stages = new ArrayList<>();
        for (int index = 0; index < 100; index++) {
            stages.add(stageV2("s" + index, index, dependencies.get(index), null, null));
        }
        PipelineDefinition definition = definitionV2(
                new PipelineDefinitionOptions(
                        2,
                        8,
                        100,
                        PipelineFailurePolicy.STOP_PIPELINE,
                        86400,
                        List.of(),
                        new PipelineConcurrency("run-key", 1, 8, PipelineConcurrency.OnLimit.QUEUE, 3600, 5)),
                stages.toArray(PipelineStageSnapshot[]::new));
        seedV2Run(definition);
        stubBuilds();
        long[] samples = new long[100];
        for (int index = 0; index < samples.length; index++) {
            long started = System.nanoTime();
            executor.drive();
            samples[index] = System.nanoTime() - started;
        }
        long p99 = p99Nanos(samples);
        SLO_MILLIS.put("scheduler_tick_p99_ms", p99 / 1_000_000);
        assertTrue(p99 < Duration.ofSeconds(2).toNanos(), "scheduler tick p99 was " + p99 / 1_000_000 + "ms");
    }

    @Test
    void triggerEnqueueP99StaysBelowFiveSeconds() {
        PipelineDefinition definition = definitionV2(stageV2("build", 0, List.of(), null, null));
        store.createDefinition(definition);
        PipelineAdmissionStore admission = admissionStore();
        RunPipelineUseCase starts = new RunPipelineUseCase(new RunPipelineDeps(
                store,
                store,
                store,
                mock(PipelineValidator.class),
                audit,
                unitOfWork,
                Duration.ofSeconds(60),
                Duration.ofSeconds(60),
                false,
                new PipelineFeatures(true, true, false, false, false, false, false, false, false, false, false),
                admission,
                1000,
                null,
                null));
        var caller = new com.lightningpom.core.security.Principal(
                "owner", TENANT, java.util.Set.of(com.lightningpom.core.security.Role.OWNER));
        long[] samples = new long[100];
        for (int index = 0; index < samples.length; index++) {
            long started = System.nanoTime();
            starts.start(caller, TENANT, definition.id(), Map.of(), 5, null, AT);
            samples[index] = System.nanoTime() - started;
        }
        long p99 = p99Nanos(samples);
        SLO_MILLIS.put("trigger_enqueue_p99_ms", p99 / 1_000_000);
        assertTrue(p99 < Duration.ofSeconds(5).toNanos(), "trigger enqueue p99 was " + p99 / 1_000_000 + "ms");
    }

    @Test
    void anApprovalGatePausesTheRunAndApprovalResumesIt() {
        UUID approver = UUID.randomUUID();
        PipelineDefinition definition = definition(stage(
                "approval",
                PipelineStageKind.APPROVAL,
                0,
                PipelineStageConfig.approval(List.of(approver), 600, "FAIL"),
                PipelineRunIf.ON_SUCCESS));
        PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition), definition);

        executor.drive();

        assertEquals(
                PipelineRunStatus.PAUSED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        PipelineStageRun waiting = store.stages(TENANT.value(), run.id()).getFirst();
        assertEquals(PipelineStageStatus.WAITING_APPROVAL, waiting.status());
        assertEquals(
                com.lightningpom.pipeline.core.pipeline.PipelineApprovalStatus.PENDING,
                approvals.find(TENANT.value(), waiting.id()).orElseThrow().status());

        var caller = new com.lightningpom.core.security.Principal(
                approver.toString(), TENANT, java.util.Set.of(com.lightningpom.core.security.Role.OWNER));
        new com.lightningpom.pipeline.core.usecase.DecidePipelineApprovalUseCase(
                        approvals, store, store, audit, unitOfWork, Duration.ofSeconds(90))
                .decide(caller, TENANT, run.id(), waiting.id(), true, "approved", AT);
        executor.drive();

        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        assertEquals(
                PipelineStageStatus.SUCCEEDED,
                store.findStage(TENANT.value(), waiting.id()).orElseThrow().status());
    }

    @Test
    void v2StartsTheWholeReadyWaveUpToMaxParallelStages() {
        executor.configureGraph(
                new PipelineFeatures(true, true, false, true, false, false, false, false, false, false, false),
                Duration.ofMillis(100));
        PipelineDefinitionOptions options =
                new PipelineDefinitionOptions(2, 2, 100, PipelineFailurePolicy.STOP_PIPELINE, 86400, List.of(), null);
        PipelineDefinition definition = definitionV2(
                options,
                stageV2("a", 0, List.of(), null, null),
                stageV2("b", 1, List.of(), null, null),
                stageV2("c", 2, List.of(), null, null));
        PipelineRun run = seedV2Run(definition);
        stubBuilds();

        executor.drive();

        List<PipelineStageRun> attempts = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .toList();
        List<PipelineStageRun> running = attempts.stream()
                .filter(row -> row.status() == PipelineStageStatus.RUNNING)
                .toList();
        assertEquals(2, running.size(), "the wave stops at maxParallelStages");
        Set<String> started = running.stream().map(PipelineStageRun::stageKey).collect(Collectors.toSet());
        assertEquals(Set.of("a", "b"), started);
        PipelineStageRun queued = attempts.stream()
                .filter(row -> row.stageKey().equals("c"))
                .findFirst()
                .orElseThrow();
        assertEquals(
                PipelineStageStatus.QUEUED,
                queued.status(),
                "the third root is queued for a slot instead of waiting an extra tick");
    }

    @Test
    void v2BranchQuorumApprovalDoesNotPauseUnrelatedBranches() {
        executor.configureGraph(
                new PipelineFeatures(true, true, true, true, false, false, false, false, false, false, false),
                Duration.ofMillis(100));
        UUID firstApprover = UUID.randomUUID();
        UUID secondApprover = UUID.randomUUID();
        com.lightningpom.core.pipeline.PipelineApprovalPolicy policy =
                new com.lightningpom.core.pipeline.PipelineApprovalPolicy(
                        com.lightningpom.core.pipeline.PipelineApprovalPolicy.Scope.BRANCH, 2, "FAIL");
        PipelineDefinition definition = definitionV2(
                stageV2(
                        "gate",
                        PipelineStageKind.APPROVAL,
                        PipelineRunIf.ON_SUCCESS,
                        0,
                        PipelineStageConfig.approval(List.of(firstApprover, secondApprover), 600, "FAIL"),
                        List.of(),
                        null,
                        null,
                        PipelineFailurePolicy.STOP_PIPELINE,
                        policy),
                stageV2("after", 1, List.of("gate"), null, null),
                stageV2("independent", 2, List.of(), null, null));
        PipelineRun run = seedV2Run(definition);
        Map<UUID, BuildRun> builds = stubBuilds();

        executor.drive();
        executor.drive();

        assertEquals(
                PipelineRunStatus.RUNNING,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        assertTrue(store.stages(TENANT.value(), run.id()).stream()
                .anyMatch(row -> row.stageKey().equals("independent")
                        && row.rowRole() == PipelineStageRowRole.ATTEMPT
                        && row.status() == PipelineStageStatus.RUNNING));
        PipelineStageRun waiting = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.stageKey().equals("gate") && row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .findFirst()
                .orElseThrow();
        PipelineApproval approval = approvals.find(TENANT.value(), waiting.id()).orElseThrow();
        var decisions = new com.lightningpom.pipeline.core.usecase.DecidePipelineApprovalUseCase(
                approvals, store, store, audit, unitOfWork, Duration.ofSeconds(90));
        var firstCaller = new com.lightningpom.core.security.Principal(
                firstApprover.toString(), TENANT, java.util.Set.of(com.lightningpom.core.security.Role.OWNER));
        var secondCaller = new com.lightningpom.core.security.Principal(
                secondApprover.toString(), TENANT, java.util.Set.of(com.lightningpom.core.security.Role.OWNER));

        assertEquals(
                com.lightningpom.pipeline.core.pipeline.PipelineApprovalStatus.PENDING,
                decisions
                        .decide(firstCaller, TENANT, run.id(), waiting.id(), true, "first", AT)
                        .status());
        assertEquals(
                com.lightningpom.pipeline.core.pipeline.PipelineApprovalStatus.APPROVED,
                decisions
                        .decide(secondCaller, TENANT, run.id(), waiting.id(), true, "second", AT)
                        .status());
        assertEquals(2, approvals.votes(TENANT.value(), approval.id()).size());

        executor.drive();

        assertTrue(store.stages(TENANT.value(), run.id()).stream()
                .anyMatch(row -> row.stageKey().equals("after")
                        && row.rowRole() == PipelineStageRowRole.ATTEMPT
                        && row.status() == PipelineStageStatus.RUNNING));
    }

    @Test
    void v2DagCreatesAggregateAndAttemptRowsAndWaitsAtTheJoin() {
        executor.configureGraph(
                new PipelineFeatures(true, true, false, true, false, false, false, false, false, false, false),
                Duration.ofMillis(100));
        PipelineDefinition definition = definitionV2(
                stageV2("a", 0, List.of(), null, null),
                stageV2("b", 1, List.of(), null, null),
                stageV2("c", 2, List.of("a", "b"), null, null));
        PipelineRun run = seedV2Run(definition);
        Map<UUID, BuildRun> builds = stubBuilds();

        executor.drive();

        List<PipelineStageRun> rows = store.stages(TENANT.value(), run.id());
        assertEquals(4, rows.size());
        assertEquals(
                2,
                rows.stream()
                        .filter(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE)
                        .count());
        assertEquals(
                2,
                rows.stream()
                        .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT)
                        .count());
        assertTrue(rows.stream().noneMatch(row -> row.stageKey().equals("c")));

        builds.replaceAll((id, build) -> buildRun(id, build.configId(), BuildRunStatus.SUCCEEDED));
        executor.drive();

        rows = store.stages(TENANT.value(), run.id());
        assertTrue(rows.stream()
                .anyMatch(row -> row.stageKey().equals("c") && row.rowRole() == PipelineStageRowRole.AGGREGATE));
        assertEquals(
                3,
                rows.stream()
                        .filter(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE)
                        .count());
    }

    @Test
    void v2AnyJoinStartsAtQuorumAndCancelsTheRemainingBranch() {
        executor.configureGraph(
                new PipelineFeatures(true, true, true, true, false, false, false, false, false, false, false),
                Duration.ofMillis(100));
        PipelineStageSnapshot join = new PipelineStageSnapshot(
                "join",
                PipelineStageKind.BUILD,
                2,
                1,
                PipelineStageConfig.build(UUID.randomUUID()),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(new PipelineDependency("a", "SUCCESS"), new PipelineDependency("b", "SUCCESS")),
                new PipelineStageOrchestration(
                        null,
                        new PipelineJoin(PipelineJoin.Mode.ANY, null, true),
                        null,
                        null,
                        null,
                        null,
                        List.of(),
                        null,
                        null));
        PipelineDefinition definition =
                definitionV2(stageV2("a", 0, List.of(), null, null), stageV2("b", 1, List.of(), null, null), join);
        PipelineRun run = seedV2Run(definition);
        Map<UUID, BuildRun> builds = stubBuilds();

        executor.drive();
        executor.drive();
        PipelineStageRun first = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.stageKey().equals("a") && row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .findFirst()
                .orElseThrow();
        BuildRun firstBuild = builds.get(first.buildRunId());
        builds.put(firstBuild.id(), buildRun(firstBuild.id(), firstBuild.configId(), BuildRunStatus.SUCCEEDED));

        executor.drive();

        PipelineStageRun remaining = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.stageKey().equals("b") && row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .findFirst()
                .orElseThrow();
        assertNotNull(remaining.cancelRequestedAt());
        verify(cancellations).dispatch(any());

        executor.drive();

        assertTrue(store.stages(TENANT.value(), run.id()).stream()
                .anyMatch(row -> row.stageKey().equals("join")
                        && row.rowRole() == PipelineStageRowRole.ATTEMPT
                        && row.status() == PipelineStageStatus.RUNNING));
    }

    @Test
    void v2MatrixCreatesInstancesAggregatesOutputsAndReleasesItsDependent() {
        executor.configureGraph(
                new PipelineFeatures(true, true, true, true, true, true, false, false, false, false, false),
                Duration.ofMillis(100));
        PipelineMatrix matrix = new PipelineMatrix(
                Map.of("os", List.of("linux", "darwin")),
                List.of(),
                List.of(),
                2,
                PipelineMatrix.FailureMode.ALL,
                null,
                1,
                PipelineMatrix.Collect.MAP);
        PipelineStageSnapshot matrixStage = stageV2Orchestrated(
                "matrix",
                0,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        matrix,
                        null,
                        null,
                        List.of(new PipelineOutput(
                                "payload",
                                PipelineParameter.Type.JSON,
                                "jsonPath(result, '$')",
                                false,
                                "",
                                Map.of(),
                                PipelineMatrix.Collect.LIST)),
                        null,
                        null));
        PipelineDefinition definition = definitionV2(matrixStage, stageV2("after", 1, List.of("matrix"), null, null));
        PipelineRun run = seedV2Run(definition);
        Map<UUID, BuildRun> builds = stubBuilds();

        executor.drive();

        List<PipelineStageRun> rows = store.stages(TENANT.value(), run.id());
        assertEquals(
                1,
                rows.stream()
                        .filter(row -> row.stageKey().equals("matrix")
                                && row.rowRole() == PipelineStageRowRole.AGGREGATE
                                && row.execution().parentStageRunId() == null)
                        .count());
        assertEquals(
                2,
                rows.stream()
                        .filter(row -> row.stageKey().equals("matrix")
                                && row.rowRole() == PipelineStageRowRole.AGGREGATE
                                && row.execution().parentStageRunId() != null)
                        .count());
        assertEquals(
                2,
                rows.stream()
                        .filter(row -> row.stageKey().equals("matrix")
                                && row.rowRole() == PipelineStageRowRole.ATTEMPT
                                && row.status() == PipelineStageStatus.RUNNING)
                        .count());
        assertEquals(
                2,
                rows.stream()
                        .filter(row -> row.stageKey().equals("matrix")
                                && row.rowRole() == PipelineStageRowRole.AGGREGATE
                                && row.execution().parentStageRunId() != null)
                        .map(PipelineStageRun::execution)
                        .map(com.lightningpom.pipeline.core.pipeline.PipelineStageExecution::instanceKey)
                        .distinct()
                        .count());

        for (PipelineStageRun attempt : rows) {
            if (attempt.rowRole() == PipelineStageRowRole.ATTEMPT && attempt.buildRunId() != null) {
                BuildRun build = builds.get(attempt.buildRunId());
                builds.put(build.id(), buildRun(build.id(), build.configId(), BuildRunStatus.SUCCEEDED));
            }
        }
        executor.drive();

        rows = store.stages(TENANT.value(), run.id());
        PipelineStageRun parent = rows.stream()
                .filter(row -> row.stageKey().equals("matrix")
                        && row.rowRole() == PipelineStageRowRole.AGGREGATE
                        && row.execution().parentStageRunId() == null)
                .findFirst()
                .orElseThrow();
        assertEquals(PipelineStageStatus.SUCCEEDED, parent.status());
        assertTrue(parent.execution().outputsJson().contains("\"payload\":{"));
        assertTrue(rows.stream()
                .anyMatch(row -> row.stageKey().equals("after")
                        && row.rowRole() == PipelineStageRowRole.ATTEMPT
                        && row.status() == PipelineStageStatus.RUNNING));
    }

    @Test
    void v2MatrixFailureThresholdStopsQueuedInstances() {
        executor.configureGraph(
                new PipelineFeatures(true, true, true, true, true, true, false, false, false, false, false),
                Duration.ofMillis(100));
        MatrixSeed seeded = seedMatrixRun(1);
        PipelineRun run = seeded.run();
        Map<UUID, BuildRun> builds = seeded.builds();

        executor.drive();
        List<PipelineStageRun> rows = store.stages(TENANT.value(), run.id());
        PipelineStageRun first = rows.stream()
                .filter(row ->
                        row.rowRole() == PipelineStageRowRole.ATTEMPT && row.status() == PipelineStageStatus.RUNNING)
                .findFirst()
                .orElseThrow();
        BuildRun build = builds.get(first.buildRunId());
        builds.put(build.id(), buildRun(build.id(), build.configId(), BuildRunStatus.FAILED));

        executor.drive();
        executor.drive();

        rows = store.stages(TENANT.value(), run.id());
        assertEquals(
                0,
                rows.stream()
                        .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT
                                && row.status() == PipelineStageStatus.RUNNING)
                        .count());
        assertTrue(rows.stream()
                .anyMatch(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE
                        && row.execution().parentStageRunId() != null
                        && row.status() == PipelineStageStatus.CANCELLED
                        && "INSTANCE_FAILURE_LIMIT".equals(row.reason())));
        assertEquals(
                PipelineRunStatus.FAILED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
    }

    @Test
    void cancellingAMatrixWaitsForEveryRunningInstanceAcknowledgement() {
        executor.configureGraph(
                new PipelineFeatures(true, true, true, true, true, true, false, false, false, false, false),
                Duration.ofMillis(100));
        MatrixSeed seeded = seedMatrixRun(2);
        PipelineRun run = seeded.run();
        Map<UUID, BuildRun> builds = seeded.builds();
        var caller = new com.lightningpom.core.security.Principal(
                "owner", TENANT, java.util.Set.of(com.lightningpom.core.security.Role.OWNER));
        var runs = new RunPipelineUseCase(RunPipelineDeps.minimal(
                store,
                store,
                store,
                new PipelineValidator(buildConfigs, repositories, scripts, channels, agents, assets),
                audit,
                unitOfWork,
                Duration.ofSeconds(60),
                Duration.ofSeconds(60)));

        executor.drive();
        runs.cancel(caller, TENANT, run.id(), AT);
        executor.drive();

        assertEquals(
                PipelineRunStatus.CANCELLING,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        List<PipelineStageRun> requested = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT && row.cancelRequestedAt() != null)
                .toList();
        assertEquals(2, requested.size());
        for (PipelineStageRun stage : requested) {
            assertTrue(store.acknowledgeStageCancel(
                    TENANT.value(),
                    run.id(),
                    stage.id(),
                    stage.attempt(),
                    stage.cancelAckToken(),
                    PipelineCancelResult.EXITED,
                    true,
                    false,
                    clock.instant()));
        }
        executor.drive();

        assertEquals(
                PipelineRunStatus.CANCELLED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        assertTrue(store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE
                        && row.execution().parentStageRunId() != null)
                .allMatch(PipelineStageRun::isTerminal));
    }

    @Test
    void v2ForEachRunsIterationsSeriallyAndWhileMarksUnexecutedIterations() {
        executor.configureGraph(
                new PipelineFeatures(true, true, true, true, true, true, false, false, false, false, false),
                Duration.ofMillis(100));
        PipelineRepeat forEach = new PipelineRepeat(
                PipelineRepeat.Mode.FOR_EACH,
                "['a', 'b']",
                null,
                null,
                2,
                1,
                "value",
                PipelineMatrix.FailureMode.ALL,
                null);
        PipelineRepeat whileLoop = new PipelineRepeat(
                PipelineRepeat.Mode.WHILE,
                null,
                "repeat.index < 2",
                null,
                3,
                1,
                null,
                PipelineMatrix.FailureMode.ALL,
                null);
        PipelineDefinition definition = definitionV2(
                stageV2Orchestrated(
                        "each",
                        0,
                        List.of(),
                        new PipelineStageOrchestration(
                                null,
                                PipelineJoin.all(),
                                null,
                                null,
                                forEach,
                                null,
                                List.of(new PipelineOutput(
                                        "value",
                                        PipelineParameter.Type.JSON,
                                        "jsonPath(result, '$')",
                                        false,
                                        "",
                                        Map.of(),
                                        PipelineMatrix.Collect.LIST)),
                                null,
                                null)),
                stageV2Orchestrated(
                        "while",
                        1,
                        List.of("each"),
                        new PipelineStageOrchestration(
                                null, PipelineJoin.all(), null, null, whileLoop, null, List.of(), null, null)));
        PipelineRun run = seedV2Run(definition);
        Map<UUID, BuildRun> builds = stubBuilds();

        executor.drive();
        for (int completed = 0; completed < 2; completed++) {
            List<PipelineStageRun> rows = store.stages(TENANT.value(), run.id());
            assertEquals(
                    1,
                    rows.stream()
                            .filter(row -> row.stageKey().equals("each")
                                    && row.rowRole() == PipelineStageRowRole.ATTEMPT
                                    && row.status() == PipelineStageStatus.RUNNING)
                            .count());
            PipelineStageRun attempt = rows.stream()
                    .filter(row -> row.stageKey().equals("each")
                            && row.rowRole() == PipelineStageRowRole.ATTEMPT
                            && row.status() == PipelineStageStatus.RUNNING)
                    .findFirst()
                    .orElseThrow();
            BuildRun build = builds.get(attempt.buildRunId());
            builds.put(build.id(), buildRun(build.id(), build.configId(), BuildRunStatus.SUCCEEDED));
            executor.drive();
        }

        for (int completed = 0; completed < 2; completed++) {
            List<PipelineStageRun> rows = store.stages(TENANT.value(), run.id());
            for (int tick = 0;
                    tick < 10
                            && rows.stream()
                                    .noneMatch(row -> row.stageKey().equals("while")
                                            && row.rowRole() == PipelineStageRowRole.ATTEMPT
                                            && row.status() == PipelineStageStatus.RUNNING);
                    tick++) {
                executor.drive();
                rows = store.stages(TENANT.value(), run.id());
            }
            List<PipelineStageRun> diagnostic = rows;
            PipelineStageRun attempt = rows.stream()
                    .filter(row -> row.stageKey().equals("while")
                            && row.rowRole() == PipelineStageRowRole.ATTEMPT
                            && row.status() == PipelineStageStatus.RUNNING)
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("no running WHILE attempt: " + diagnostic));
            BuildRun build = builds.get(attempt.buildRunId());
            builds.put(build.id(), buildRun(build.id(), build.configId(), BuildRunStatus.SUCCEEDED));
            executor.drive();
        }
        executor.drive();

        List<PipelineStageRun> rows = store.stages(TENANT.value(), run.id());
        assertEquals(
                2,
                rows.stream()
                        .filter(row -> row.stageKey().equals("each") && row.rowRole() == PipelineStageRowRole.ATTEMPT)
                        .count());
        assertTrue(rows.stream()
                .filter(row -> row.stageKey().equals("each")
                        && row.rowRole() == PipelineStageRowRole.AGGREGATE
                        && row.execution().parentStageRunId() == null)
                .findFirst()
                .orElseThrow()
                .execution()
                .outputsJson()
                .contains("\"value\":["));
        assertEquals(
                3,
                rows.stream()
                        .filter(row -> row.stageKey().equals("while")
                                && row.rowRole() == PipelineStageRowRole.AGGREGATE
                                && row.execution().parentStageRunId() != null)
                        .count());
        assertEquals(
                2,
                rows.stream()
                        .filter(row -> row.stageKey().equals("while") && row.rowRole() == PipelineStageRowRole.ATTEMPT)
                        .count());
        assertTrue(rows.stream()
                .anyMatch(row -> row.stageKey().equals("while")
                        && row.rowRole() == PipelineStageRowRole.AGGREGATE
                        && row.status() == PipelineStageStatus.SKIPPED
                        && "LOOP_NOT_RUN".equals(row.reason())));
        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
    }

    @Test
    void manualStageRetryReopensTheRunAndResetsTransitiveDescendants() {
        executor.configureGraph(
                new PipelineFeatures(true, true, true, true, true, true, false, false, false, false, false),
                Duration.ofMillis(100));
        PipelineDefinition definition = definitionV2(
                stageV2("build", 0, List.of(), null, null), stageV2("after", 1, List.of("build"), null, null));
        PipelineRun run = seedV2Run(definition);
        Map<UUID, BuildRun> builds = new HashMap<>();
        AtomicInteger starts = new AtomicInteger();
        when(startBuild.start(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            starts.incrementAndGet();
            BuildRun build = runningBuild(UUID.randomUUID(), invocation.getArgument(2));
            builds.put(build.id(), build);
            return build;
        });
        when(buildRuns.find(any(), any()))
                .thenAnswer(invocation -> Optional.ofNullable(builds.get(invocation.getArgument(1))));

        executor.drive();
        PipelineStageRun first = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.stageKey().equals("build") && row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .findFirst()
                .orElseThrow();
        BuildRun firstBuild = builds.get(first.buildRunId());
        builds.put(firstBuild.id(), buildRun(firstBuild.id(), firstBuild.configId(), BuildRunStatus.FAILED));
        executor.drive();
        executor.drive();

        assertEquals(
                PipelineRunStatus.FAILED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        PipelineStageRun build = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.stageKey().equals("build") && row.rowRole() == PipelineStageRowRole.AGGREGATE)
                .findFirst()
                .orElseThrow();
        PipelineStageRun after = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.stageKey().equals("after") && row.rowRole() == PipelineStageRowRole.AGGREGATE)
                .findFirst()
                .orElseThrow();
        var caller = new com.lightningpom.core.security.Principal(
                "owner", TENANT, java.util.Set.of(com.lightningpom.core.security.Role.OWNER));
        var retries = new com.lightningpom.pipeline.core.usecase.RetryPipelineStageUseCase(
                store, store, audit, unitOfWork, Duration.ofSeconds(90));

        var accepted = retries.retry(caller, TENANT, run.id(), build.id(), null, null, "retry-build-1", AT);
        assertEquals(2, accepted.attempt());
        assertEquals(accepted, retries.retry(caller, TENANT, run.id(), build.id(), null, null, "retry-build-1", AT));
        assertEquals(
                PipelineRunStatus.QUEUED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        assertEquals(
                PipelineStageStatus.PENDING,
                store.findStage(TENANT.value(), after.id()).orElseThrow().status());

        executor.drive();
        PipelineStageRun second = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.stageKey().equals("build")
                        && row.rowRole() == PipelineStageRowRole.ATTEMPT
                        && row.currentAttempt() == 2)
                .findFirst()
                .orElseThrow();
        BuildRun secondBuild = builds.get(second.buildRunId());
        builds.put(secondBuild.id(), buildRun(secondBuild.id(), secondBuild.configId(), BuildRunStatus.SUCCEEDED));
        executor.drive();

        assertTrue(store.stages(TENANT.value(), run.id()).stream()
                .anyMatch(row -> row.stageKey().equals("after")
                        && row.rowRole() == PipelineStageRowRole.ATTEMPT
                        && row.status() == PipelineStageStatus.RUNNING));
        assertEquals(3, starts.get());
        assertEquals(
                2,
                store.stages(TENANT.value(), run.id()).stream()
                        .filter(row -> row.stageKey().equals("build") && row.rowRole() == PipelineStageRowRole.ATTEMPT)
                        .count());
    }

    @Test
    void aRetriedStageThatFailsAgainConvergesItsPendingDescendant() {
        executor.configureGraph(
                new PipelineFeatures(true, true, true, true, true, true, false, false, false, false, false),
                Duration.ofMillis(100));
        PipelineDefinition definition = definitionV2(
                stageV2("build", 0, List.of(), null, null), stageV2("after", 1, List.of("build"), null, null));
        PipelineRun run = seedV2Run(definition);
        Map<UUID, BuildRun> builds = stubBuilds();
        var caller = new com.lightningpom.core.security.Principal(
                "owner", TENANT, java.util.Set.of(com.lightningpom.core.security.Role.OWNER));
        var retries = new com.lightningpom.pipeline.core.usecase.RetryPipelineStageUseCase(
                store, store, audit, unitOfWork, Duration.ofSeconds(90));

        for (int failure = 0; failure < 2; failure++) {
            executor.drive();
            PipelineStageRun attempt = store.stages(TENANT.value(), run.id()).stream()
                    .filter(row -> row.stageKey().equals("build")
                            && row.rowRole() == PipelineStageRowRole.ATTEMPT
                            && row.status() == PipelineStageStatus.RUNNING)
                    .findFirst()
                    .orElseThrow();
            BuildRun build = builds.get(attempt.buildRunId());
            builds.put(build.id(), buildRun(build.id(), build.configId(), BuildRunStatus.FAILED));
            executor.drive();
            executor.drive();
            if (failure == 0) {
                PipelineStageRun aggregate = store.stages(TENANT.value(), run.id()).stream()
                        .filter(row ->
                                row.stageKey().equals("build") && row.rowRole() == PipelineStageRowRole.AGGREGATE)
                        .findFirst()
                        .orElseThrow();
                retries.retry(caller, TENANT, run.id(), aggregate.id(), null, null, "retry-again", AT);
            }
        }

        PipelineStageRun after = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.stageKey().equals("after") && row.rowRole() == PipelineStageRowRole.AGGREGATE)
                .findFirst()
                .orElseThrow();
        assertEquals(PipelineStageStatus.SKIPPED, after.status());
        assertEquals("PREVIOUS_FAILED", after.reason());
        assertEquals(
                PipelineRunStatus.FAILED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
    }

    @Test
    void manualRetryOfOneMatrixInstanceLeavesTheOtherInstanceUntouched() {
        executor.configureGraph(
                new PipelineFeatures(true, true, true, true, true, true, false, false, false, false, false),
                Duration.ofMillis(100));
        PipelineMatrix matrix = new PipelineMatrix(
                Map.of("os", List.of("linux", "darwin")),
                List.of(),
                List.of(),
                2,
                PipelineMatrix.FailureMode.ANY,
                null,
                null,
                PipelineMatrix.Collect.LIST);
        PipelineDefinition definition = definitionV2(stageV2Orchestrated(
                "matrix",
                0,
                List.of(),
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), null, matrix, null, null, List.of(), null, null)));
        PipelineRun run = seedV2Run(definition);
        Map<UUID, BuildRun> builds = stubBuilds();

        executor.drive();
        List<PipelineStageRun> attempts = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .toList();
        PipelineStageRun failedAttempt = attempts.getFirst();
        PipelineStageRun succeededAttempt = attempts.getLast();
        BuildRun failedBuild = builds.get(failedAttempt.buildRunId());
        BuildRun succeededBuild = builds.get(succeededAttempt.buildRunId());
        builds.put(failedBuild.id(), buildRun(failedBuild.id(), failedBuild.configId(), BuildRunStatus.FAILED));
        builds.put(
                succeededBuild.id(),
                buildRun(succeededBuild.id(), succeededBuild.configId(), BuildRunStatus.SUCCEEDED));
        executor.drive();
        executor.drive();

        PipelineStageRun failedInstance = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE
                        && row.execution().parentStageRunId() != null
                        && row.status() == PipelineStageStatus.FAILED)
                .findFirst()
                .orElseThrow();
        PipelineStageRun succeededInstance = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE
                        && row.execution().parentStageRunId() != null
                        && row.status() == PipelineStageStatus.SUCCEEDED)
                .findFirst()
                .orElseThrow();
        var caller = new com.lightningpom.core.security.Principal(
                "owner", TENANT, java.util.Set.of(com.lightningpom.core.security.Role.OWNER));
        var retries = new com.lightningpom.pipeline.core.usecase.RetryPipelineStageUseCase(
                store, store, audit, unitOfWork, Duration.ofSeconds(90));

        retries.retry(
                caller,
                TENANT,
                run.id(),
                failedInstance.id(),
                failedInstance.execution().instanceKey(),
                failedInstance.targetKey(),
                "retry-matrix-instance",
                AT);
        executor.drive();
        executor.drive();

        PipelineStageRun retried = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT
                        && failedInstance
                                .execution()
                                .instanceKey()
                                .equals(row.execution().instanceKey())
                        && row.currentAttempt() == 2)
                .findFirst()
                .orElseThrow();
        BuildRun retriedBuild = builds.get(retried.buildRunId());
        builds.put(retriedBuild.id(), buildRun(retriedBuild.id(), retriedBuild.configId(), BuildRunStatus.SUCCEEDED));
        executor.drive();
        executor.drive();

        assertEquals(
                2,
                store.stages(TENANT.value(), run.id()).stream()
                        .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT
                                && failedInstance
                                        .execution()
                                        .instanceKey()
                                        .equals(row.execution().instanceKey()))
                        .count());
        assertEquals(
                1,
                store.stages(TENANT.value(), run.id()).stream()
                        .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT
                                && succeededInstance
                                        .execution()
                                        .instanceKey()
                                        .equals(row.execution().instanceKey()))
                        .count());
        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
    }

    @Test
    void syncSubPipelinePreservesLineageAndMapsOutputsAndArtifacts() {
        configureSubPipelines();
        PipelineStageSnapshot childStage = new PipelineStageSnapshot(
                "build",
                PipelineStageKind.BUILD,
                0,
                1,
                PipelineStageConfig.build(UUID.randomUUID()),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        null,
                        null,
                        List.of(output("digest", "'child-ok'")),
                        null,
                        null));
        PipelineDefinition child = seedChildDefinition("sync-child", childStage);
        PipelineStageSnapshot parentStage = new PipelineStageSnapshot(
                "child",
                PipelineStageKind.PIPELINE,
                0,
                1,
                PipelineStageConfig.empty(),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        null,
                        new PipelineSubPipeline(
                                child.id().toString(),
                                1L,
                                PipelineSubPipeline.Mode.SYNC,
                                Map.of(),
                                Map.of("digest", "outputs.digest"),
                                Map.of("bundle", "artifacts.build"),
                                true),
                        List.of(output("digest", "'pending'")),
                        null,
                        null));
        PipelineDefinition parent = definitionV2("sync-parent", PipelineDefinitionOptions.v2Defaults(), parentStage);
        PipelineRun run = seedV2Run(parent);
        Map<UUID, BuildRun> builds = stubBuilds();

        executor.drive();
        PipelineStageRun parentAttempt = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .findFirst()
                .orElseThrow();
        PipelineRun childRun = store.findRun(
                        TENANT.value(), parentAttempt.execution().subRunId())
                .orElseThrow();
        assertEquals(run.id(), childRun.execution().parentRunId());
        assertEquals(parentAttempt.id(), childRun.execution().parentStageRunId());
        assertEquals(run.id(), childRun.execution().rootRunId());
        assertEquals(1, childRun.execution().callDepth());
        assertEquals(1, childRun.execution().definitionRevision());
        assertEquals(
                "sub:" + run.id() + ":" + parentAttempt.id() + ":"
                        + parentAttempt.execution().instanceKey(),
                childRun.idempotencyKey());

        executor.drive();
        assertEquals(1, builds.size());
        BuildRun build = builds.values().iterator().next();
        builds.put(build.id(), buildRun(build.id(), build.configId(), BuildRunStatus.SUCCEEDED));
        executor.drive();
        executor.drive();

        PipelineRun finishedChild = store.findRun(TENANT.value(), childRun.id()).orElseThrow();
        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                finishedChild.status(),
                () -> finishedChild.errorCode() + ": " + finishedChild.errorMessage() + " stages="
                        + store.stages(TENANT.value(), childRun.id()));
        PipelineRun finishedParent = store.findRun(TENANT.value(), run.id()).orElseThrow();
        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                finishedParent.status(),
                () -> finishedParent.errorCode() + ": " + finishedParent.errorMessage() + " stages="
                        + store.stages(TENANT.value(), run.id()));
        PipelineStageRun finished = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE)
                .findFirst()
                .orElseThrow();
        assertTrue(finished.execution().outputsJson().contains("\"digest\":\"child-ok\""));
        assertEquals(
                1,
                new JdbcTemplate(dataSource)
                        .queryForObject(
                                "SELECT COUNT(*) FROM pipeline_stage_upstream_artifact WHERE tenant_id = ? AND stage_run_id = ?",
                                Integer.class,
                                TENANT.value().toString(),
                                parentAttempt.id().toString()));
    }

    @Test
    void crossTenantSyncSubPipelineUsesTheCalleeTenantAndContinuesAfterGrantRevocation() {
        CrossTenantStores cross = configureCrossTenantSubPipelines();
        TenantId callee = new TenantId(UUID.randomUUID());
        PipelineStageSnapshot childStage = new PipelineStageSnapshot(
                "build",
                PipelineStageKind.BUILD,
                0,
                1,
                PipelineStageConfig.build(UUID.randomUUID()),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        null,
                        null,
                        List.of(output("digest", "'child-ok'")),
                        null,
                        null));
        PipelineDefinition child = seedChildDefinition(callee, "cross-sync-child", childStage);
        PipelineStageSnapshot parentStage = new PipelineStageSnapshot(
                "child",
                PipelineStageKind.PIPELINE,
                0,
                1,
                PipelineStageConfig.empty(),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        null,
                        new PipelineSubPipeline(
                                child.id().toString(),
                                1L,
                                PipelineSubPipeline.Mode.SYNC,
                                Map.of(),
                                Map.of("digest", "outputs.digest"),
                                Map.of("bundle", "artifacts.build"),
                                true),
                        List.of(output("digest", "'pending'")),
                        null,
                        null));
        PipelineDefinition parent = definitionV2(parentStage);
        PipelineRun run = seedV2Run(parent);
        PipelineGrant outbound = cross.grants.create(callGrant(
                UUID.randomUUID(),
                TENANT,
                callee,
                PipelineGrant.Direction.OUTBOUND,
                parent.id(),
                child.id(),
                AT.plusSeconds(3600)));
        PipelineGrant inbound = cross.grants.create(callGrant(
                outbound.id(),
                callee,
                TENANT,
                PipelineGrant.Direction.INBOUND,
                parent.id(),
                child.id(),
                AT.plusSeconds(3600)));
        Map<UUID, BuildRun> builds = stubBuilds();

        executor.drive();

        UUID parentStageRunId = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .findFirst()
                .orElseThrow()
                .id();
        PipelineCrossTenantRunLink link =
                cross.links.find(TENANT.value(), run.id(), parentStageRunId).orElseThrow();
        PipelineRun childRun = store.findRun(callee.value(), link.childRunId()).orElseThrow();
        assertEquals(callee.value(), childRun.tenantId());
        assertNull(childRun.execution().parentRunId());
        assertNull(childRun.execution().parentStageRunId());
        assertEquals(childRun.id(), childRun.execution().rootRunId());
        assertEquals(1, childRun.execution().callDepth());
        assertEquals("pipeline:" + run.id(), childRun.triggeredBy());

        cross.grants.update(disabled(outbound, AT.plusSeconds(1)));
        cross.grants.update(disabled(inbound, AT.plusSeconds(1)));
        executor.drive();
        BuildRun build = builds.values().iterator().next();
        builds.put(build.id(), buildRun(build.id(), build.configId(), BuildRunStatus.SUCCEEDED));
        executor.drive();
        executor.drive();

        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        PipelineStageRun finished = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .findFirst()
                .orElseThrow();
        assertTrue(
                finished.execution().outputsJson().contains("\"digest\":\"child-ok\""),
                () -> "stage=" + finished + " child="
                        + store.findRun(callee.value(), link.childRunId()).orElseThrow() + " link="
                        + cross.links
                                .find(TENANT.value(), run.id(), finished.id())
                                .orElseThrow());
        assertEquals(
                PipelineCrossTenantRunLink.State.APPLIED,
                cross.links
                        .find(TENANT.value(), run.id(), finished.id())
                        .orElseThrow()
                        .state());
        assertEquals(
                1,
                new JdbcTemplate(dataSource)
                        .queryForObject(
                                "SELECT COUNT(*) FROM pipeline_cross_tenant_artifact_link WHERE parent_tenant_id = ? AND parent_run_id = ?",
                                Integer.class,
                                TENANT.value().toString(),
                                run.id().toString()));
        assertEquals(
                0,
                new JdbcTemplate(dataSource)
                        .queryForObject(
                                "SELECT COUNT(*) FROM pipeline_subrun_event WHERE tenant_id = ? AND parent_run_id = ?",
                                Integer.class,
                                TENANT.value().toString(),
                                run.id().toString()));
    }

    @Test
    void crossTenantAsyncSubPipelineReplaysOutputsAndArtifactReferencesExactlyOnce() {
        CrossTenantStores cross = configureCrossTenantSubPipelines();
        TenantId callee = new TenantId(UUID.randomUUID());
        PipelineStageSnapshot childStage = new PipelineStageSnapshot(
                "build",
                PipelineStageKind.BUILD,
                0,
                1,
                PipelineStageConfig.build(UUID.randomUUID()),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        null,
                        null,
                        List.of(output("digest", "'child-ok'")),
                        null,
                        null));
        PipelineDefinition child = seedChildDefinition(callee, "cross-async-child", childStage);
        PipelineStageSnapshot parentStage = new PipelineStageSnapshot(
                "child",
                PipelineStageKind.PIPELINE,
                0,
                1,
                PipelineStageConfig.empty(),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        null,
                        new PipelineSubPipeline(
                                child.id().toString(),
                                1L,
                                PipelineSubPipeline.Mode.ASYNC,
                                Map.of(),
                                Map.of("digest", "outputs.digest"),
                                Map.of("bundle", "artifacts.build"),
                                false),
                        List.of(output("digest", "'pending'")),
                        null,
                        null));
        PipelineDefinition parent = definitionV2(parentStage);
        PipelineRun run = seedV2Run(parent);
        PipelineGrant outbound = cross.grants.create(callGrant(
                UUID.randomUUID(),
                TENANT,
                callee,
                PipelineGrant.Direction.OUTBOUND,
                parent.id(),
                child.id(),
                AT.plusSeconds(3600)));
        PipelineGrant inbound = cross.grants.create(callGrant(
                outbound.id(),
                callee,
                TENANT,
                PipelineGrant.Direction.INBOUND,
                parent.id(),
                child.id(),
                AT.plusSeconds(3600)));
        Map<UUID, BuildRun> builds = stubBuilds();

        executor.drive();

        UUID parentStageRunId = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .findFirst()
                .orElseThrow()
                .id();
        PipelineCrossTenantRunLink link =
                cross.links.find(TENANT.value(), run.id(), parentStageRunId).orElseThrow();
        assertEquals(PipelineCrossTenantRunLink.Mode.ASYNC, link.mode());
        assertEquals(PipelineCrossTenantRunLink.State.PENDING, link.state());
        assertEquals(
                PipelineStageStatus.SUCCEEDED,
                store.findStage(TENANT.value(), parentStageRunId).orElseThrow().status());
        assertEquals(
                0,
                new JdbcTemplate(dataSource)
                        .queryForObject(
                                "SELECT COUNT(*) FROM pipeline_subrun_event WHERE tenant_id = ? AND parent_run_id = ?",
                                Integer.class,
                                TENANT.value().toString(),
                                run.id().toString()));

        cross.grants.update(disabled(outbound, AT.plusSeconds(1)));
        cross.grants.update(disabled(inbound, AT.plusSeconds(1)));
        executor.drive();
        BuildRun build = builds.values().iterator().next();
        builds.put(build.id(), buildRun(build.id(), build.configId(), BuildRunStatus.SUCCEEDED));
        executor.drive();
        executor.drive();
        executor.drive();

        assertEquals(
                PipelineCrossTenantRunLink.State.APPLIED,
                cross.links
                        .find(TENANT.value(), run.id(), parentStageRunId)
                        .orElseThrow()
                        .state());
        PipelineStageRun replayed =
                store.findStage(TENANT.value(), parentStageRunId).orElseThrow();
        assertTrue(replayed.execution().outputsJson().contains("\"digest\":\"child-ok\""));
        assertEquals(
                1,
                new JdbcTemplate(dataSource)
                        .queryForObject(
                                "SELECT COUNT(*) FROM pipeline_cross_tenant_artifact_link WHERE parent_tenant_id = ? AND parent_run_id = ?",
                                Integer.class,
                                TENANT.value().toString(),
                                run.id().toString()));
        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
    }

    @Test
    void crossTenantSubmissionWithoutACallGrantFailsBeforeCreatingAChild() {
        CrossTenantStores cross = configureCrossTenantSubPipelines();
        TenantId callee = new TenantId(UUID.randomUUID());
        PipelineDefinition child =
                seedChildDefinition(callee, "cross-granted-child", stageV2("build", 0, List.of(), null, null));
        PipelineStageSnapshot parentStage = new PipelineStageSnapshot(
                "child",
                PipelineStageKind.PIPELINE,
                0,
                1,
                PipelineStageConfig.empty(),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        null,
                        new PipelineSubPipeline(
                                child.id().toString(),
                                1L,
                                PipelineSubPipeline.Mode.SYNC,
                                Map.of(),
                                Map.of(),
                                Map.of(),
                                true),
                        List.of(),
                        null,
                        null));
        PipelineRun run = seedV2Run(definitionV2(parentStage));

        executor.drive();

        PipelineStageRun stage = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .findFirst()
                .orElseThrow();
        assertEquals(PipelineStageStatus.FAILED, stage.status());
        assertEquals("SUBPIPELINE_GRANT_REQUIRED", stage.errorCode());
        assertTrue(cross.links.linksByParent(TENANT.value(), run.id()).isEmpty());
    }

    @Test
    void asyncSubPipelineReplaysTerminalOutputsOnceWithoutRestartingTheParent() {
        configureSubPipelines();
        PipelineStageSnapshot childStage = new PipelineStageSnapshot(
                "notify",
                PipelineStageKind.NOTIFY,
                0,
                1,
                PipelineStageConfig.notify(UUID.randomUUID(), "PIPELINE_RUN_RESULT", Map.of()),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ALWAYS,
                60,
                true,
                null,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        null,
                        null,
                        List.of(output("digest", "'async-ok'")),
                        null,
                        null));
        PipelineDefinition child = definitionV2("async-child", PipelineDefinitionOptions.v2Defaults(), childStage);
        store.createDefinition(child);
        recordRevision(child);
        PipelineStageSnapshot parentStage = new PipelineStageSnapshot(
                "child",
                PipelineStageKind.PIPELINE,
                0,
                1,
                PipelineStageConfig.empty(),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        null,
                        new PipelineSubPipeline(
                                child.id().toString(),
                                1L,
                                PipelineSubPipeline.Mode.ASYNC,
                                Map.of(),
                                Map.of("digest", "outputs.digest"),
                                Map.of(),
                                false),
                        List.of(output("digest", "'pending'")),
                        null,
                        null));
        PipelineDefinition parent = definitionV2("async-parent", PipelineDefinitionOptions.v2Defaults(), parentStage);
        PipelineRun run = seedV2Run(parent);

        executor.drive();
        PipelineStageRun attempt = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .findFirst()
                .orElseThrow();
        PipelineRun childRun =
                store.findRun(TENANT.value(), attempt.execution().subRunId()).orElseThrow();
        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        assertNotNull(store.findRun(TENANT.value(), childRun.id()).orElseThrow());

        for (int tick = 0; tick < 4; tick++) {
            executor.drive();
        }

        PipelineStageRun aggregate = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE)
                .findFirst()
                .orElseThrow();
        assertTrue(aggregate.execution().outputsJson().contains("\"digest\":\"async-ok\""));
        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        assertEquals(
                com.lightningpom.pipeline.core.pipeline.PipelineSubRunEvent.State.APPLIED,
                subRunEvents
                        .find(TENANT.value(), run.id(), attempt.id(), childRun.id())
                        .orElseThrow()
                        .state());
        assertEquals(
                1,
                new JdbcTemplate(dataSource)
                        .queryForObject(
                                "SELECT COUNT(*) FROM pipeline_subrun_event WHERE tenant_id = ? AND parent_run_id = ?",
                                Integer.class,
                                TENANT.value().toString(),
                                run.id().toString()));
    }

    @Test
    void cancellingASyncParentAlsoCancelsItsSynchronousChild() {
        configureSubPipelines();
        PipelineDefinition child = seedChildDefinition("cancel-child", stageV2("build", 0, List.of(), null, null));
        PipelineStageSnapshot parentStage = new PipelineStageSnapshot(
                "child",
                PipelineStageKind.PIPELINE,
                0,
                1,
                PipelineStageConfig.empty(),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        null,
                        new PipelineSubPipeline(
                                child.id().toString(),
                                1L,
                                PipelineSubPipeline.Mode.SYNC,
                                Map.of(),
                                Map.of(),
                                Map.of(),
                                true),
                        List.of(),
                        null,
                        null));
        PipelineDefinition parent = definitionV2("cancel-parent", PipelineDefinitionOptions.v2Defaults(), parentStage);
        PipelineRun run = seedV2Run(parent);
        Map<UUID, BuildRun> builds = stubBuilds();
        executor.drive();
        executor.drive();
        PipelineStageRun parentAttempt = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .findFirst()
                .orElseThrow();
        PipelineRun childRun = store.findRun(
                        TENANT.value(), parentAttempt.execution().subRunId())
                .orElseThrow();

        subRuns.cancel(
                new com.lightningpom.core.security.Principal(
                        "owner", TENANT, java.util.Set.of(com.lightningpom.core.security.Role.OWNER)),
                TENANT,
                run.id(),
                AT.plusSeconds(5));

        assertNotNull(store.findRun(TENANT.value(), childRun.id()).orElseThrow().cancelRequestedAt());
        assertTrue(store.stages(TENANT.value(), childRun.id()).stream()
                .anyMatch(stage -> stage.cancelRequestedAt() != null));
    }

    @Test
    void cancellingAParentDoesNotCancelAnAsyncChildByDefault() {
        configureSubPipelines();
        PipelineDefinition child = definitionV2(
                "async-cancel-child",
                PipelineDefinitionOptions.v2Defaults(),
                stageV2("build", 0, List.of(), null, null));
        store.createDefinition(child);
        recordRevision(child);
        PipelineStageSnapshot asyncStage = new PipelineStageSnapshot(
                "child",
                PipelineStageKind.PIPELINE,
                0,
                1,
                PipelineStageConfig.empty(),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        null,
                        new PipelineSubPipeline(
                                child.id().toString(),
                                1L,
                                PipelineSubPipeline.Mode.ASYNC,
                                Map.of(),
                                Map.of(),
                                Map.of(),
                                false),
                        List.of(),
                        null,
                        null));
        PipelineDefinition parent = definitionV2(
                "async-cancel-parent",
                PipelineDefinitionOptions.v2Defaults(),
                asyncStage,
                stageV2("after", 1, List.of("child"), null, null));
        PipelineRun run = seedV2Run(parent);
        Map<UUID, BuildRun> builds = stubBuilds();
        executor.drive();
        executor.drive();
        PipelineStageRun attempt = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.stageKey().equals("child") && row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .findFirst()
                .orElseThrow();
        PipelineRun childRun =
                store.findRun(TENANT.value(), attempt.execution().subRunId()).orElseThrow();

        subRuns.cancel(
                new com.lightningpom.core.security.Principal(
                        "owner", TENANT, java.util.Set.of(com.lightningpom.core.security.Role.OWNER)),
                TENANT,
                run.id(),
                AT.plusSeconds(5));

        assertNull(store.findRun(TENANT.value(), childRun.id()).orElseThrow().cancelRequestedAt());
    }

    @Test
    void dryRunMarksEveryStageSkippedWithoutInvokingGatewaysOrCreatingChildren() {
        executor.configureGraph(
                new PipelineFeatures(true, true, false, true, false, false, true, false, false, false, false),
                Duration.ofMillis(100));
        PipelineStageSnapshot pipelineStage = new PipelineStageSnapshot(
                "child",
                PipelineStageKind.PIPELINE,
                2,
                1,
                PipelineStageConfig.empty(),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(new PipelineDependency("notify", "SUCCESS")),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        null,
                        new PipelineSubPipeline(
                                UUID.randomUUID().toString(),
                                1L,
                                PipelineSubPipeline.Mode.SYNC,
                                Map.of(),
                                Map.of(),
                                Map.of(),
                                true),
                        List.of(),
                        null,
                        null));
        PipelineDefinition definition = definitionV2(
                "dry-run",
                PipelineDefinitionOptions.v2Defaults(),
                stageV2("build", 0, List.of(), null, null),
                new PipelineStageSnapshot(
                        "notify",
                        PipelineStageKind.NOTIFY,
                        1,
                        1,
                        PipelineStageConfig.notify(UUID.randomUUID(), "PIPELINE_RUN_RESULT", Map.of()),
                        PipelineFailurePolicy.STOP_PIPELINE,
                        PipelineRunIf.ON_SUCCESS,
                        60,
                        true,
                        null,
                        List.of(new PipelineDependency("build", "SUCCESS")),
                        new PipelineStageOrchestration(
                                null, PipelineJoin.all(), null, null, null, null, List.of(), null, null)),
                pipelineStage);
        PipelineRun run = seedV2Run(definition, false, true);

        executor.drive();

        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        assertEquals(3, store.stages(TENANT.value(), run.id()).size());
        assertTrue(store.stages(TENANT.value(), run.id()).stream()
                .allMatch(stage -> stage.status() == PipelineStageStatus.SKIPPED && "DRY_RUN".equals(stage.reason())));
        verify(startBuild, never()).start(any(), any(), any(), any(), any());
        verify(channelSender, never()).send(any(), any(), any(), any(), any());
        assertEquals(
                0,
                new JdbcTemplate(dataSource)
                        .queryForObject(
                                "SELECT COUNT(*) FROM pipeline_run WHERE parent_run_id = ?",
                                Integer.class,
                                run.id().toString()));
        assertEquals(
                0,
                new JdbcTemplate(dataSource)
                        .queryForObject(
                                "SELECT COUNT(*) FROM pipeline_stage_log_chunk WHERE run_id = ?",
                                Integer.class,
                                run.id().toString()));
        assertEquals(0, store.artifacts(TENANT.value(), run.id()).size());
    }

    @Test
    void v2StageQueueWaitsForAParallelSlotAndStartsAfterRelease() {
        executor.configureGraph(
                new PipelineFeatures(true, true, false, true, false, false, false, false, false, false, false),
                Duration.ofMillis(100));
        PipelineDefinitionOptions options =
                new PipelineDefinitionOptions(2, 1, 100, PipelineFailurePolicy.STOP_PIPELINE, 86400, List.of(), null);
        PipelineDefinition definition =
                definitionV2(options, stageV2("a", 0, List.of(), null, null), stageV2("b", 1, List.of(), null, null));
        PipelineRun run = seedV2Run(definition);
        Map<UUID, BuildRun> builds = stubBuilds();

        executor.drive();

        assertEquals(
                1,
                store.stages(TENANT.value(), run.id()).stream()
                        .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT
                                && row.status() == PipelineStageStatus.RUNNING)
                        .count());
        assertEquals(
                1,
                store.stages(TENANT.value(), run.id()).stream()
                        .filter(row -> row.stageKey().equals("b")
                                && row.rowRole() == PipelineStageRowRole.ATTEMPT
                                && row.status() == PipelineStageStatus.QUEUED)
                        .count());

        BuildRun first = builds.values().iterator().next();
        builds.put(first.id(), buildRun(first.id(), first.configId(), BuildRunStatus.SUCCEEDED));
        executor.drive();

        assertEquals(
                PipelineStageStatus.RUNNING,
                store.stages(TENANT.value(), run.id()).stream()
                        .filter(row -> row.stageKey().equals("b") && row.rowRole() == PipelineStageRowRole.ATTEMPT)
                        .findFirst()
                        .orElseThrow()
                        .status());
    }

    @Test
    void v2RetryCreatesANewAttemptAfterThePersistedBackoff() {
        PipelineRun run = seedRetryRun();
        java.util.concurrent.atomic.AtomicInteger starts = new java.util.concurrent.atomic.AtomicInteger();
        when(startBuild.start(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            BuildRunStatus status = starts.getAndIncrement() == 0 ? BuildRunStatus.FAILED : BuildRunStatus.SUCCEEDED;
            return buildRun(UUID.randomUUID(), invocation.getArgument(2), status);
        });
        when(buildRuns.find(any(), any()))
                .thenAnswer(invocation -> Optional.of(buildRun(
                        invocation.getArgument(1),
                        buildConfig().id(),
                        starts.get() == 1 ? BuildRunStatus.FAILED : BuildRunStatus.SUCCEEDED)));

        executor.drive();
        PipelineStageRun aggregate = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE)
                .findFirst()
                .orElseThrow();
        assertEquals(PipelineStageStatus.QUEUED, aggregate.status());
        assertTrue(!aggregate.nextRetryAt().isBefore(AT.plusSeconds(24)));
        assertTrue(!aggregate.nextRetryAt().isAfter(AT.plusSeconds(36)));

        clock.advance(Duration.ofSeconds(40));
        executor.drive();

        assertEquals(
                2,
                store.stages(TENANT.value(), run.id()).stream()
                        .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT)
                        .count());
        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
    }

    @Test
    void v2RetryExhaustionKeepsBothAttemptsAndFailsTheRun() {
        PipelineRun run = seedRetryRun();
        AtomicInteger starts = new AtomicInteger();
        when(startBuild.start(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            starts.incrementAndGet();
            return buildRun(UUID.randomUUID(), invocation.getArgument(2), BuildRunStatus.FAILED);
        });
        when(buildRuns.find(any(), any()))
                .thenAnswer(invocation -> Optional.of(
                        buildRun(invocation.getArgument(1), buildConfig().id(), BuildRunStatus.FAILED)));

        executor.drive();
        clock.advance(Duration.ofSeconds(40));
        executor.drive();
        executor.drive();

        assertEquals(2, starts.get());
        assertEquals(
                2,
                store.stages(TENANT.value(), run.id()).stream()
                        .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT)
                        .count());
        assertEquals(
                PipelineStageStatus.FAILED,
                store.stages(TENANT.value(), run.id()).stream()
                        .filter(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE)
                        .findFirst()
                        .orElseThrow()
                        .status());
        assertEquals(
                PipelineRunStatus.FAILED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
    }

    @Test
    void v2ReleaseReadsTheSuccessfulRetryAttemptArtifact() {
        executor.configureGraph(
                new PipelineFeatures(true, true, false, true, false, false, false, false, false, false, false),
                Duration.ofMillis(100));
        PipelineRetry retry =
                new PipelineRetry(2, PipelineRetry.Backoff.FIXED, 30, 30, List.of(PipelineRetry.On.FAILED), null);
        PipelineDefinition definition = definitionV2(
                stageV2("build", 0, List.of(), null, retry),
                stageV2(
                        "release",
                        PipelineStageKind.RELEASE,
                        PipelineRunIf.ON_SUCCESS,
                        1,
                        PipelineStageConfig.releaseV2(
                                List.of("build"),
                                List.of(new com.lightningpom.core.pipeline.PipelineReleaseTargetConfig(
                                        RUNNER.value(), "files", "apps/widget", false, "build")),
                                null,
                                null),
                        List.of("build"),
                        null,
                        null,
                        PipelineFailurePolicy.STOP_PIPELINE,
                        null));
        PipelineRun run = seedV2Run(definition);
        Map<UUID, BuildRun> builds = new HashMap<>();
        List<UUID> startedBuilds = new java.util.ArrayList<>();
        AtomicInteger starts = new AtomicInteger();
        when(startBuild.start(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            BuildRun build = buildRun(
                    UUID.randomUUID(),
                    invocation.getArgument(2),
                    starts.getAndIncrement() == 0 ? BuildRunStatus.FAILED : BuildRunStatus.SUCCEEDED);
            builds.put(build.id(), build);
            startedBuilds.add(build.id());
            return build;
        });
        when(buildRuns.find(any(), any())).thenAnswer(invocation -> {
            BuildRun build = builds.get(invocation.getArgument(1));
            return Optional.of(
                    build == null
                            ? null
                            : buildRun(
                                    build.id(),
                                    build.configId(),
                                    starts.get() == 1 ? BuildRunStatus.FAILED : BuildRunStatus.SUCCEEDED));
        });
        Map<UUID, BuildReleaseBatch> batches = stubReleases();

        executor.drive();
        clock.advance(Duration.ofSeconds(40));
        for (int tick = 0;
                tick < 5
                        && !store.findRun(TENANT.value(), run.id())
                                .orElseThrow()
                                .isTerminal();
                tick++) {
            executor.drive();
        }

        verify(startRelease).start(any(), any(), any(), eq(startedBuilds.getLast()), any(), any());
        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        assertEquals(
                2,
                store.stages(TENANT.value(), run.id()).stream()
                        .filter(row -> row.stageKey().equals("build") && row.rowRole() == PipelineStageRowRole.ATTEMPT)
                        .count());
    }

    @Test
    void v2TimedOutAttemptIsAcknowledgedThenRetriedAfterBackoff() {
        executor.configureGraph(
                new PipelineFeatures(true, true, false, true, false, false, false, false, false, false, false),
                Duration.ofMillis(100));
        UUID scriptId = UUID.randomUUID();
        PipelineRetry retry =
                new PipelineRetry(2, PipelineRetry.Backoff.FIXED, 30, 30, List.of(PipelineRetry.On.TIMEOUT), null);
        PipelineDefinition definition = definitionV2(stageV2(
                "script",
                PipelineStageKind.SCRIPT,
                PipelineRunIf.ON_SUCCESS,
                0,
                PipelineStageConfig.script(scriptId, UUID.randomUUID(), Map.of(), Map.of(), Map.of()),
                List.of(),
                null,
                retry,
                PipelineFailurePolicy.STOP_PIPELINE,
                null));
        PipelineRun run = seedV2Run(definition);
        Script script = mock(Script.class);
        when(script.id()).thenReturn(scriptId);
        when(script.kind()).thenReturn(ScriptKind.SHELL);
        when(scripts.find(any(), any())).thenReturn(Optional.of(script));
        Map<UUID, CommandRun> commands = new HashMap<>();
        AtomicInteger starts = new AtomicInteger();
        when(startScript.startTracked(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    CommandRun command = scriptCommand(
                            scriptId,
                            starts.getAndIncrement() == 0 ? CommandRunStatus.RUNNING : CommandRunStatus.SUCCEEDED);
                    commands.put(command.id(), command);
                    return new RunScriptUseCase.AsyncScriptRun(UUID.randomUUID(), command);
                });
        when(commandRuns.find(any(), any()))
                .thenAnswer(invocation -> Optional.ofNullable(commands.get(invocation.getArgument(1))));

        executor.drive();
        PipelineStageRun first = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .findFirst()
                .orElseThrow();
        clock.advance(Duration.ofSeconds(61));
        PipelineReconciler reconciler = new PipelineReconciler(
                store,
                mock(com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore.class),
                mock(com.lightningpom.pipeline.core.usecase.DecidePipelineApprovalUseCase.class),
                unitOfWork,
                audit,
                cancellations,
                metrics,
                new StageActivityRegistry(),
                clock,
                "instance-a",
                Duration.ofSeconds(90),
                30,
                Duration.ofSeconds(60),
                15_000);
        doAnswer(invocation -> {
                    PipelineStageRun stage = invocation.getArgument(1);
                    assertTrue(store.acknowledgeStageCancel(
                            TENANT.value(),
                            run.id(),
                            stage.id(),
                            stage.attempt(),
                            stage.cancelAckToken(),
                            PipelineCancelResult.EXITED,
                            true,
                            false,
                            clock.instant()));
                    return null;
                })
                .when(cancellations)
                .dispatchStage(any(), any());

        reconciler.reconcile();
        executor.drive();

        PipelineStageRun aggregate = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE)
                .findFirst()
                .orElseThrow();
        assertEquals(PipelineStageStatus.QUEUED, aggregate.status());
        assertEquals("TIMEOUT", aggregate.execution().lastFailureCode());
        assertTrue(aggregate.nextRetryAt().isAfter(clock.instant()));

        clock.advance(Duration.ofSeconds(40));
        executor.drive();

        assertEquals(
                2,
                store.stages(TENANT.value(), run.id()).stream()
                        .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT)
                        .count());
        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
    }

    @Test
    void v2ApprovalRejectionRunsTheFinalizerAndEndsFailed() {
        executor.configureGraph(
                new PipelineFeatures(true, true, false, true, false, false, false, false, false, false, false),
                Duration.ofMillis(100));
        UUID approver = UUID.randomUUID();
        UUID scriptId = UUID.randomUUID();
        PipelineDefinition definition = definitionV2(
                stageV2(
                        "approval",
                        PipelineStageKind.APPROVAL,
                        PipelineRunIf.ON_SUCCESS,
                        0,
                        PipelineStageConfig.approval(List.of(approver), 600, "FAIL"),
                        List.of(),
                        null,
                        null,
                        PipelineFailurePolicy.STOP_PIPELINE,
                        new com.lightningpom.core.pipeline.PipelineApprovalPolicy(
                                com.lightningpom.core.pipeline.PipelineApprovalPolicy.Scope.PIPELINE, 1, "FAIL")),
                stageV2(
                        "cleanup",
                        PipelineStageKind.SCRIPT,
                        PipelineRunIf.ALWAYS,
                        1,
                        PipelineStageConfig.script(scriptId, UUID.randomUUID(), Map.of(), Map.of(), Map.of()),
                        List.of(),
                        null,
                        null,
                        PipelineFailurePolicy.STOP_PIPELINE,
                        null));
        PipelineRun run = seedV2Run(definition);
        Map<UUID, CommandRun> commands = stubScriptIdentity(scriptId);
        when(startScript.startTracked(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    CommandRun command = scriptCommand(scriptId, CommandRunStatus.SUCCEEDED);
                    commands.put(command.id(), command);
                    return new RunScriptUseCase.AsyncScriptRun(UUID.randomUUID(), command);
                });

        executor.drive();

        PipelineStageRun waiting = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .findFirst()
                .orElseThrow();
        assertEquals(PipelineStageStatus.WAITING_APPROVAL, waiting.status());
        assertEquals(
                PipelineRunStatus.PAUSED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        UUID approvalId =
                approvals.find(TENANT.value(), waiting.id()).orElseThrow().id();
        var caller = new com.lightningpom.core.security.Principal(
                approver.toString(), TENANT, java.util.Set.of(com.lightningpom.core.security.Role.OWNER));
        var decisions = new com.lightningpom.pipeline.core.usecase.DecidePipelineApprovalUseCase(
                approvals, store, store, audit, unitOfWork, Duration.ofSeconds(90));
        var rejected = decisions.decideByApprovalId(caller, TENANT, run.id(), approvalId, false, "rejected", AT);
        assertEquals(
                rejected, decisions.decideByApprovalId(caller, TENANT, run.id(), approvalId, false, "rejected", AT));
        executor.drive();

        assertEquals(
                PipelineRunStatus.FAILED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        assertEquals(
                PipelineStageStatus.FAILED,
                store.stages(TENANT.value(), run.id()).stream()
                        .filter(row ->
                                row.stageKey().equals("approval") && row.rowRole() == PipelineStageRowRole.AGGREGATE)
                        .findFirst()
                        .orElseThrow()
                        .status());
        assertEquals(
                PipelineStageStatus.SUCCEEDED,
                store.stages(TENANT.value(), run.id()).stream()
                        .filter(row ->
                                row.stageKey().equals("cleanup") && row.rowRole() == PipelineStageRowRole.AGGREGATE)
                        .findFirst()
                        .orElseThrow()
                        .status());
    }

    @Test
    void v2RunTimeoutCancelsQueuedWorkAndWaitsForTheRunningAck() {
        executor.configureGraph(
                new PipelineFeatures(true, true, false, true, false, false, false, false, false, false, false),
                Duration.ofMillis(100));
        PipelineDefinitionOptions options =
                new PipelineDefinitionOptions(2, 1, 100, PipelineFailurePolicy.STOP_PIPELINE, 60, List.of(), null);
        PipelineDefinition definition = definitionV2(
                options,
                stageV2("a", 0, List.of(), null, null),
                stageV2("b", 1, List.of(), null, null),
                stageV2("c", 2, List.of(), null, null));
        PipelineRun run = seedV2Run(definition);
        Map<UUID, BuildRun> builds = stubBuilds();

        executor.drive();
        clock.advance(Duration.ofSeconds(61));
        executor.drive();

        assertEquals(
                PipelineRunStatus.CANCELLING,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        assertEquals(
                "CANCELLED_BY_RUN_TIMEOUT",
                store.stages(TENANT.value(), run.id()).stream()
                        .filter(row -> row.stageKey().equals("b") && row.rowRole() == PipelineStageRowRole.AGGREGATE)
                        .findFirst()
                        .orElseThrow()
                        .reason());
        assertEquals(
                "CANCELLED_BY_RUN_TIMEOUT",
                store.stages(TENANT.value(), run.id()).stream()
                        .filter(row -> row.stageKey().equals("c") && row.rowRole() == PipelineStageRowRole.AGGREGATE)
                        .findFirst()
                        .orElseThrow()
                        .reason());
        PipelineStageRun running = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.stageKey().equals("a") && row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .findFirst()
                .orElseThrow();
        assertTrue(
                store.acknowledgeStageCancel(
                        TENANT.value(),
                        run.id(),
                        running.id(),
                        running.attempt(),
                        running.cancelAckToken(),
                        PipelineCancelResult.EXITED,
                        true,
                        false,
                        clock.instant()),
                () -> "status=" + running.status() + " cancelRequested=" + running.cancelRequestedAt() + " token="
                        + running.cancelAckToken());
        executor.drive();

        PipelineRun finished = store.findRun(TENANT.value(), run.id()).orElseThrow();
        assertEquals(PipelineRunStatus.CANCELLED, finished.status());
        assertEquals("RUN_TIMEOUT", finished.errorCode());
    }

    @Test
    void v2RunTimeoutReasonSurvivesWhenNoStageWasQueued() {
        executor.configureGraph(
                new PipelineFeatures(true, true, false, true, false, false, false, false, false, false, false),
                Duration.ofMillis(100));
        PipelineDefinitionOptions options =
                new PipelineDefinitionOptions(2, 1, 100, PipelineFailurePolicy.STOP_PIPELINE, 60, List.of(), null);
        PipelineDefinition definition = definitionV2(options, stageV2("build", 0, List.of(), null, null));
        PipelineRun run = seedV2Run(definition);
        when(startBuild.start(any(), any(), any(), any(), any()))
                .thenAnswer(invocation -> runningBuild(UUID.randomUUID(), invocation.getArgument(2)));
        when(buildRuns.find(any(), any()))
                .thenAnswer(invocation -> Optional.of(
                        runningBuild(invocation.getArgument(1), buildConfig().id())));

        executor.drive();
        clock.advance(Duration.ofSeconds(61));
        executor.drive();
        PipelineStageRun running = store.stages(TENANT.value(), run.id()).stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT)
                .findFirst()
                .orElseThrow();
        assertTrue(store.acknowledgeStageCancel(
                TENANT.value(),
                run.id(),
                running.id(),
                running.attempt(),
                running.cancelAckToken(),
                PipelineCancelResult.EXITED,
                true,
                false,
                clock.instant()));
        executor.drive();

        PipelineRun finished = store.findRun(TENANT.value(), run.id()).orElseThrow();
        assertEquals(PipelineRunStatus.CANCELLED, finished.status());
        assertEquals("RUN_TIMEOUT", finished.errorCode());
    }

    @Test
    void cancellingAWaitingApprovalNeedsNoProcessAcknowledgement() {
        UUID approver = UUID.randomUUID();
        PipelineDefinition definition = definition(stage(
                "approval",
                PipelineStageKind.APPROVAL,
                0,
                PipelineStageConfig.approval(List.of(approver), 600, "FAIL"),
                PipelineRunIf.ON_SUCCESS));
        PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition), definition);
        executor.drive();
        PipelineStageRun waiting = store.stages(TENANT.value(), run.id()).getFirst();
        assertEquals(PipelineStageStatus.WAITING_APPROVAL, waiting.status());

        var caller = new com.lightningpom.core.security.Principal(
                "owner", TENANT, java.util.Set.of(com.lightningpom.core.security.Role.OWNER));
        new RunPipelineUseCase(RunPipelineDeps.minimal(
                        store,
                        store,
                        store,
                        new PipelineValidator(buildConfigs, repositories, scripts, channels, agents, assets),
                        audit,
                        unitOfWork,
                        Duration.ofSeconds(60),
                        Duration.ofSeconds(60)))
                .cancel(caller, TENANT, run.id(), AT);
        executor.drive();

        assertEquals(
                PipelineRunStatus.CANCELLED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        assertEquals(
                PipelineStageStatus.CANCELLED,
                store.findStage(TENANT.value(), waiting.id()).orElseThrow().status());
    }

    @Test
    void aParallelGroupStartsTogetherAndWaitsAtItsBarrier() {
        UUID firstConfig = UUID.randomUUID();
        UUID secondConfig = UUID.randomUUID();
        PipelineDefinition definition = definition(
                parallelStage("build-a", PipelineStageKind.BUILD, 0, PipelineStageConfig.build(firstConfig), "compile"),
                parallelStage(
                        "build-b", PipelineStageKind.BUILD, 1, PipelineStageConfig.build(secondConfig), "compile"),
                stage(
                        "build-c",
                        PipelineStageKind.BUILD,
                        2,
                        PipelineStageConfig.build(UUID.randomUUID()),
                        PipelineRunIf.ON_SUCCESS));
        PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition), definition);
        Map<UUID, BuildRun> builds = stubBuilds();

        executor.drive();

        assertEquals(2, store.stages(TENANT.value(), run.id()).size());
        assertTrue(store.stages(TENANT.value(), run.id()).stream()
                .allMatch(stage -> stage.status() == PipelineStageStatus.RUNNING));
        builds.replaceAll((id, build) -> buildRun(id, build.configId(), BuildRunStatus.SUCCEEDED));
        executor.drive();
        executor.drive();
        assertEquals(3, store.stages(TENANT.value(), run.id()).size());
    }

    @Test
    void oneParallelFailureDoesNotPreventItsPeerFromStarting() {
        UUID failedConfig = UUID.randomUUID();
        UUID peerConfig = UUID.randomUUID();
        PipelineDefinition definition = definition(
                parallelStage(
                        "build-a", PipelineStageKind.BUILD, 0, PipelineStageConfig.build(failedConfig), "compile"),
                parallelStage("build-b", PipelineStageKind.BUILD, 1, PipelineStageConfig.build(peerConfig), "compile"),
                stage(
                        "build-c",
                        PipelineStageKind.BUILD,
                        2,
                        PipelineStageConfig.build(UUID.randomUUID()),
                        PipelineRunIf.ON_SUCCESS));
        PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition), definition);
        Map<UUID, BuildRun> builds = new HashMap<>();
        when(startBuild.start(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            UUID configId = invocation.getArgument(2);
            BuildRun build = configId.equals(failedConfig)
                    ? buildRun(UUID.randomUUID(), configId, BuildRunStatus.FAILED)
                    : runningBuild(UUID.randomUUID(), configId);
            builds.put(build.id(), build);
            return build;
        });
        when(buildRuns.find(any(), any()))
                .thenAnswer(invocation -> Optional.ofNullable(builds.get(invocation.getArgument(1))));

        executor.drive();

        assertEquals(2, store.stages(TENANT.value(), run.id()).size());
        assertEquals(
                1,
                store.stages(TENANT.value(), run.id()).stream()
                        .filter(stage -> stage.status() == PipelineStageStatus.FAILED)
                        .count());
        assertEquals(
                PipelineRunStatus.RUNNING,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
    }

    @Test
    void twoBuildsAReleaseAndANotificationFinishTheRun() {
        UUID buildA = UUID.randomUUID();
        UUID buildB = UUID.randomUUID();
        UUID batch = UUID.randomUUID();
        UUID channelId = UUID.randomUUID();
        PipelineRun run = seedRun(
                PipelineDefinitionSnapshot.of(
                        definition(
                                stage(
                                        "build-a",
                                        PipelineStageKind.BUILD,
                                        0,
                                        PipelineStageConfig.build(buildA),
                                        PipelineRunIf.ON_SUCCESS),
                                stage(
                                        "build-b",
                                        PipelineStageKind.BUILD,
                                        1,
                                        PipelineStageConfig.build(buildB),
                                        PipelineRunIf.ON_SUCCESS),
                                stage(
                                        "release",
                                        PipelineStageKind.RELEASE,
                                        2,
                                        PipelineStageConfig.release(
                                                "build-b",
                                                List.of(new com.lightningpom.core.pipeline.PipelineReleaseTargetConfig(
                                                        RUNNER.value(), "files", "apps/widget", false, null)),
                                                null,
                                                null),
                                        PipelineRunIf.ON_SUCCESS),
                                stage(
                                        "notify",
                                        PipelineStageKind.NOTIFY,
                                        3,
                                        PipelineStageConfig.notify(channelId, "PIPELINE_RUN_RESULT", Map.of()),
                                        PipelineRunIf.ALWAYS)),
                        false),
                definition());

        when(startBuild.start(any(), any(), any(), any(), any()))
                .thenAnswer(
                        invocation -> buildRun(UUID.randomUUID(), invocation.getArgument(2), BuildRunStatus.SUCCEEDED));
        when(buildRuns.find(any(), any()))
                .thenAnswer(invocation -> java.util.Optional.of(
                        buildRun(invocation.getArgument(1), UUID.randomUUID(), BuildRunStatus.SUCCEEDED)));
        when(startRelease.start(any(), any(), any(), any(), any(), any()))
                .thenReturn(new BuildReleaseBatch(
                        batch,
                        TENANT,
                        buildA,
                        UUID.randomUUID(),
                        BuildReleaseBatchStatus.RUNNING,
                        1,
                        0,
                        0,
                        null,
                        null,
                        "owner",
                        AT,
                        null,
                        0,
                        0,
                        null,
                        null));
        when(releases.findBatch(any(), any()))
                .thenReturn(java.util.Optional.of(new BuildReleaseBatch(
                        batch,
                        TENANT,
                        buildA,
                        UUID.randomUUID(),
                        BuildReleaseBatchStatus.SUCCEEDED,
                        1,
                        1,
                        0,
                        null,
                        null,
                        "owner",
                        AT,
                        AT.plusSeconds(1),
                        1,
                        9,
                        null,
                        null)));

        driveUntilTerminal(run, 12);

        PipelineRun finished = store.findRun(TENANT.value(), run.id()).orElseThrow();
        List<PipelineStageRun> stages = store.stages(TENANT.value(), run.id());
        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                finished.status(),
                "the four-stage chain must finish; stages="
                        + stages.stream()
                                .map(stage -> stage.stageKey() + "=" + stage.status() + "/" + stage.errorCode() + "/"
                                        + stage.reason() + "/" + stage.errorMessage())
                                .toList());
        assertEquals(4, stages.size());
        InOrder execution = inOrder(startBuild, startRelease, channelSender);
        execution.verify(startBuild, times(2)).start(any(), any(), any(), any(), any());
        execution.verify(startRelease).start(any(), any(), any(), any(), any(), any());
        execution.verify(channelSender).send(any(), any(), any(), any(), any());
        assertTrue(stages.stream().allMatch(stage -> stage.status() == PipelineStageStatus.SUCCEEDED));
        // The notification was really written and answered: a run that succeeded without a delivery row would
        // pass a status-only assertion while the NOTIFY stage did nothing.
        assertTrue(stages.stream()
                .filter(stage -> "notify".equals(stage.stageKey()))
                .allMatch(stage -> stage.notificationDeliveryId() != null));
    }

    @Test
    void releaseV2ExpandsEachUpstreamIntoItsOwnBatchInOrder() {
        UUID buildA = UUID.randomUUID();
        UUID buildB = UUID.randomUUID();
        PipelineStageSnapshot release = new PipelineStageSnapshot(
                "release",
                PipelineStageKind.RELEASE,
                2,
                2,
                PipelineStageConfig.releaseV2(
                        List.of("build-a", "build-b"),
                        List.of(
                                new com.lightningpom.core.pipeline.PipelineReleaseTargetConfig(
                                        RUNNER.value(), "files", "apps/a", false, "build-a"),
                                new com.lightningpom.core.pipeline.PipelineReleaseTargetConfig(
                                        RUNNER.value(), "files", "apps/b", false, "build-b")),
                        null,
                        null),
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                3600,
                true,
                null);
        PipelineDefinition definition = definition(
                stage(
                        "build-a",
                        PipelineStageKind.BUILD,
                        0,
                        PipelineStageConfig.build(buildA),
                        PipelineRunIf.ON_SUCCESS),
                stage(
                        "build-b",
                        PipelineStageKind.BUILD,
                        1,
                        PipelineStageConfig.build(buildB),
                        PipelineRunIf.ON_SUCCESS),
                release);
        PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition), definition);
        Map<UUID, BuildRun> builds = new HashMap<>();
        when(startBuild.start(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            BuildRun build = buildRun(UUID.randomUUID(), invocation.getArgument(2), BuildRunStatus.SUCCEEDED);
            builds.put(build.id(), build);
            return build;
        });
        when(buildRuns.find(any(), any()))
                .thenAnswer(invocation -> Optional.ofNullable(builds.get(invocation.getArgument(1))));
        Map<UUID, BuildReleaseBatch> batches = stubReleases();

        driveUntilTerminal(run, 12);

        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        PipelineStageRun releaseStage = store.stages(TENANT.value(), run.id()).stream()
                .filter(stage -> stage.stageKey().equals("release"))
                .findFirst()
                .orElseThrow();
        assertEquals(PipelineStageStatus.SUCCEEDED, releaseStage.status());
        assertEquals(2, store.releaseBatchIds(TENANT.value(), releaseStage.id()).size());
        assertEquals(
                2,
                new JdbcTemplate(dataSource)
                        .queryForObject(
                                "SELECT COUNT(*) FROM pipeline_stage_upstream_artifact WHERE tenant_id = ? AND run_id = ?",
                                Integer.class,
                                TENANT.value().toString(),
                                run.id().toString()));
        verify(startRelease, times(2)).start(any(), any(), any(), any(), any(), any());
    }

    @Test
    void aReleaseExpandsEverySuccessfulMatrixBuildInstance() {
        executor.configureGraph(
                new PipelineFeatures(true, true, true, true, true, true, false, false, false, false, false),
                Duration.ofMillis(100));
        UUID buildConfig = UUID.randomUUID();
        PipelineMatrix matrix = new PipelineMatrix(
                Map.of("os", List.of("linux", "darwin")),
                List.of(),
                List.of(),
                2,
                PipelineMatrix.FailureMode.ALL,
                null,
                1,
                PipelineMatrix.Collect.LIST);
        PipelineStageSnapshot build = new PipelineStageSnapshot(
                "matrix-build",
                PipelineStageKind.BUILD,
                0,
                1,
                PipelineStageConfig.build(buildConfig),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), null, matrix, null, null, List.of(), null, null));
        PipelineStageSnapshot release = new PipelineStageSnapshot(
                "release",
                PipelineStageKind.RELEASE,
                1,
                1,
                PipelineStageConfig.release(
                        "matrix-build",
                        List.of(new com.lightningpom.core.pipeline.PipelineReleaseTargetConfig(
                                RUNNER.value(), "files", "apps", false, "matrix-build")),
                        null,
                        null),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(new PipelineDependency("matrix-build", "SUCCESS")),
                PipelineStageOrchestration.empty());
        PipelineDefinition definition = definitionV2(build, release);
        PipelineRun run = seedV2Run(definition);
        Map<UUID, BuildRun> builds = new HashMap<>();
        when(startBuild.start(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            BuildRun buildRun = buildRun(UUID.randomUUID(), invocation.getArgument(2), BuildRunStatus.SUCCEEDED);
            builds.put(buildRun.id(), buildRun);
            return buildRun;
        });
        when(buildRuns.find(any(), any()))
                .thenAnswer(invocation -> Optional.ofNullable(builds.get(invocation.getArgument(1))));
        Map<UUID, BuildReleaseBatch> batches = stubReleases();

        driveUntilTerminal(run, 12);

        PipelineStageRun releaseStage = store.stages(TENANT.value(), run.id()).stream()
                .filter(stage ->
                        stage.stageKey().equals("release") && stage.rowRole() == PipelineStageRowRole.AGGREGATE)
                .findFirst()
                .orElseThrow();
        PipelineStageRun releaseAttempt = store.stages(TENANT.value(), run.id()).stream()
                .filter(stage -> stage.stageKey().equals("release") && stage.rowRole() == PipelineStageRowRole.ATTEMPT)
                .findFirst()
                .orElseThrow();
        assertEquals(PipelineStageStatus.SUCCEEDED, releaseStage.status());
        assertEquals(
                2, store.releaseBatchIds(TENANT.value(), releaseAttempt.id()).size());
        verify(startRelease, times(2)).start(any(), any(), any(), any(), any(), any());
    }

    @Test
    void anExecutionResultEventAdvancesTheRunWithoutWaitingForTheScheduler() {
        PipelineRun run = seedSuccessfulBuildRun(UUID.randomUUID());

        executor.advanceOnExecutionResult(new PipelineProgressEvent("BUILD:test"));

        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        assertEquals(
                PipelineStageStatus.SUCCEEDED,
                store.stages(TENANT.value(), run.id()).getFirst().status());
    }

    @Test
    void concurrentResultSweepsSerializeOneRunAndIndexOneArtifact() throws Exception {
        PipelineRun run = seedSuccessfulBuildRun(UUID.randomUUID());
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        when(files.openManifest(any(), any())).thenAnswer(invocation -> {
            maximum.accumulateAndGet(active.incrementAndGet(), Math::max);
            try {
                TimeUnit.MILLISECONDS.sleep(50);
                Path directory = Files.createTempDirectory(PipelineExecutorChainTest.this.directory, "manifest-");
                Path manifest = directory.resolve("manifest.txt");
                Files.writeString(manifest, "v2\nfile app.jar 9\n");
                return new PipelineFiles.ManifestFile(manifest, "a".repeat(64), 9);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            } catch (IOException failed) {
                throw new UncheckedIOException(failed);
            } finally {
                active.decrementAndGet();
            }
        });
        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            var first = workers.submit(() -> {
                start.await();
                executor.advanceOnExecutionResult(new PipelineProgressEvent("BUILD:first"));
                return null;
            });
            var second = workers.submit(() -> {
                start.await();
                executor.advanceOnExecutionResult(new PipelineProgressEvent("BUILD:second"));
                return null;
            });
            start.countDown();
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
        } finally {
            workers.shutdownNow();
        }

        assertEquals(1, maximum.get());
        assertEquals(1, store.artifacts(TENANT.value(), run.id()).size());
        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
    }

    @Test
    void concurrentResultSweepsSendOneNotification() throws Exception {
        UUID channelId = UUID.randomUUID();
        PipelineDefinition definition = definition(stage(
                "notify",
                PipelineStageKind.NOTIFY,
                0,
                PipelineStageConfig.notify(channelId, "PIPELINE_RUN_RESULT", Map.of()),
                PipelineRunIf.ON_SUCCESS));
        PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition), definition);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            var first = workers.submit(() -> {
                start.await();
                executor.advanceOnExecutionResult(new PipelineProgressEvent("NOTIFY:first"));
                return null;
            });
            var second = workers.submit(() -> {
                start.await();
                executor.advanceOnExecutionResult(new PipelineProgressEvent("NOTIFY:second"));
                return null;
            });
            start.countDown();
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
        } finally {
            workers.shutdownNow();
        }

        verify(channelSender, times(1)).send(any(), any(), any(), any(), any());
        PipelineStageRun stage = store.stages(TENANT.value(), run.id()).getFirst();
        assertEquals(
                PipelineNotificationStatus.SENT,
                store.notification(TENANT.value(), stage.notificationDeliveryId())
                        .orElseThrow()
                        .status());
    }

    @Test
    void anUpToDateBuildSkipsItsStageAndItsDependentReleaseFailsByName() {
        UUID buildConfig = UUID.randomUUID();
        PipelineRun run = seedRun(
                PipelineDefinitionSnapshot.of(
                        definition(
                                stage(
                                        "build-a",
                                        PipelineStageKind.BUILD,
                                        0,
                                        PipelineStageConfig.build(buildConfig),
                                        PipelineRunIf.ON_SUCCESS),
                                stage(
                                        "release",
                                        PipelineStageKind.RELEASE,
                                        1,
                                        PipelineStageConfig.release(
                                                "build-a",
                                                List.of(new com.lightningpom.core.pipeline.PipelineReleaseTargetConfig(
                                                        RUNNER.value(), "files", "apps/widget", false, null)),
                                                null,
                                                null),
                                        PipelineRunIf.ON_SUCCESS)),
                        false),
                definition());
        when(startBuild.start(any(), any(), any(), any(), any()))
                .thenAnswer(invocation ->
                        buildRun(UUID.randomUUID(), invocation.getArgument(2), BuildRunStatus.UP_TO_DATE));
        when(buildRuns.find(any(), any()))
                .thenAnswer(invocation -> java.util.Optional.of(
                        buildRun(invocation.getArgument(1), buildConfig, BuildRunStatus.UP_TO_DATE)));

        for (int tick = 0;
                tick < 6
                        && !store.findRun(TENANT.value(), run.id())
                                .orElseThrow()
                                .isTerminal();
                tick++) {
            executor.drive();
            clock.advance(Duration.ofSeconds(1));
        }

        List<PipelineStageRun> stages = store.stages(TENANT.value(), run.id());
        String dump = stages.stream()
                .map(item -> item.stageKey() + "=" + item.status() + "/" + item.errorCode())
                .toList()
                .toString();
        PipelineStageRun build = stages.stream()
                .filter(item -> "build-a".equals(item.stageKey()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no build-a stage; stages=" + dump + " run="
                        + store.findRun(TENANT.value(), run.id()).orElseThrow().status()));
        PipelineStageRun release = stages.stream()
                .filter(item -> "release".equals(item.stageKey()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no release stage; stages=" + dump + " run="
                        + store.findRun(TENANT.value(), run.id()).orElseThrow().status()));
        assertEquals(
                PipelineStageStatus.SKIPPED,
                build.status(),
                "build-a was " + build.status() + "/" + build.errorCode() + "/" + build.errorMessage());
        assertEquals("UP_TO_DATE", build.reason());
        assertEquals(PipelineStageStatus.FAILED, release.status());
        assertEquals("UPSTREAM_NOT_BUILT", release.errorCode());
    }

    @Test
    void aContinuedFailureDoesNotBlockLaterOnSuccessStagesButStillFailsTheRun() {
        UUID buildA = UUID.randomUUID();
        UUID buildB = UUID.randomUUID();
        UUID channelId = UUID.randomUUID();
        PipelineDefinition definition = definition(
                stage(
                        "build-a",
                        PipelineStageKind.BUILD,
                        0,
                        PipelineStageConfig.build(buildA),
                        PipelineRunIf.ON_SUCCESS,
                        PipelineFailurePolicy.CONTINUE),
                stage(
                        "build-b",
                        PipelineStageKind.BUILD,
                        1,
                        PipelineStageConfig.build(buildB),
                        PipelineRunIf.ON_SUCCESS),
                stage(
                        "notify",
                        PipelineStageKind.NOTIFY,
                        2,
                        PipelineStageConfig.notify(channelId, "PIPELINE_RUN_RESULT", Map.of()),
                        PipelineRunIf.ALWAYS));
        PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition), definition);
        Map<UUID, BuildRun> builds = new HashMap<>();
        when(startBuild.start(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            BuildRunStatus status = builds.isEmpty() ? BuildRunStatus.FAILED : BuildRunStatus.SUCCEEDED;
            BuildRun build = buildRun(UUID.randomUUID(), invocation.getArgument(2), status);
            builds.put(build.id(), build);
            return build;
        });
        when(buildRuns.find(any(), any()))
                .thenAnswer(invocation -> Optional.ofNullable(builds.get(invocation.getArgument(1))));

        driveUntilTerminal(run, 12);

        List<PipelineStageRun> stages = store.stages(TENANT.value(), run.id());
        assertEquals(
                PipelineRunStatus.FAILED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        assertEquals(
                PipelineStageStatus.FAILED,
                stages.stream()
                        .filter(stage -> "build-a".equals(stage.stageKey()))
                        .findFirst()
                        .orElseThrow()
                        .status());
        assertEquals(
                PipelineStageStatus.SUCCEEDED,
                stages.stream()
                        .filter(stage -> "build-b".equals(stage.stageKey()))
                        .findFirst()
                        .orElseThrow()
                        .status());
        assertEquals(
                PipelineStageStatus.SUCCEEDED,
                stages.stream()
                        .filter(stage -> "notify".equals(stage.stageKey()))
                        .findFirst()
                        .orElseThrow()
                        .status());
    }

    @Test
    void aStoppingFailureSkipsOnSuccessStagesButStillRunsTheFailureFinalizer() {
        UUID buildA = UUID.randomUUID();
        UUID buildB = UUID.randomUUID();
        UUID channelId = UUID.randomUUID();
        PipelineDefinition definition = definition(
                stage(
                        "build-a",
                        PipelineStageKind.BUILD,
                        0,
                        PipelineStageConfig.build(buildA),
                        PipelineRunIf.ON_SUCCESS),
                stage(
                        "build-b",
                        PipelineStageKind.BUILD,
                        1,
                        PipelineStageConfig.build(buildB),
                        PipelineRunIf.ON_SUCCESS),
                stage(
                        "notify",
                        PipelineStageKind.NOTIFY,
                        2,
                        PipelineStageConfig.notify(channelId, "PIPELINE_RUN_FAILED", Map.of()),
                        PipelineRunIf.ON_FAILURE));
        PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition), definition);
        when(startBuild.start(any(), any(), any(), any(), any()))
                .thenAnswer(
                        invocation -> buildRun(UUID.randomUUID(), invocation.getArgument(2), BuildRunStatus.FAILED));
        when(buildRuns.find(any(), any()))
                .thenAnswer(
                        invocation -> Optional.of(buildRun(invocation.getArgument(1), buildA, BuildRunStatus.FAILED)));

        for (int tick = 0;
                tick < 10
                        && !store.findRun(TENANT.value(), run.id())
                                .orElseThrow()
                                .isTerminal();
                tick++) {
            executor.drive();
            clock.advance(Duration.ofSeconds(1));
        }

        List<PipelineStageRun> stages = store.stages(TENANT.value(), run.id());
        PipelineStageRun skipped = stages.stream()
                .filter(stage -> "build-b".equals(stage.stageKey()))
                .findFirst()
                .orElseThrow();
        assertEquals(PipelineStageStatus.SKIPPED, skipped.status());
        assertEquals("PREVIOUS_FAILED", skipped.reason());
        assertEquals(
                PipelineStageStatus.SUCCEEDED,
                stages.stream()
                        .filter(stage -> "notify".equals(stage.stageKey()))
                        .findFirst()
                        .orElseThrow()
                        .status());
        assertEquals(
                PipelineRunStatus.FAILED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
    }

    @Test
    void aDeadDeliveryFailsTheRunWhenTheSnapshotSaysDeliveryMatters() {
        when(channelSender.send(any(), any(), any(), any(), any()))
                .thenReturn(new AlertChannelSender.Delivery(false, "smtp refused", false));
        PipelineDefinition definition = definition(stage(
                "notify",
                PipelineStageKind.NOTIFY,
                0,
                PipelineStageConfig.notify(UUID.randomUUID(), "PIPELINE_RUN_RESULT", Map.of()),
                PipelineRunIf.ON_SUCCESS));
        PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition, true), definition);

        for (int tick = 0;
                tick < 6
                        && !store.findRun(TENANT.value(), run.id())
                                .orElseThrow()
                                .isTerminal();
                tick++) {
            executor.drive();
            clock.advance(Duration.ofSeconds(1));
        }

        PipelineRun finished = store.findRun(TENANT.value(), run.id()).orElseThrow();
        assertEquals(PipelineRunStatus.FAILED, finished.status());
        assertEquals("NOTIFY_DELIVERY_DEAD", finished.errorCode());
        // The stage itself stays SUCCEEDED: the template and the submit worked, the delivery did not, and the
        // timeline has to keep those two facts apart.
        PipelineStageRun stage = store.stages(TENANT.value(), run.id()).getFirst();
        assertEquals(PipelineStageStatus.SUCCEEDED, stage.status());
        assertEquals("NOTIFY_DELIVERY_DEAD", stage.reason());
    }

    @Test
    void v2DeadDeliveryFailsTheRunThroughTheCurrentAttempt() {
        executor.configureGraph(
                new PipelineFeatures(true, true, false, true, false, false, false, false, false, false, false),
                Duration.ofMillis(100));
        when(channelSender.send(any(), any(), any(), any(), any()))
                .thenReturn(new AlertChannelSender.Delivery(false, "smtp refused", false));
        PipelineDefinition definition = definitionV2(stageV2(
                "notify",
                PipelineStageKind.NOTIFY,
                PipelineRunIf.ON_SUCCESS,
                0,
                PipelineStageConfig.notify(UUID.randomUUID(), "PIPELINE_RUN_RESULT", Map.of()),
                List.of(),
                null,
                null,
                PipelineFailurePolicy.STOP_PIPELINE,
                null));
        PipelineRun run = seedV2Run(definition, true);

        executor.drive();

        PipelineRun finished = store.findRun(TENANT.value(), run.id()).orElseThrow();
        assertEquals(PipelineRunStatus.FAILED, finished.status());
        assertEquals("NOTIFY_DELIVERY_DEAD", finished.errorCode());
        assertEquals(
                PipelineStageStatus.SUCCEEDED,
                store.stages(TENANT.value(), run.id()).stream()
                        .filter(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE)
                        .findFirst()
                        .orElseThrow()
                        .status());
    }

    @Test
    void aNotificationPreparationFailureFailsTheStageBeforeSubmission() {
        UUID channelId = UUID.randomUUID();
        PipelineDefinition definition = definition(stage(
                "notify",
                PipelineStageKind.NOTIFY,
                0,
                PipelineStageConfig.notify(channelId, "PIPELINE_RUN_RESULT", Map.of()),
                PipelineRunIf.ON_SUCCESS));
        PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition), definition);
        when(channelCipher.open(any())).thenThrow(new IllegalStateException("key unavailable"));

        executor.drive();

        PipelineStageRun stage = store.stages(TENANT.value(), run.id()).getFirst();
        assertEquals(PipelineStageStatus.FAILED, stage.status());
        assertEquals("NOTIFY_SUBMIT_FAILED", stage.errorCode());
        assertEquals(
                PipelineNotificationStatus.DEAD,
                store.notification(TENANT.value(), stage.notificationDeliveryId())
                        .orElseThrow()
                        .status());
        verify(channelSender, never()).send(any(), any(), any(), any(), any());
    }

    @Test
    void aSenderExceptionRetriesAndEndsAsDeadDeliveryRatherThanStageFailure() {
        PipelineDefinition definition = definition(stage(
                "notify",
                PipelineStageKind.NOTIFY,
                0,
                PipelineStageConfig.notify(UUID.randomUUID(), "PIPELINE_RUN_RESULT", Map.of()),
                PipelineRunIf.ON_SUCCESS));
        PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition), definition);
        when(channelSender.send(any(), any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("smtp unavailable"));

        for (int tick = 0;
                tick < 6
                        && !store.findRun(TENANT.value(), run.id())
                                .orElseThrow()
                                .isTerminal();
                tick++) {
            executor.drive();
            clock.advance(Duration.ofSeconds(31));
        }

        PipelineStageRun stage = store.stages(TENANT.value(), run.id()).getFirst();
        assertEquals(PipelineStageStatus.SUCCEEDED, stage.status());
        assertEquals("NOTIFY_DELIVERY_DEAD", stage.reason());
        assertEquals(
                PipelineNotificationStatus.DEAD,
                store.notification(TENANT.value(), stage.notificationDeliveryId())
                        .orElseThrow()
                        .status());
        verify(channelSender, times(3)).send(any(), any(), any(), any(), any());
    }

    @Test
    void cancellationDuringASendKeepsTheRealDeliveryResult() throws Exception {
        CountDownLatch sending = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(channelSender.send(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            sending.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return new AlertChannelSender.Delivery(true, "ok", false);
        });
        PipelineDefinition definition = definition(stage(
                "notify",
                PipelineStageKind.NOTIFY,
                0,
                PipelineStageConfig.notify(UUID.randomUUID(), "PIPELINE_RUN_RESULT", Map.of()),
                PipelineRunIf.ON_SUCCESS));
        PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition), definition);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            Future<?> drive = worker.submit(executor::drive);
            assertTrue(sending.await(5, TimeUnit.SECONDS));
            PipelineStageRun stage = store.stages(TENANT.value(), run.id()).getFirst();
            assertTrue(store.notification(TENANT.value(), stage.notificationDeliveryId())
                            .orElseThrow()
                            .sendStartedAt()
                    != null);
            assertTrue(store.requestRunCancel(TENANT.value(), run.id(), AT.plusSeconds(60), AT));
            assertTrue(store.requestStageCancel(TENANT.value(), stage.id(), "cancel-token", AT));
            long token = store.findRun(TENANT.value(), run.id()).orElseThrow().fencingToken();
            assertTrue(store.finishStage(
                    TENANT.value(),
                    run.id(),
                    stage.id(),
                    token,
                    PipelineStageStatus.CANCELLED,
                    null,
                    null,
                    "CANCELLED_AFTER_SUBMIT",
                    AT));
            assertTrue(store.finishRun(TENANT.value(), run.id(), token, PipelineRunStatus.CANCELLED, null, null, AT));
            release.countDown();
            drive.get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            worker.shutdownNow();
        }

        PipelineStageRun stage = store.stages(TENANT.value(), run.id()).getFirst();
        assertEquals(
                PipelineNotificationStatus.SENT,
                store.notification(TENANT.value(), stage.notificationDeliveryId())
                        .orElseThrow()
                        .status());
        assertEquals(PipelineStageStatus.CANCELLED, stage.status());
        assertEquals("CANCELLED_AFTER_SUBMIT", stage.reason());
        assertEquals(
                PipelineRunStatus.CANCELLED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
    }

    @Test
    void aDeadDeliveryOverridesAPartialRunWhenTheSnapshotSaysItMatters() {
        UUID buildConfig = UUID.randomUUID();
        UUID batch = UUID.randomUUID();
        UUID channelId = UUID.randomUUID();
        PipelineDefinition definition = definition(
                stage(
                        "build-app",
                        PipelineStageKind.BUILD,
                        0,
                        PipelineStageConfig.build(buildConfig),
                        PipelineRunIf.ON_SUCCESS),
                stage(
                        "release",
                        PipelineStageKind.RELEASE,
                        1,
                        PipelineStageConfig.release(
                                "build-app",
                                List.of(new com.lightningpom.core.pipeline.PipelineReleaseTargetConfig(
                                        RUNNER.value(), "files", "apps/widget", false, null)),
                                null,
                                null),
                        PipelineRunIf.ON_SUCCESS),
                stage(
                        "notify",
                        PipelineStageKind.NOTIFY,
                        2,
                        PipelineStageConfig.notify(channelId, "PIPELINE_RUN_RESULT", Map.of()),
                        PipelineRunIf.ALWAYS));
        PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition, true), definition);
        when(startBuild.start(any(), any(), any(), any(), any()))
                .thenAnswer(invocation -> buildRun(UUID.randomUUID(), buildConfig, BuildRunStatus.SUCCEEDED));
        when(buildRuns.find(any(), any()))
                .thenAnswer(invocation ->
                        Optional.of(buildRun(invocation.getArgument(1), buildConfig, BuildRunStatus.SUCCEEDED)));
        when(startRelease.start(any(), any(), any(), any(), any(), any()))
                .thenReturn(new BuildReleaseBatch(
                        batch,
                        TENANT,
                        buildConfig,
                        UUID.randomUUID(),
                        BuildReleaseBatchStatus.RUNNING,
                        1,
                        0,
                        0,
                        null,
                        null,
                        "owner",
                        AT,
                        null,
                        0,
                        0,
                        null,
                        null));
        when(releases.findBatch(any(), any()))
                .thenReturn(Optional.of(new BuildReleaseBatch(
                        batch,
                        TENANT,
                        buildConfig,
                        UUID.randomUUID(),
                        BuildReleaseBatchStatus.PARTIAL,
                        2,
                        1,
                        0,
                        null,
                        null,
                        "owner",
                        AT,
                        AT.plusSeconds(1),
                        1,
                        9,
                        null,
                        null)));
        when(channelSender.send(any(), any(), any(), any(), any()))
                .thenReturn(new AlertChannelSender.Delivery(false, "smtp refused", false));

        for (int tick = 0;
                tick < 10
                        && !store.findRun(TENANT.value(), run.id())
                                .orElseThrow()
                                .isTerminal();
                tick++) {
            executor.drive();
            clock.advance(Duration.ofSeconds(1));
        }

        PipelineRun finished = store.findRun(TENANT.value(), run.id()).orElseThrow();
        assertEquals(PipelineRunStatus.FAILED, finished.status());
        assertEquals("NOTIFY_DELIVERY_DEAD", finished.errorCode());
        assertEquals(
                PipelineStageStatus.SUCCEEDED,
                store.stages(TENANT.value(), run.id()).stream()
                        .filter(stage -> "notify".equals(stage.stageKey()))
                        .findFirst()
                        .orElseThrow()
                        .status());
    }

    @Test
    void aKilledControlPlaneWaitsForTheExitAckBeforeClosingTheRun() {
        UUID buildConfig = UUID.randomUUID();
        PipelineRun run = seedBuildRun(buildConfig);
        // A build that never answers: the stage stays RUNNING, which is the only arrangement a kill -9 leaves.
        when(startBuild.start(any(), any(), any(), any(), any()))
                .thenAnswer(
                        invocation -> buildRun(UUID.randomUUID(), invocation.getArgument(2), BuildRunStatus.SUCCEEDED));
        when(buildRuns.find(any(), any()))
                .thenAnswer(invocation -> java.util.Optional.of(runningBuild(invocation.getArgument(1), buildConfig)));

        executor.drive();
        PipelineStageRun runningStage = store.stages(TENANT.value(), run.id()).getFirst();
        assertEquals(PipelineStageStatus.RUNNING, runningStage.status());

        // The instance dies: its lease runs out and a different instance reconciles the row.
        clock.advance(Duration.ofMinutes(10));
        PipelineReconciler reconciler = new PipelineReconciler(
                store,
                mock(com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore.class),
                mock(com.lightningpom.pipeline.core.usecase.DecidePipelineApprovalUseCase.class),
                unitOfWork,
                audit,
                cancellations,
                metrics,
                new StageActivityRegistry(),
                clock,
                "instance-b",
                Duration.ofSeconds(90),
                30,
                Duration.ofSeconds(60),
                15_000);
        doAnswer(invocation -> {
                    PipelineStageRun stage =
                            store.findStage(TENANT.value(), runningStage.id()).orElseThrow();
                    new PipelineCancellationAudit(
                                    store,
                                    buildRuns,
                                    audit,
                                    unitOfWork,
                                    clock,
                                    metrics,
                                    mock(ApplicationEventPublisher.class))
                            .acknowledge(
                                    new AgentRecord(RUNNER, TENANT, "runner-1", "302a0607", "1.0.0", AT, AT, null),
                                    new StageExitAck(
                                            run.id().toString(),
                                            stage.id().toString(),
                                            stage.attempt(),
                                            stage.cancelAckToken(),
                                            0,
                                            null,
                                            null,
                                            true,
                                            StageExitResult.EXITED));
                    return null;
                })
                .when(cancellations)
                .dispatch(any());
        reconciler.reconcile();

        // Recovery asks the old holder to stop; it does not write a verdict before the machine answers.
        PipelineRun recovering = store.findRun(TENANT.value(), run.id()).orElseThrow();
        assertEquals(PipelineRunStatus.RUNNING, recovering.status());
        assertNotNull(recovering.cancelRequestedAt());
        assertNull(recovering.endedAt());
        PipelineStageRun stopped =
                store.findStage(TENANT.value(), runningStage.id()).orElseThrow();
        assertEquals(PipelineStageStatus.CANCELLED, stopped.status());
        assertEquals(PipelineCancelResult.EXITED, stopped.cancelAckResult());
        assertTrue(stopped.cancelRequestedAt() != null, "recovery must ask the stage to stop");

        // The machine answers in the recovery dispatch window: the confirmation is attached and the next
        // reconciler tick closes the run as CANCELLED, not ABNORMAL.
        verify(buildRuns)
                .acknowledgeCancel(
                        eq(TENANT),
                        eq(stopped.buildRunId()),
                        eq(stopped.cancelAckToken()),
                        eq(StageExitResult.EXITED),
                        eq(true),
                        eq(clock.instant()));
        reconciler.reconcile();
        PipelineRun recovered = store.findRun(TENANT.value(), run.id()).orElseThrow();
        assertEquals(PipelineRunStatus.CANCELLED, recovered.status());
        assertNull(recovered.errorCode());
        assertNotNull(recovered.endedAt());
    }

    @Test
    void aCancelledRunConvergesEvenWhenAStageWasAlreadyQueued() {
        PipelineRun run = seedRun(
                PipelineDefinitionSnapshot.of(
                        definition(stage(
                                "build-a",
                                PipelineStageKind.BUILD,
                                0,
                                PipelineStageConfig.build(UUID.randomUUID()),
                                PipelineRunIf.ON_SUCCESS)),
                        false),
                definition());
        assertTrue(store.claimRun(TENANT.value(), run.id(), 0, "instance-a", AT.plusSeconds(90), AT));
        PipelineStageRun queued = queuedStage(run, "build-a");
        store.createStage(queued, 1);
        assertTrue(store.requestRunCancel(TENANT.value(), run.id(), AT.plusSeconds(30), AT));

        executor.drive();

        assertEquals(
                PipelineStageStatus.CANCELLED,
                store.findStage(TENANT.value(), queued.id()).orElseThrow().status(),
                "a stage created but never started must be finished, not left for a dispatcher that skips it");
        assertEquals(
                PipelineRunStatus.CANCELLED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
    }

    @Test
    void aMissingBuildConfigFailsTheStageWithANamedCode() {
        PipelineRun run = seedRun(
                PipelineDefinitionSnapshot.of(
                        definition(stage(
                                "build-a",
                                PipelineStageKind.BUILD,
                                0,
                                PipelineStageConfig.build(UUID.randomUUID()),
                                PipelineRunIf.ON_SUCCESS)),
                        false),
                definition());
        // The reference cannot be resolved: the stage must record a named failure instead of leaving the tick to
        // throw, which is what the tick-level catch would otherwise turn into a silent retry loop.
        when(buildConfigs.find(any(), any())).thenReturn(java.util.Optional.empty());

        executor.drive();

        PipelineStageRun stage = store.stages(TENANT.value(), run.id()).getFirst();
        assertEquals(PipelineStageStatus.FAILED, stage.status());
        assertEquals("REFERENCE_GONE", stage.errorCode());
    }

    @Test
    void scriptFanOutCreatesOneChildPerAgentAndCollectsEachOutput() {
        UUID scriptId = UUID.randomUUID();
        UUID firstAgent = UUID.randomUUID();
        UUID secondAgent = UUID.randomUUID();
        PipelineDefinition definition = definition(stage(
                "checks",
                PipelineStageKind.SCRIPT,
                0,
                PipelineStageConfig.scriptFanout(
                        scriptId, List.of(firstAgent, secondAgent), Map.of(), Map.of(), Map.of()),
                PipelineRunIf.ON_SUCCESS));
        PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition), definition);
        Map<UUID, CommandRun> commands = stubScriptIdentity(scriptId);
        when(startScript.startTracked(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    CommandRun command = scriptCommand(scriptId, CommandRunStatus.SUCCEEDED);
                    commands.put(command.id(), command);
                    com.lightningpom.core.port.CommandOutputSink sink = invocation.getArgument(9);
                    sink.accept(new com.lightningpom.protocol.CommandOutput(
                            command.commandId(),
                            1,
                            com.lightningpom.protocol.CommandOutputStream.STDOUT,
                            "checked-" + invocation.getArgument(2),
                            false));
                    return new RunScriptUseCase.AsyncScriptRun(UUID.randomUUID(), command);
                });

        executor.drive();
        executor.drive();
        executor.drive();

        List<PipelineStageRun> stages = store.stages(TENANT.value(), run.id());
        assertEquals(3, stages.size());
        PipelineStageRun parent = stages.stream()
                .filter(stage -> stage.targetKey().isEmpty())
                .findFirst()
                .orElseThrow();
        assertEquals(PipelineStageStatus.SUCCEEDED, parent.status());
        assertEquals(
                2,
                stages.stream()
                        .filter(stage -> !stage.targetKey().isEmpty())
                        .filter(stage -> stage.status() == PipelineStageStatus.SUCCEEDED)
                        .count());
        assertEquals(
                PipelineRunStatus.SUCCEEDED,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
        assertTrue(store.logs(TENANT.value(), parent.id(), null, 1, 10).stream()
                .anyMatch(chunk -> chunk.content().contains("stage=SUCCEEDED")));
        assertTrue(stages.stream()
                .filter(stage -> !stage.targetKey().isEmpty())
                .allMatch(stage ->
                        !store.logs(TENANT.value(), stage.id(), null, 1, 10).isEmpty()));
    }

    @Test
    void aSingleAgentScriptForwardsEnvironmentAndFinishesWithItsLinkedRun() {
        UUID scriptId = UUID.randomUUID();
        UUID scriptRunId = UUID.randomUUID();
        Map<String, String> variables = Map.of("greeting", "hello");
        Map<String, String> secretRefs = Map.of();
        Map<String, String> environment = Map.of("FOO", "bar");
        PipelineDefinition definition = definition(stage(
                "script",
                PipelineStageKind.SCRIPT,
                0,
                PipelineStageConfig.script(scriptId, RUNNER.value(), variables, secretRefs, environment),
                PipelineRunIf.ON_SUCCESS));
        PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition), definition);
        Script script = mock(Script.class);
        when(script.id()).thenReturn(scriptId);
        when(script.kind()).thenReturn(ScriptKind.SHELL);
        when(scripts.find(any(), any())).thenReturn(Optional.of(script));
        CommandRun command = scriptCommand(scriptId, CommandRunStatus.SUCCEEDED);
        when(startScript.startTracked(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new RunScriptUseCase.AsyncScriptRun(scriptRunId, command));
        when(commandRuns.find(any(), any())).thenReturn(Optional.of(command));

        executor.drive();

        PipelineStageRun stage = store.stages(TENANT.value(), run.id()).getFirst();
        assertEquals(PipelineStageStatus.SUCCEEDED, stage.status());
        assertEquals(scriptRunId, stage.scriptRunId());
        assertEquals(command.id(), stage.commandRunId());
        verify(startScript)
                .startTracked(
                        any(),
                        eq(scriptId),
                        any(),
                        eq(variables),
                        eq(secretRefs),
                        eq((long) definition.stages().getFirst().timeoutSeconds() * 1000),
                        eq(environment),
                        any(),
                        any(),
                        any());
    }

    @Test
    void scriptTimeoutAndAbortMapToTheirOwnStageResults() {
        for (CommandRunStatus status : List.of(CommandRunStatus.TIMED_OUT, CommandRunStatus.ABORTED)) {
            UUID scriptId = UUID.randomUUID();
            PipelineDefinition definition = definition(
                    "chain-" + status.name().toLowerCase(java.util.Locale.ROOT),
                    stage(
                            "script",
                            PipelineStageKind.SCRIPT,
                            0,
                            PipelineStageConfig.script(scriptId, RUNNER.value(), Map.of(), Map.of(), Map.of()),
                            PipelineRunIf.ON_SUCCESS));
            PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition), definition);
            Script script = mock(Script.class);
            when(script.id()).thenReturn(scriptId);
            when(script.kind()).thenReturn(ScriptKind.SHELL);
            when(scripts.find(any(), any())).thenReturn(Optional.of(script));
            CommandRun command = scriptCommand(scriptId, status);
            when(startScript.startTracked(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                    .thenReturn(new RunScriptUseCase.AsyncScriptRun(UUID.randomUUID(), command));
            when(commandRuns.find(any(), any())).thenReturn(Optional.of(command));

            executor.drive();

            PipelineStageRun stage = store.stages(TENANT.value(), run.id()).getFirst();
            assertEquals(
                    status == CommandRunStatus.TIMED_OUT ? PipelineStageStatus.FAILED : PipelineStageStatus.CANCELLED,
                    stage.status());
            assertEquals(
                    status == CommandRunStatus.TIMED_OUT ? "TIMEOUT" : "CANCELLED_BEFORE_START",
                    stage.reason() == null ? stage.errorCode() : stage.reason());
        }
    }

    @Test
    void aMissingScriptAgentFailsAtRuntimeWithReferenceGone() {
        UUID scriptId = UUID.randomUUID();
        PipelineDefinition definition = definition(stage(
                "script",
                PipelineStageKind.SCRIPT,
                0,
                PipelineStageConfig.script(scriptId, UUID.randomUUID(), Map.of(), Map.of(), Map.of()),
                PipelineRunIf.ON_SUCCESS));
        PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition), definition);
        when(scripts.find(any(), any())).thenReturn(Optional.of(mock(Script.class)));
        when(agents.findById(any(), any())).thenReturn(Optional.empty());

        executor.drive();

        PipelineStageRun stage = store.stages(TENANT.value(), run.id()).getFirst();
        assertEquals(PipelineStageStatus.FAILED, stage.status());
        assertEquals("REFERENCE_GONE", stage.errorCode());
        verify(startScript, never()).startTracked(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    private static long p99Nanos(long[] samples) {
        Arrays.sort(samples);
        return samples[Math.max(0, (int) Math.ceil(samples.length * 0.99) - 1)];
    }

    private PipelineAdmissionStore admissionStore() {
        return new JdbcPipelineAdmissionStore(new JdbcTemplate(dataSource), DatabaseVendor.SQLITE);
    }

    private Map<UUID, BuildRun> stubBuilds() {
        Map<UUID, BuildRun> builds = new HashMap<>();
        when(startBuild.start(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            BuildRun build = runningBuild(UUID.randomUUID(), invocation.getArgument(2));
            builds.put(build.id(), build);
            return build;
        });
        when(buildRuns.find(any(), any()))
                .thenAnswer(invocation -> Optional.ofNullable(builds.get(invocation.getArgument(1))));
        return builds;
    }

    private Map<UUID, CommandRun> stubScriptIdentity(UUID scriptId) {
        Script script = mock(Script.class);
        when(script.id()).thenReturn(scriptId);
        when(script.kind()).thenReturn(ScriptKind.SHELL);
        when(scripts.find(any(), any())).thenReturn(Optional.of(script));
        Map<UUID, CommandRun> commands = new HashMap<>();
        when(commandRuns.find(any(), any()))
                .thenAnswer(invocation -> Optional.ofNullable(commands.get(invocation.getArgument(1))));
        return commands;
    }

    private Map<UUID, BuildReleaseBatch> stubReleases() {
        Map<UUID, BuildReleaseBatch> batches = new HashMap<>();
        when(startRelease.start(any(), any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            BuildReleaseBatch batch =
                    releaseBatch(UUID.randomUUID(), invocation.getArgument(2), BuildReleaseBatchStatus.RUNNING);
            batches.put(batch.id(), batch);
            return batch;
        });
        when(releases.findBatch(any(), any())).thenAnswer(invocation -> {
            BuildReleaseBatch batch = batches.get(invocation.getArgument(1));
            return Optional.of(
                    batch == null
                            ? null
                            : releaseBatch(batch.id(), batch.configId(), BuildReleaseBatchStatus.SUCCEEDED));
        });
        return batches;
    }

    private void configureSubPipelines() {
        PipelineFeatures features =
                new PipelineFeatures(true, true, false, true, false, false, true, false, false, false, false);
        PipelineValidator validator =
                new PipelineValidator(buildConfigs, repositories, scripts, channels, agents, assets);
        executor.configureGraph(features, Duration.ofMillis(100));
        subRunEvents = new JdbcPipelineSubRunEventStore(new JdbcTemplate(dataSource));
        subRuns = new RunPipelineUseCase(RunPipelineDeps.minimal(
                        store,
                        store,
                        store,
                        validator,
                        audit,
                        unitOfWork,
                        Duration.ofSeconds(60),
                        Duration.ofSeconds(60))
                .withFeatures(features));
        executor.configureComposition(
                new JdbcPipelineDefinitionRevisionStore(new JdbcTemplate(dataSource), DatabaseVendor.SQLITE),
                subRunEvents,
                subRuns);
    }

    private CrossTenantStores configureCrossTenantSubPipelines() {
        PipelineFeatures features =
                new PipelineFeatures(true, true, false, true, false, false, true, false, true, false, false);
        PipelineValidator validator =
                new PipelineValidator(buildConfigs, repositories, scripts, channels, agents, assets);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        JdbcPipelineDefinitionRevisionStore revisions =
                new JdbcPipelineDefinitionRevisionStore(jdbc, DatabaseVendor.SQLITE);
        JdbcPipelineGrantStore grants = new JdbcPipelineGrantStore(jdbc, DatabaseVendor.SQLITE);
        JdbcPipelineCrossTenantRunLinkStore links = new JdbcPipelineCrossTenantRunLinkStore(jdbc);
        JdbcPipelineCrossTenantArtifactLinkStore artifacts = new JdbcPipelineCrossTenantArtifactLinkStore(jdbc);
        executor.configureGraph(features, Duration.ofMillis(100));
        subRunEvents = new JdbcPipelineSubRunEventStore(jdbc);
        subRuns = new RunPipelineUseCase(new RunPipelineDeps(
                store,
                store,
                store,
                validator,
                audit,
                unitOfWork,
                Duration.ofSeconds(60),
                Duration.ofSeconds(60),
                false,
                features,
                null,
                1000,
                grants,
                links));
        executor.configureComposition(revisions, subRunEvents, subRuns);
        executor.configureCrossTenant(
                new PipelineSubPipelineCallResolver(store, revisions, grants, features, clock), links, artifacts);
        return new CrossTenantStores(grants, links, artifacts);
    }

    private record CrossTenantStores(
            JdbcPipelineGrantStore grants,
            JdbcPipelineCrossTenantRunLinkStore links,
            JdbcPipelineCrossTenantArtifactLinkStore artifacts) {}

    private static PipelineGrant callGrant(
            UUID id,
            TenantId tenant,
            TenantId counterparty,
            PipelineGrant.Direction direction,
            UUID upstreamDefinitionId,
            UUID downstreamDefinitionId,
            Instant expiresAt) {
        return new PipelineGrant(
                id,
                tenant.value(),
                direction,
                counterparty.value(),
                upstreamDefinitionId,
                downstreamDefinitionId,
                Set.of(PipelineGrant.Scope.CALL, PipelineGrant.Scope.READ_STATUS, PipelineGrant.Scope.READ_OUTPUT),
                true,
                expiresAt,
                "owner",
                "approver",
                AT,
                AT);
    }

    private static PipelineGrant disabled(PipelineGrant grant, Instant now) {
        return new PipelineGrant(
                grant.id(),
                grant.tenantId(),
                grant.direction(),
                grant.counterpartyTenantId(),
                grant.upstreamDefinitionId(),
                grant.downstreamDefinitionId(),
                grant.scopes(),
                false,
                grant.expiresAt(),
                grant.createdBy(),
                grant.approvedBy(),
                grant.createdAt(),
                now);
    }

    private void recordRevision(PipelineDefinition definition) {
        new JdbcPipelineDefinitionRevisionStore(new JdbcTemplate(dataSource), DatabaseVendor.SQLITE)
                .create(new PipelineDefinitionRevision(
                        definition.tenantId(),
                        definition.id(),
                        1,
                        PipelineJson.writeSnapshot(PipelineDefinitionSnapshot.ofAll(definition)),
                        "seed",
                        "owner",
                        AT));
    }

    private static PipelineOutput output(String name, String expression) {
        return new PipelineOutput(name, PipelineParameter.Type.STRING, expression, false, "", Map.of(), null);
    }

    private PipelineDefinition seedChildDefinition(String name, PipelineStageSnapshot childStage) {
        return seedChildDefinition(TENANT, name, childStage);
    }

    private PipelineDefinition seedChildDefinition(TenantId tenant, String name, PipelineStageSnapshot childStage) {
        PipelineDefinition child = definitionV2(tenant, name, PipelineDefinitionOptions.v2Defaults(), childStage);
        store.createDefinition(child);
        recordRevision(child);
        return child;
    }

    private record MatrixSeed(PipelineRun run, Map<UUID, BuildRun> builds) {}

    private MatrixSeed seedMatrixRun(int maxParallelInstances) {
        PipelineDefinitionOptions options = new PipelineDefinitionOptions(
                2, 8, maxParallelInstances, PipelineFailurePolicy.STOP_PIPELINE, 86400, List.of(), null);
        PipelineMatrix matrix = new PipelineMatrix(
                Map.of("os", List.of("linux", "darwin", "windows")),
                List.of(),
                List.of(),
                3,
                PipelineMatrix.FailureMode.ALL,
                null,
                1,
                PipelineMatrix.Collect.LIST);
        PipelineDefinition definition = definitionV2(
                options,
                stageV2Orchestrated(
                        "matrix",
                        0,
                        List.of(),
                        new PipelineStageOrchestration(
                                null, PipelineJoin.all(), null, matrix, null, null, List.of(), null, null)));
        return new MatrixSeed(seedV2Run(definition), stubBuilds());
    }

    private PipelineRun seedRetryRun() {
        executor.configureGraph(
                new PipelineFeatures(true, true, false, true, false, false, false, false, false, false, false),
                Duration.ofMillis(100));
        PipelineRetry retry =
                new PipelineRetry(2, PipelineRetry.Backoff.FIXED, 30, 30, List.of(PipelineRetry.On.FAILED), null);
        return seedV2Run(definitionV2(stageV2("build", 0, List.of(), null, retry)));
    }

    private PipelineRun seedV2Run(PipelineDefinition definition) {
        return seedV2Run(TENANT, definition);
    }

    private PipelineRun seedV2Run(TenantId tenant, PipelineDefinition definition) {
        return seedV2Run(tenant, definition, false, false);
    }

    private PipelineRun seedV2Run(PipelineDefinition definition, boolean deliveryFailureAffectsRun) {
        return seedV2Run(TENANT, definition, deliveryFailureAffectsRun, false);
    }

    private PipelineRun seedV2Run(PipelineDefinition definition, boolean deliveryFailureAffectsRun, boolean dryRun) {
        return seedV2Run(TENANT, definition, deliveryFailureAffectsRun, dryRun);
    }

    private PipelineRun seedV2Run(
            TenantId tenant, PipelineDefinition definition, boolean deliveryFailureAffectsRun, boolean dryRun) {
        store.createDefinition(definition);
        UUID id = UUID.randomUUID();
        PipelineDefinitionSnapshot snapshot = PipelineDefinitionSnapshot.of(definition, deliveryFailureAffectsRun)
                .withExecutionMode(
                        dryRun
                                ? com.lightningpom.pipeline.core.pipeline.PipelineExecutionMode.DRY_RUN
                                : com.lightningpom.pipeline.core.pipeline.PipelineExecutionMode.EXECUTE);
        PipelineRunExecution execution = PipelineRunExecution.v2(
                        "definition:" + definition.id(), "{}", PipelineQueueState.WAITING, 5, AT, AT.plusSeconds(3600))
                .withRootRunId(id)
                .withExecutionMode(snapshot.executionMode());
        return store.createRun(
                        definition,
                        new PipelineRun(
                                id,
                                tenant.value(),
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
                                execution))
                .run();
    }

    private static List<PipelineStageDefinition> stageDefinitions(
            UUID definitionId, boolean v2, PipelineStageSnapshot... stages) {
        return stageDefinitions(TENANT.value(), definitionId, v2, stages);
    }

    private static List<PipelineStageDefinition> stageDefinitions(
            UUID tenantId, UUID definitionId, boolean v2, PipelineStageSnapshot... stages) {
        return java.util.Arrays.stream(stages)
                .map(stage -> new PipelineStageDefinition(
                        UUID.randomUUID(),
                        tenantId,
                        definitionId,
                        stage.stageKey(),
                        stage.kind(),
                        stage.positionIndex(),
                        stage.configVersion(),
                        stage.config(),
                        PipelineJson.writeConfig(stage.config()),
                        stage.failurePolicy(),
                        stage.runIf(),
                        stage.timeoutSeconds(),
                        true,
                        v2 ? null : stage.parallelGroup(),
                        AT,
                        AT,
                        v2 ? stage.dependsOn() : List.of(),
                        v2 ? stage.orchestration() : PipelineStageOrchestration.empty()))
                .toList();
    }

    private static PipelineDefinition definitionV2(PipelineStageSnapshot... stages) {
        return definitionV2(PipelineDefinitionOptions.v2Defaults(), stages);
    }

    private static PipelineDefinition definitionV2(PipelineDefinitionOptions options, PipelineStageSnapshot... stages) {
        return definitionV2(TENANT, options, stages);
    }

    private static PipelineDefinition definitionV2(
            TenantId tenant, PipelineDefinitionOptions options, PipelineStageSnapshot... stages) {
        return definitionV2(tenant, "v2-graph", options, stages);
    }

    private static PipelineDefinition definitionV2(
            String name, PipelineDefinitionOptions options, PipelineStageSnapshot... stages) {
        return definitionV2(TENANT, name, options, stages);
    }

    private static PipelineDefinition definitionV2(
            TenantId tenant, String name, PipelineDefinitionOptions options, PipelineStageSnapshot... stages) {
        UUID definitionId = UUID.randomUUID();
        List<PipelineStageDefinition> rows = stageDefinitions(tenant.value(), definitionId, true, stages);
        return new PipelineDefinition(
                definitionId, tenant.value(), name, "", true, 1, 1, "owner", AT, "owner", AT, null, rows, options);
    }

    private static PipelineStageSnapshot stageV2Orchestrated(
            String key, int position, List<String> dependencies, PipelineStageOrchestration orchestration) {
        return new PipelineStageSnapshot(
                key,
                PipelineStageKind.BUILD,
                position,
                1,
                PipelineStageConfig.build(UUID.randomUUID()),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                dependencies.stream()
                        .map(dependency -> new PipelineDependency(dependency, "SUCCESS"))
                        .toList(),
                orchestration);
    }

    private static PipelineStageSnapshot stageV2(
            String key, int position, List<String> dependencies, String when, PipelineRetry retry) {
        return stageV2(
                key,
                PipelineStageKind.BUILD,
                PipelineRunIf.ON_SUCCESS,
                position,
                PipelineStageConfig.build(UUID.randomUUID()),
                dependencies,
                when,
                retry,
                PipelineFailurePolicy.STOP_PIPELINE,
                null);
    }

    private static PipelineStageSnapshot stageV2(
            String key,
            PipelineStageKind kind,
            PipelineRunIf runIf,
            int position,
            PipelineStageConfig config,
            List<String> dependencies,
            String when,
            PipelineRetry retry,
            PipelineFailurePolicy failurePolicy,
            com.lightningpom.core.pipeline.PipelineApprovalPolicy approval) {
        return new PipelineStageSnapshot(
                key,
                kind,
                position,
                1,
                config,
                failurePolicy,
                runIf,
                60,
                true,
                null,
                dependencies.stream()
                        .map(dependency -> new PipelineDependency(dependency, "SUCCESS"))
                        .toList(),
                new PipelineStageOrchestration(
                        when,
                        com.lightningpom.core.pipeline.PipelineJoin.all(),
                        retry,
                        null,
                        null,
                        null,
                        List.of(),
                        null,
                        approval));
    }

    private void driveUntilTerminal(PipelineRun run, int maxTicks) {
        for (int tick = 0;
                tick < maxTicks
                        && !store.findRun(TENANT.value(), run.id())
                                .orElseThrow()
                                .isTerminal();
                tick++) {
            executor.drive();
            clock.advance(Duration.ofSeconds(1));
        }
    }

    private PipelineRun seedBuildRun(UUID buildConfig) {
        PipelineDefinition definition = definition(stage(
                "build-a",
                PipelineStageKind.BUILD,
                0,
                PipelineStageConfig.build(buildConfig),
                PipelineRunIf.ON_SUCCESS));
        return seedRun(PipelineDefinitionSnapshot.of(definition), definition);
    }

    private PipelineRun seedSuccessfulBuildRun(UUID buildConfig) {
        PipelineRun run = seedBuildRun(buildConfig);
        when(startBuild.start(any(), any(), any(), any(), any()))
                .thenAnswer(
                        invocation -> buildRun(UUID.randomUUID(), invocation.getArgument(2), BuildRunStatus.SUCCEEDED));
        when(buildRuns.find(any(), any()))
                .thenAnswer(invocation ->
                        Optional.of(buildRun(invocation.getArgument(1), buildConfig, BuildRunStatus.SUCCEEDED)));
        return run;
    }

    private PipelineRun seedRun(PipelineDefinitionSnapshot snapshot, PipelineDefinition definition) {
        store.createDefinition(definition);
        return store.createRun(
                        definition,
                        new PipelineRun(
                                UUID.randomUUID(),
                                TENANT.value(),
                                definition.id(),
                                definition.definitionVersion(),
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
                                AT))
                .run();
    }

    private static PipelineDefinition definition(PipelineStageSnapshot... stages) {
        return definition("chain", stages);
    }

    private static PipelineDefinition definition(String name, PipelineStageSnapshot... stages) {
        UUID definitionId = UUID.randomUUID();
        List<PipelineStageDefinition> rows = stageDefinitions(definitionId, false, stages);
        return new PipelineDefinition(
                definitionId, TENANT.value(), name, "", true, 1, 1, "owner", AT, "owner", AT, null, rows);
    }

    private static PipelineStageSnapshot stage(
            String key, PipelineStageKind kind, int position, PipelineStageConfig config, PipelineRunIf runIf) {
        return stage(key, kind, position, config, runIf, PipelineFailurePolicy.STOP);
    }

    private static PipelineStageSnapshot stage(
            String key,
            PipelineStageKind kind,
            int position,
            PipelineStageConfig config,
            PipelineRunIf runIf,
            PipelineFailurePolicy failurePolicy) {
        return new PipelineStageSnapshot(
                key,
                kind,
                position,
                1,
                config,
                failurePolicy,
                runIf,
                kind == PipelineStageKind.RELEASE ? 3600 : 600,
                true,
                null);
    }

    private static PipelineStageSnapshot parallelStage(
            String key, PipelineStageKind kind, int position, PipelineStageConfig config, String parallelGroup) {
        return new PipelineStageSnapshot(
                key,
                kind,
                position,
                1,
                config,
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                kind == PipelineStageKind.RELEASE ? 3600 : 600,
                true,
                parallelGroup);
    }

    private static PipelineStageRun queuedStage(PipelineRun run, String key) {
        PipelineStageConfig config = PipelineStageConfig.build(UUID.randomUUID());
        return new PipelineStageRun(
                UUID.randomUUID(),
                TENANT.value(),
                run.id(),
                null,
                key,
                1,
                "",
                com.lightningpom.pipeline.core.pipeline.PipelineTargetKind.RUNNER,
                null,
                PipelineStageStatus.QUEUED,
                1,
                PipelineJson.writeConfig(config),
                "{}",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                1,
                0,
                0,
                false,
                0,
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
                AT,
                AT);
    }

    private static CommandRun scriptCommand(UUID scriptId, CommandRunStatus status) {
        Integer exitCode = null;
        if (status == CommandRunStatus.SUCCEEDED) {
            exitCode = 0;
        } else if (status == CommandRunStatus.FAILED) {
            exitCode = 1;
        }
        return new CommandRun(
                UUID.randomUUID(),
                "command-" + UUID.randomUUID(),
                status,
                status == CommandRunStatus.FAILED ? "EXIT_CODE" : null,
                exitCode,
                0,
                0);
    }

    private static BuildReleaseBatch releaseBatch(UUID id, UUID configId, BuildReleaseBatchStatus status) {
        boolean terminal = status.isTerminal();
        return new BuildReleaseBatch(
                id,
                TENANT,
                configId,
                UUID.randomUUID(),
                status,
                1,
                status == BuildReleaseBatchStatus.SUCCEEDED ? 1 : 0,
                status == BuildReleaseBatchStatus.FAILED ? 1 : 0,
                null,
                null,
                "owner",
                AT,
                terminal ? AT.plusSeconds(1) : null,
                terminal ? 1 : 0,
                terminal ? 9 : 0,
                null,
                null);
    }

    private static BuildRun buildRun(UUID id, UUID configId, BuildRunStatus status) {
        // Only a succeeded or failed run carries an exit code; UP_TO_DATE is neither and refuses one.
        Integer exitCode = status == BuildRunStatus.SUCCEEDED ? 0 : null;
        return new BuildRun(
                id,
                TENANT,
                configId,
                1,
                status,
                RUNNER,
                "owner",
                AT,
                AT,
                status.isTerminal() ? AT.plusSeconds(1) : null,
                exitCode,
                null,
                false,
                "0123456789abcdef0123456789abcdef01234567",
                null,
                null,
                null,
                null,
                null,
                null);
    }

    private static BuildConfig buildConfig() {
        return new BuildConfig(
                UUID.randomUUID(),
                TENANT,
                "app",
                UUID.randomUUID(),
                "main",
                "mvn package",
                List.of("target/app.jar"),
                14,
                AT,
                "owner",
                AT,
                "owner");
    }

    private static BuildRun runningBuild(UUID id, UUID configId) {
        return new BuildRun(
                id,
                TENANT,
                configId,
                1,
                BuildRunStatus.RUNNING,
                RUNNER,
                "owner",
                AT,
                AT,
                null,
                null,
                null,
                false,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    private static com.lightningpom.core.build.GitRepository repository() {
        return new com.lightningpom.core.build.GitRepository(
                UUID.randomUUID(),
                TENANT,
                "https://example.test/repo.git",
                "owner",
                new SealedSecret("ciphertext", 1),
                "owner",
                AT);
    }

    private static AlertChannel channel() {
        return new AlertChannel(
                UUID.randomUUID(),
                TENANT,
                "ops",
                AlertChannelKind.EMAIL,
                null,
                "ops@example.test",
                new SealedSecret("ciphertext", 1),
                true,
                "owner",
                AT,
                "owner",
                AT);
    }

    private static AgentRecord runner() {
        return new AgentRecord(RUNNER, TENANT, "runner-1", "302a0607", "1.0.0", AT, AT, null);
    }

    private static int indexOf(List<PipelineStageRun> stages, String key) {
        return stages.stream().map(PipelineStageRun::stageKey).toList().indexOf(key);
    }

    /** A clock the test moves; the executor's lease and backoff arithmetic read it, never the wall clock. */
    private static final class MutableClock extends Clock {

        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}

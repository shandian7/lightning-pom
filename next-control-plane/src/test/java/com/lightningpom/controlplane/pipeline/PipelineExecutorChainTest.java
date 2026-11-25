package com.lightningpom.controlplane.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.controlplane.session.PipelineProgressEvent;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelKind;
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildConfig;
import com.lightningpom.core.build.BuildConfigStore;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseStore;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.command.CommandRunStore;
import com.lightningpom.core.pipeline.PipelineCancelResult;
import com.lightningpom.core.pipeline.PipelineDefinition;
import com.lightningpom.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineJson;
import com.lightningpom.core.pipeline.PipelineNotificationStatus;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineRunIf;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageConfig;
import com.lightningpom.core.pipeline.PipelineStageDefinition;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineStageRun;
import com.lightningpom.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.core.pipeline.PipelineStageStatus;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.script.ScriptStore;
import com.lightningpom.core.usecase.RunScriptUseCase;
import com.lightningpom.core.usecase.StartBuildReleaseUseCase;
import com.lightningpom.core.usecase.StartBuildRunUseCase;
import com.lightningpom.infra.jdbc.DatabaseVendor;
import com.lightningpom.infra.jdbc.FlywayMigrator;
import com.lightningpom.infra.jdbc.pipeline.JdbcPipelineStore;
import com.lightningpom.infra.jdbc.tx.SpringUnitOfWork;
import com.lightningpom.protocol.StageExitAck;
import com.lightningpom.protocol.StageExitResult;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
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
@Tag("standalone-delivery")
class PipelineExecutorChainTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant AT = Instant.parse("2026-11-26T00:00:00Z");
    private static final AgentId RUNNER = AgentId.random();

    @TempDir
    Path directory;

    private HikariDataSource dataSource;
    private JdbcPipelineStore store;
    private SpringUnitOfWork unitOfWork;
    private MutableClock clock;
    private PipelineExecutor executor;

    private final BuildConfigStore buildConfigs = mock(BuildConfigStore.class);
    private final GitRepositoryStore repositories = mock(GitRepositoryStore.class);
    private final ScriptStore scripts = mock(ScriptStore.class);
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
        unitOfWork = new SpringUnitOfWork(transactions);
        clock = new MutableClock(AT);
        executor = new PipelineExecutor(
                store,
                unitOfWork,
                clock,
                "instance-a",
                Duration.ofSeconds(90),
                Duration.ofSeconds(15),
                new PipelineExecutionIdentity(),
                new PipelineLogSink(store, unitOfWork, clock, 0),
                files,
                metrics,
                cancellations,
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
        when(channelSender.send(any(), any(), any(), any(), any()))
                .thenReturn(new AlertChannelSender.Delivery(true, "ok", false));
    }

    @AfterEach
    void closeSchema() {
        dataSource.close();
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

        for (int tick = 0;
                tick < 12
                        && !store.findRun(TENANT.value(), run.id())
                                .orElseThrow()
                                .isTerminal();
                tick++) {
            executor.drive();
            clock.advance(Duration.ofSeconds(1));
        }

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
    void anExecutionResultEventAdvancesTheRunWithoutWaitingForTheScheduler() {
        UUID buildConfig = UUID.randomUUID();
        PipelineDefinition definition = definition(stage(
                "build-a",
                PipelineStageKind.BUILD,
                0,
                PipelineStageConfig.build(buildConfig),
                PipelineRunIf.ON_SUCCESS));
        PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition), definition);
        when(startBuild.start(any(), any(), any(), any(), any()))
                .thenAnswer(
                        invocation -> buildRun(UUID.randomUUID(), invocation.getArgument(2), BuildRunStatus.SUCCEEDED));
        when(buildRuns.find(any(), any()))
                .thenAnswer(invocation ->
                        Optional.of(buildRun(invocation.getArgument(1), buildConfig, BuildRunStatus.SUCCEEDED)));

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
        UUID buildConfig = UUID.randomUUID();
        PipelineDefinition definition = definition(stage(
                "build-a",
                PipelineStageKind.BUILD,
                0,
                PipelineStageConfig.build(buildConfig),
                PipelineRunIf.ON_SUCCESS));
        PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition), definition);
        when(startBuild.start(any(), any(), any(), any(), any()))
                .thenAnswer(
                        invocation -> buildRun(UUID.randomUUID(), invocation.getArgument(2), BuildRunStatus.SUCCEEDED));
        when(buildRuns.find(any(), any()))
                .thenAnswer(invocation ->
                        Optional.of(buildRun(invocation.getArgument(1), buildConfig, BuildRunStatus.SUCCEEDED)));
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

        for (int tick = 0;
                tick < 12
                        && !store.findRun(TENANT.value(), run.id())
                                .orElseThrow()
                                .isTerminal();
                tick++) {
            executor.drive();
            clock.advance(Duration.ofSeconds(1));
        }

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
    void aKilledControlPlaneLeavesTheRunAbnormalAndStillAcceptsTheLateAnswer() {
        UUID buildConfig = UUID.randomUUID();
        PipelineDefinition definition = definition(stage(
                "build-a",
                PipelineStageKind.BUILD,
                0,
                PipelineStageConfig.build(buildConfig),
                PipelineRunIf.ON_SUCCESS));
        PipelineRun run = seedRun(PipelineDefinitionSnapshot.of(definition), definition);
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
                unitOfWork,
                audit,
                cancellations,
                metrics,
                new StageActivityRegistry(),
                clock,
                "instance-b",
                Duration.ofSeconds(90),
                30,
                15_000);
        doAnswer(invocation -> {
                    PipelineStageRun stage =
                            store.findStage(TENANT.value(), runningStage.id()).orElseThrow();
                    new PipelineCancellationAudit(
                                    store, buildRuns, audit, unitOfWork, clock, mock(ApplicationEventPublisher.class))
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

        PipelineRun recovered = store.findRun(TENANT.value(), run.id()).orElseThrow();
        assertEquals(PipelineRunStatus.ABNORMAL, recovered.status());
        assertEquals("STALE_LEASE", recovered.errorCode());
        PipelineStageRun stopped =
                store.findStage(TENANT.value(), runningStage.id()).orElseThrow();
        assertEquals(PipelineStageStatus.ABNORMAL, stopped.status());
        assertEquals("RECOVERY", stopped.errorCode());
        assertTrue(stopped.cancelRequestedAt() != null, "recovery must ask the stage to stop");

        // The machine answers in the recovery dispatch window: the confirmation is attached, and both
        // terminal verdicts stay ABNORMAL.
        verify(buildRuns)
                .acknowledgeCancel(
                        eq(TENANT),
                        eq(stopped.buildRunId()),
                        eq(stopped.cancelAckToken()),
                        eq(StageExitResult.EXITED),
                        eq(true),
                        eq(clock.instant()));
        PipelineStageRun answered =
                store.findStage(TENANT.value(), stopped.id()).orElseThrow();
        assertEquals(PipelineStageStatus.ABNORMAL, answered.status());
        assertEquals(PipelineCancelResult.EXITED, answered.cancelAckResult());
        assertEquals(
                PipelineRunStatus.ABNORMAL,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status(),
                "a late answer never rewrites the run's terminal verdict");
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

    private PipelineRun seedRun(PipelineDefinitionSnapshot snapshot, PipelineDefinition definition) {
        store.createDefinition(definition);
        long runNo = store.reserveRunNo(TENANT.value(), definition.id());
        return store.createRun(
                definition,
                new PipelineRun(
                        UUID.randomUUID(),
                        TENANT.value(),
                        definition.id(),
                        definition.definitionVersion(),
                        PipelineJson.writeSnapshot(snapshot),
                        runNo,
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
                        AT));
    }

    private static PipelineDefinition definition(PipelineStageSnapshot... stages) {
        UUID definitionId = UUID.randomUUID();
        List<PipelineStageDefinition> rows = java.util.Arrays.stream(stages)
                .map(stage -> new PipelineStageDefinition(
                        UUID.randomUUID(),
                        TENANT.value(),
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
                        null,
                        AT,
                        AT))
                .toList();
        return new PipelineDefinition(
                definitionId, TENANT.value(), "chain", "", true, 1, 1, "owner", AT, "owner", AT, null, rows);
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
                true);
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
                com.lightningpom.core.pipeline.PipelineTargetKind.RUNNER,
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

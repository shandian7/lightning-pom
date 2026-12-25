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
package com.lightningpom.pipeline.controlplane.application;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.controlplane.transfer.SpoolReleaseBackupStore;
import com.lightningpom.asset.controlplane.transfer.TransferSpool;
import com.lightningpom.asset.core.script.Script;
import com.lightningpom.asset.core.script.ScriptRunStore;
import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.asset.core.transfer.PullSpoolReconciler;
import com.lightningpom.asset.core.transfer.SpoolLeftoverSource;
import com.lightningpom.asset.core.transfer.SpoolLeftovers;
import com.lightningpom.asset.core.usecase.PullFileUseCase;
import com.lightningpom.asset.core.usecase.RunScriptUseCase;
import com.lightningpom.controlplane.session.PipelineProgressEvent;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseFileRollbackState;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.build.BuildReleaseStepKind;
import com.lightningpom.core.build.BuildReleaseStepStatus;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.page.PageSlices;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.FilePullGateway;
import com.lightningpom.core.port.FilePushGateway;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.ReleaseBackupStore;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.core.security.Digests;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RolePolicy;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.core.usecase.PushFileUseCase;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseFile;
import com.lightningpom.pipeline.core.build.BuildReleaseFileAction;
import com.lightningpom.pipeline.core.build.BuildReleaseFileStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStep;
import com.lightningpom.pipeline.core.build.BuildReleaseStepStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.core.usecase.FinishBuildReleaseUseCase;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.OpaqueBytes;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;

/**
 * The fan-out end to end, with the two wires faked and everything between them real: the use cases, the ledger,
 * the spool and the terminal writes.
 *
 * <p>The assertions are about the fan-out shape the design promised: each artifact is pulled once and pushed
 * to every healthy target, a target's failure ends only that target, the batch ends {@code SUCCEEDED},
 * {@code PARTIAL} or {@code FAILED} from the target terminals, and the spool keeps nothing afterwards.
 */
class BuildReleaseRunnerTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
    private static final Instant NOW = Instant.parse("2026-11-15T09:00:00Z");
    private static final UUID CONFIG = UUID.randomUUID();
    private static final UUID REPOSITORY = UUID.randomUUID();
    private static final AgentId RUNNER = AgentId.random();
    private static final AgentId TARGET = AgentId.random();
    private static final AgentId TARGET_TWO = AgentId.random();
    private static final UnitOfWork DIRECT = new UnitOfWork() {
        @Override
        public <T> T run(Supplier<T> work) {
            return work.get();
        }
    };

    @Test
    void aCancelBetweenFilesStopsBeforeTheNextPullWithWholeArtifactsOnly(@TempDir Path dir) {
        World world = new World(dir);
        world.files.put(
                "manifest.txt",
                "v2\nfile artifact-0-app.jar 3\nfile artifact-1-web.tar.gz 3\n".getBytes(StandardCharsets.UTF_8));
        world.files.put("artifact-0-app.jar", "jar".getBytes(StandardCharsets.UTF_8));
        world.files.put("artifact-1-web.tar.gz", "web".getBytes(StandardCharsets.UTF_8));
        world.targetFiles.put("apps/widget/artifact-0-app.jar", "old".getBytes(StandardCharsets.UTF_8));
        ReleaseCase release = world.runningRelease(null, null, TARGET);

        // The operator's stop arrives while the first push is in flight. The gate is only consulted between
        // files, so that file lands whole and the second artifact is never pulled.
        world.push.afterPush =
                () -> world.releases.requestCancel(TENANT, release.batch().id(), Instant.now());

        world.runner.ship(release.batch(), release.targets(), OPERATOR);

        assertEquals(1, world.push.requests.size(), "the file already in flight finished; no second push");
        assertFalse(
                world.pullsAndPushes.contains("pull:" + CONFIG + "/3/artifact-1-web.tar.gz"),
                "a cancel at a boundary never starts the next pull");
        assertEquals(
                List.of(
                        "pull:" + CONFIG + "/3/manifest.txt",
                        "pull:" + CONFIG + "/3/artifact-0-app.jar",
                        "capture:apps/widget/artifact-0-app.jar",
                        "push:apps/widget/artifact-0-app.jar"),
                world.pullsAndPushes,
                "the old content is taken before the file is overwritten, never after");
        BuildRelease finished = world.targetRows(release.batch().id()).get(TARGET);
        assertEquals(BuildReleaseStatus.CANCELLED, finished.status());
        assertEquals(1, finished.artifactCount(), "what already landed is never denied");
        assertEquals(3L, finished.artifactBytes());
        assertNull(finished.failureReason(), "a cancel is not a failure");
        BuildReleaseBatch batch =
                world.releases.findBatch(TENANT, release.batch().id()).orElseThrow();
        assertEquals(
                BuildReleaseBatchStatus.CANCELLED,
                batch.status(),
                "no target succeeded, so the operator's stop is the batch terminal");
        assertEquals(0, batch.succeededCount());
        assertEquals(0, batch.failedCount(), "the stopped target is not counted as a failure");
        assertTrue(world.spoolIsEmpty());
    }

    @Test
    void shipsEveryArtifactToTheTargetAndLeavesNothingInTheSpool(@TempDir Path dir) {
        World world = new World(dir);
        world.files.put(
                "manifest.txt",
                "v2\nfile artifact-0-app.jar 10\ndir artifact-1-web.tar.gz 12\n".getBytes(StandardCharsets.UTF_8));
        byte[] jar = "jar-bytes".getBytes(StandardCharsets.UTF_8);
        byte[] web = "tar-gz-bytes".getBytes(StandardCharsets.UTF_8);
        world.files.put("artifact-0-app.jar", jar);
        world.files.put("artifact-1-web.tar.gz", web);
        world.targetFiles.put("apps/widget/artifact-0-app.jar", "old-jar".getBytes(StandardCharsets.UTF_8));
        world.targetFiles.put("apps/widget/artifact-1-web.tar.gz", "old-web".getBytes(StandardCharsets.UTF_8));
        ReleaseCase release = world.runningRelease(null, null, TARGET);

        world.runner.ship(release.batch(), release.targets(), OPERATOR);

        BuildReleaseBatch finished =
                world.releases.findBatch(TENANT, release.batch().id()).orElseThrow();
        assertEquals(BuildReleaseBatchStatus.SUCCEEDED, finished.status());
        assertEquals(1, finished.targetCount());
        assertEquals(1, finished.succeededCount());
        assertEquals(0, finished.failedCount());
        assertEquals(2, finished.artifactCount());
        assertEquals(jar.length + web.length, finished.artifactBytes());
        assertNotNull(finished.finishedAt());
        assertNull(finished.failureReason());
        assertEquals(2, world.push.requests.size());
        assertArrayEquals(jar, world.push.delivered.get("apps/widget/artifact-0-app.jar"));
        assertArrayEquals(web, world.push.delivered.get("apps/widget/artifact-1-web.tar.gz"));
        assertEquals(
                List.of(
                        "pull:" + CONFIG + "/3/manifest.txt",
                        "pull:" + CONFIG + "/3/artifact-0-app.jar",
                        "capture:apps/widget/artifact-0-app.jar",
                        "push:apps/widget/artifact-0-app.jar",
                        "pull:" + CONFIG + "/3/artifact-1-web.tar.gz",
                        "capture:apps/widget/artifact-1-web.tar.gz",
                        "push:apps/widget/artifact-1-web.tar.gz"),
                world.pullsAndPushes,
                "the manifest is read before the artifacts, and each artifact is pulled once and then pushed");
        assertTrue(world.spoolIsEmpty(), "the bridge must not keep a third copy of the customer's bytes");
        assertTrue(
                world.audit.events.stream().anyMatch(event -> event.action().equals("build.release.finish")),
                "the outcome reaches the chain once");
    }

    @Test
    void oneArtifactIsPulledOnceAndPushedToEveryTarget(@TempDir Path dir) {
        World world = new World(dir);
        world.files.put("manifest.txt", "v2\nfile artifact-0-app.jar 3\n".getBytes(StandardCharsets.UTF_8));
        byte[] jar = "jar".getBytes(StandardCharsets.UTF_8);
        world.files.put("artifact-0-app.jar", jar);
        world.targetFiles.put("apps/widget/artifact-0-app.jar", "old-widget".getBytes(StandardCharsets.UTF_8));
        world.targetFiles.put("apps/two/artifact-0-app.jar", "old-two".getBytes(StandardCharsets.UTF_8));
        ReleaseCase release = world.runningRelease(null, null, TARGET, TARGET_TWO);

        world.runner.ship(release.batch(), release.targets(), OPERATOR);

        assertEquals(2, world.push.requests.size(), "one pull, two pushes");
        assertEquals(
                2,
                world.pullsAndPushes.stream()
                        .filter(event -> event.startsWith("pull:"))
                        .count());
        assertEquals(
                Set.of(
                        "pull:" + CONFIG + "/3/manifest.txt",
                        "pull:" + CONFIG + "/3/artifact-0-app.jar",
                        "capture:apps/widget/artifact-0-app.jar",
                        "capture:apps/two/artifact-0-app.jar",
                        "push:apps/widget/artifact-0-app.jar",
                        "push:apps/two/artifact-0-app.jar"),
                Set.copyOf(world.pullsAndPushes),
                "the manifest and the artifact are each pulled once, and the artifact is pushed to both targets");
        assertEquals(6, world.pullsAndPushes.size(), "no duplicate pull, capture or push");
        BuildReleaseBatch finished =
                world.releases.findBatch(TENANT, release.batch().id()).orElseThrow();
        assertEquals(BuildReleaseBatchStatus.SUCCEEDED, finished.status());
        assertEquals(2, finished.succeededCount());
        assertEquals(2, finished.artifactCount(), "the aggregate counts deliveries, not artifacts");
    }

    @Test
    void oneTargetsFailureLeavesTheOtherSucceededAndTheBatchPartial(@TempDir Path dir) {
        World world = new World(dir);
        world.files.put("manifest.txt", "v2\nfile artifact-0-app.jar 3\n".getBytes(StandardCharsets.UTF_8));
        world.files.put("artifact-0-app.jar", "jar".getBytes(StandardCharsets.UTF_8));
        world.push.failForAgent = TARGET_TWO;
        ReleaseCase release = world.runningRelease(null, null, TARGET, TARGET_TWO);

        world.runner.ship(release.batch(), release.targets(), OPERATOR);

        BuildReleaseBatch finished =
                world.releases.findBatch(TENANT, release.batch().id()).orElseThrow();
        assertEquals(BuildReleaseBatchStatus.PARTIAL, finished.status());
        assertEquals(1, finished.succeededCount());
        assertEquals(1, finished.failedCount());
        assertNull(finished.failureReason(), "the failed target carries the reason; the batch says the split");
        Map<AgentId, BuildRelease> rows = world.targetRows(release.batch().id());
        assertEquals(BuildReleaseStatus.SUCCEEDED, rows.get(TARGET).status());
        assertEquals(BuildReleaseStatus.FAILED, rows.get(TARGET_TWO).status());
        assertEquals(BuildRelease.PUSH_FAILED, rows.get(TARGET_TWO).failureReason());
        assertTrue(world.spoolIsEmpty());
    }

    @Test
    void theStepLogRecordsTheSharedPullAndEveryTargetsPoints(@TempDir Path dir) {
        World world = new World(dir);
        world.files.put(
                "manifest.txt",
                "v2\nfile artifact-0-app.jar 10\ndir artifact-1-web.tar.gz 12\n".getBytes(StandardCharsets.UTF_8));
        world.files.put("artifact-0-app.jar", "jar".getBytes(StandardCharsets.UTF_8));
        world.files.put("artifact-1-web.tar.gz", "web".getBytes(StandardCharsets.UTF_8));
        ReleaseCase release = world.runningRelease(null, null, TARGET);

        world.runner.ship(release.batch(), release.targets(), OPERATOR);

        List<BuildReleaseStep> rows = world.steps.ofBatch(release.batch().id());
        assertEquals(
                List.of(
                        BuildReleaseStepKind.PULL,
                        BuildReleaseStepKind.PRE_SCRIPT,
                        BuildReleaseStepKind.PULL,
                        BuildReleaseStepKind.CAPTURE,
                        BuildReleaseStepKind.PUSH,
                        BuildReleaseStepKind.PULL,
                        BuildReleaseStepKind.CAPTURE,
                        BuildReleaseStepKind.PUSH,
                        BuildReleaseStepKind.POST_SCRIPT,
                        BuildReleaseStepKind.FINISH),
                rows.stream().map(BuildReleaseStep::kind).toList(),
                "one target and two artifacts give a deterministic order");
        assertNull(rows.getFirst().targetId(), "the manifest pull belongs to the batch");
        BuildRelease target = release.targets().getFirst();
        assertEquals(target.id(), rows.get(1).targetId());
        assertEquals(
                BuildReleaseStepStatus.SKIPPED, rows.get(1).status(), "no pre script is a fact, not a missing row");
        assertEquals(
                BuildReleaseStepStatus.SKIPPED, rows.get(8).status(), "no post script is a fact, not a missing row");
        assertEquals(
                2,
                rows.stream()
                        .filter(row -> row.kind() == BuildReleaseStepKind.PUSH
                                && row.status() == BuildReleaseStepStatus.SUCCEEDED)
                        .count());
        assertTrue(rows.get(9).detail().contains("2 artifacts"), rows.get(9).detail());
        assertTrue(
                rows.getFirst().detail().contains("manifest.txt"),
                "the shared pull names the file it read: " + rows.getFirst().detail());
    }

    @Test
    void theStepLogSeparatesASuccessfulTargetFromAFailedOne(@TempDir Path dir) {
        World world = new World(dir);
        world.files.put("manifest.txt", "v2\nfile artifact-0-app.jar 3\n".getBytes(StandardCharsets.UTF_8));
        world.files.put("artifact-0-app.jar", "jar".getBytes(StandardCharsets.UTF_8));
        world.push.failForAgent = TARGET_TWO;
        ReleaseCase release = world.runningRelease(null, null, TARGET, TARGET_TWO);

        world.runner.ship(release.batch(), release.targets(), OPERATOR);

        List<BuildReleaseStep> rows = world.steps.ofBatch(release.batch().id());
        UUID failed = world.targetRows(release.batch().id()).entrySet().stream()
                .filter(entry -> entry.getKey().equals(TARGET_TWO))
                .map(entry -> entry.getValue().id())
                .findFirst()
                .orElseThrow();
        UUID succeeded = world.targetRows(release.batch().id()).entrySet().stream()
                .filter(entry -> entry.getKey().equals(TARGET))
                .map(entry -> entry.getValue().id())
                .findFirst()
                .orElseThrow();
        assertTrue(
                rows.stream()
                        .anyMatch(row -> row.kind() == BuildReleaseStepKind.PUSH
                                && row.targetId().equals(failed)
                                && row.status() == BuildReleaseStepStatus.FAILED),
                () -> "the failed push is its own line; rows=" + dump(rows, failed, succeeded));
        assertTrue(
                rows.stream()
                        .anyMatch(row -> row.kind() == BuildReleaseStepKind.PUSH
                                && row.targetId().equals(succeeded)
                                && row.status() == BuildReleaseStepStatus.SUCCEEDED),
                () -> "the other machine's line is untouched by that failure; rows=" + dump(rows, failed, succeeded));
        assertTrue(
                rows.stream()
                        .anyMatch(row -> row.kind() == BuildReleaseStepKind.FINISH
                                && row.targetId().equals(failed)
                                && row.status() == BuildReleaseStepStatus.FAILED),
                () -> "the failed target's finish names the code; rows=" + dump(rows, failed, succeeded));
        assertTrue(
                rows.stream()
                        .anyMatch(row -> row.kind() == BuildReleaseStepKind.FINISH
                                && row.targetId().equals(succeeded)
                                && row.status() == BuildReleaseStepStatus.SUCCEEDED),
                () -> "the surviving target finishes succeeded; rows=" + dump(rows, failed, succeeded));
    }

    /**
     * Every row of the batch with its owner named, so a failure of this test carries the step log that decided
     * it. This test drives two targets on two virtual threads; when it reds only inside a full-suite run the
     * stack alone cannot say which target's row is missing, and re-running the class in isolation does not
     * reproduce it. The dump is the evidence that survives the run.
     */
    private static String dump(List<BuildReleaseStep> rows, UUID failed, UUID succeeded) {
        StringBuilder out = new StringBuilder();
        for (BuildReleaseStep row : rows) {
            String owner = row.targetId() == null
                    ? "batch"
                    : row.targetId().equals(failed) ? "failed" : row.targetId().equals(succeeded) ? "succeeded" : "?";
            out.append("\n  ")
                    .append(row.sequence())
                    .append(' ')
                    .append(owner)
                    .append(' ')
                    .append(row.kind())
                    .append(' ')
                    .append(row.status())
                    .append(" :: ")
                    .append(row.detail());
        }
        return out.toString();
    }

    /**
     * The fan-out captures once per target on its own virtual thread, so the captured-file store is written
     * concurrently by design. This pins that the store this test drives survives that concurrency.
     *
     * <p>It is the witness for the red those cases could not attribute: the store was a plain
     * {@code ArrayList} whose {@code capture} iterates to check for a duplicate and then adds. Two threads
     * doing that on a fresh list throw {@code ConcurrentModificationException} (the iterator is created
     * before the other thread's add, {@code hasNext} then sees the new size, and {@code next} finds the
     * modCount changed) or {@code ArrayIndexOutOfBoundsException} (both grow the same empty backing array).
     * Neither is a {@code FileTransferRejectedException}, so it escapes the runner's capture and lands in the
     * push's catch-all, which records {@code PUSH/FAILED INTERNAL} for the target that did nothing wrong —
     * exactly the missing successful line. Measured at roughly one round in 650 with two threads, which is
     * why a single-class rerun never showed it and a full-suite run sometimes did.
     */
    @Test
    void theCapturedFileStoreSurvivesTheFanOutsConcurrency() throws Exception {
        int rounds = 200;
        int targets = 8;
        for (int round = 0; round < rounds; round++) {
            CapturedFiles captured = new CapturedFiles();
            UUID batchId = UUID.randomUUID();
            List<UUID> targetIds = new ArrayList<>();
            for (int index = 0; index < targets; index++) {
                targetIds.add(UUID.randomUUID());
            }
            CountDownLatch go = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(targets);
            try {
                List<Future<?>> racing = new ArrayList<>();
                for (UUID targetId : targetIds) {
                    racing.add(pool.submit(() -> {
                        go.await();
                        captured.capture(new BuildReleaseFile(
                                UUID.randomUUID(),
                                TENANT,
                                batchId,
                                targetId,
                                "app.jar",
                                BuildReleaseFileAction.CREATED,
                                null,
                                0L,
                                null,
                                BuildReleaseFileRollbackState.PENDING,
                                NOW,
                                null));
                        return null;
                    }));
                }
                go.countDown();
                for (Future<?> future : racing) {
                    future.get(10, TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }
            assertEquals(
                    targets,
                    captured.forBatch(TENANT, batchId).size(),
                    "every target's capture landed; round " + round + " lost or refused a row");
        }
    }

    @Test
    void aMissingManifestEndsEveryTargetBeforeAnyPush(@TempDir Path dir) {
        World world = new World(dir);
        ReleaseCase release = world.runningRelease(null, null, TARGET, TARGET_TWO);

        world.runner.ship(release.batch(), release.targets(), OPERATOR);

        BuildReleaseBatch finished =
                world.releases.findBatch(TENANT, release.batch().id()).orElseThrow();
        assertEquals(BuildReleaseBatchStatus.FAILED, finished.status());
        assertEquals(0, finished.succeededCount());
        assertEquals(2, finished.failedCount());
        assertEquals(BuildRelease.MANIFEST_MISSING, finished.failureReason());
        assertTrue(world.push.requests.isEmpty());
        assertTrue(world.targetRows(release.batch().id()).values().stream()
                .allMatch(row -> BuildRelease.MANIFEST_MISSING.equals(row.failureReason())));
        assertTrue(world.spoolIsEmpty());
    }

    @Test
    void aManifestThatDoesNotParseIsRefusedRatherThanGuessedAt(@TempDir Path dir) {
        World world = new World(dir);
        world.files.put("manifest.txt", "v9\nfile something\n".getBytes(StandardCharsets.UTF_8));
        ReleaseCase release = world.runningRelease(null, null, TARGET);

        world.runner.ship(release.batch(), release.targets(), OPERATOR);

        BuildReleaseBatch finished =
                world.releases.findBatch(TENANT, release.batch().id()).orElseThrow();
        assertEquals(BuildReleaseBatchStatus.FAILED, finished.status());
        assertEquals(BuildRelease.MANIFEST_INVALID, finished.failureReason());
        assertTrue(world.push.requests.isEmpty());
    }

    @Test
    void anArtifactTheManifestNamesButTheRunnerLacksIsAPullFailure(@TempDir Path dir) {
        World world = new World(dir);
        world.files.put("manifest.txt", "v2\nfile artifact-0-app.jar 3\n".getBytes(StandardCharsets.UTF_8));
        ReleaseCase release = world.runningRelease(null, null, TARGET);

        world.runner.ship(release.batch(), release.targets(), OPERATOR);

        BuildReleaseBatch finished =
                world.releases.findBatch(TENANT, release.batch().id()).orElseThrow();
        assertEquals(BuildReleaseBatchStatus.FAILED, finished.status());
        assertEquals(BuildRelease.PULL_FAILED, finished.failureReason());
        assertTrue(world.push.requests.isEmpty());
        assertTrue(world.spoolIsEmpty());
    }

    @Test
    void aLaterPullFailureKeepsWhatEarlierArtifactsAlreadyDelivered(@TempDir Path dir) {
        World world = new World(dir);
        world.files.put(
                "manifest.txt",
                "v2\nfile artifact-0-app.jar 3\nfile artifact-1-web.tar.gz 3\n".getBytes(StandardCharsets.UTF_8));
        world.files.put("artifact-0-app.jar", "jar".getBytes(StandardCharsets.UTF_8));
        ReleaseCase release = world.runningRelease(null, null, TARGET);

        world.runner.ship(release.batch(), release.targets(), OPERATOR);

        BuildRelease target = world.targetRows(release.batch().id()).get(TARGET);
        assertEquals(BuildReleaseStatus.FAILED, target.status());
        assertEquals(BuildRelease.PULL_FAILED, target.failureReason());
        assertEquals(1, target.artifactCount(), "the first artifact reached the target before the second pull failed");
        assertEquals(3L, target.artifactBytes());
        BuildReleaseBatch batch =
                world.releases.findBatch(TENANT, release.batch().id()).orElseThrow();
        assertEquals(1, batch.artifactCount());
        assertEquals(3L, batch.artifactBytes());
    }

    @Test
    void thePreScriptRunsOnItsOwnTargetAndItsFailureOnlyFailsThatTarget(@TempDir Path dir) {
        World world = new World(dir);
        Script pre = world.scripts.put();
        world.files.put("manifest.txt", "v2\nfile artifact-0-app.jar 3\n".getBytes(StandardCharsets.UTF_8));
        world.files.put("artifact-0-app.jar", "jar".getBytes(StandardCharsets.UTF_8));
        world.commands.exitCodes.put(TARGET_TWO, 1);
        ReleaseCase release = world.runningRelease(pre.id(), null, TARGET, TARGET_TWO);

        world.runner.ship(release.batch(), release.targets(), OPERATOR);

        BuildReleaseBatch finished =
                world.releases.findBatch(TENANT, release.batch().id()).orElseThrow();
        assertEquals(BuildReleaseBatchStatus.PARTIAL, finished.status());
        Map<AgentId, BuildRelease> rows = world.targetRows(release.batch().id());
        assertEquals(BuildReleaseStatus.SUCCEEDED, rows.get(TARGET).status());
        assertEquals(BuildReleaseStatus.FAILED, rows.get(TARGET_TWO).status());
        assertEquals(BuildRelease.PRE_SCRIPT_FAILED, rows.get(TARGET_TWO).failureReason());
        assertTrue(world.commands.seenAgents.contains(TARGET), "the script runs on each target, not the runner");
        assertTrue(world.commands.seenAgents.contains(TARGET_TWO));
        assertEquals(1, world.push.requests.size(), "only the target whose pre succeeded receives the artifact");
    }

    @Test
    void thePostScriptRunsAfterTheArtifactsAndItsFailureSaysTheyLanded(@TempDir Path dir) {
        World world = new World(dir);
        Script post = world.scripts.put();
        world.files.put("manifest.txt", "v2\nfile artifact-0-app.jar 3\n".getBytes(StandardCharsets.UTF_8));
        byte[] jar = "jar".getBytes(StandardCharsets.UTF_8);
        world.files.put("artifact-0-app.jar", jar);
        world.commands.exitCode = 2;
        ReleaseCase release = world.runningRelease(null, post.id(), TARGET);

        world.runner.ship(release.batch(), release.targets(), OPERATOR);

        BuildReleaseBatch finished =
                world.releases.findBatch(TENANT, release.batch().id()).orElseThrow();
        assertEquals(BuildReleaseBatchStatus.FAILED, finished.status());
        assertEquals(BuildReleaseBatch.TARGETS_FAILED, finished.failureReason());
        BuildRelease target = world.targetRows(release.batch().id()).get(TARGET);
        assertEquals(BuildRelease.POST_SCRIPT_FAILED, target.failureReason());
        assertEquals(1, target.artifactCount());
        assertEquals(jar.length, target.artifactBytes());
        assertArrayEquals(jar, world.push.delivered.get("apps/widget/artifact-0-app.jar"));
    }

    @Test
    void aRunnerWithoutASessionAndATargetWithoutOneCarryDifferentCodes(@TempDir Path dir) {
        World world = new World(dir);
        world.files.put("manifest.txt", "v2\nfile artifact-0-app.jar 3\n".getBytes(StandardCharsets.UTF_8));
        world.files.put("artifact-0-app.jar", "jar".getBytes(StandardCharsets.UTF_8));
        world.pull.unreachable = true;
        ReleaseCase runnerLost = world.runningRelease(null, null, TARGET);

        world.runner.ship(runnerLost.batch, runnerLost.targets, OPERATOR);
        BuildReleaseBatch lost =
                world.releases.findBatch(TENANT, runnerLost.batch.id()).orElseThrow();
        assertEquals(BuildRelease.RUNNER_LOST, lost.failureReason());

        world.pull.unreachable = false;
        world.push.unreachable = true;
        ReleaseCase targetLost = world.runningRelease(null, null, TARGET);
        world.runner.ship(targetLost.batch, targetLost.targets, OPERATOR);
        BuildReleaseBatch finished =
                world.releases.findBatch(TENANT, targetLost.batch.id()).orElseThrow();
        assertEquals(BuildReleaseBatch.TARGETS_FAILED, finished.failureReason());
        assertEquals(
                BuildRelease.TARGET_UNREACHABLE,
                world.targetRows(targetLost.batch.id()).get(TARGET).failureReason());
        assertTrue(world.spoolIsEmpty());
    }

    @Test
    void theContentTheTargetHoldsIsKeptBeforeTheReleaseOverwritesIt(@TempDir Path dir) {
        World world = new World(dir);
        world.files.put("manifest.txt", "v2\nfile artifact-0-app.jar 3\n".getBytes(StandardCharsets.UTF_8));
        world.files.put("artifact-0-app.jar", "jar".getBytes(StandardCharsets.UTF_8));
        // The target already holds this file, so the release replaces it and the old content is kept.
        world.targetFiles.put("apps/widget/artifact-0-app.jar", "old".getBytes(StandardCharsets.UTF_8));
        ReleaseCase release = world.runningRelease(null, null, TARGET);

        world.runner.ship(release.batch(), release.targets(), OPERATOR);

        List<BuildReleaseFile> captured =
                world.captured.forBatch(TENANT, release.batch().id());
        assertEquals(1, captured.size(), "one file was touched, so one file was captured");
        BuildReleaseFile file = captured.getFirst();
        assertEquals(BuildReleaseFileAction.REPLACED, file.action(), "the file was there, so it was replaced");
        assertEquals("apps/widget/artifact-0-app.jar", file.relativePath());
        assertEquals(3L, file.oldSizeBytes(), "the old content is three bytes");
        assertNotNull(file.oldSha256(), "the old content is named by its digest");
        assertNotNull(file.backupPath(), "the old content is kept on the control plane");
        assertEquals(BuildReleaseFileRollbackState.PENDING, file.rollbackState(), "nobody has taken it back yet");
    }

    @Test
    void aFileTheReleaseCreatesIsRememberedAsCreatedAndKeepsNothing(@TempDir Path dir) {
        World world = new World(dir);
        world.files.put("manifest.txt", "v2\nfile artifact-0-app.jar 3\n".getBytes(StandardCharsets.UTF_8));
        world.files.put("artifact-0-app.jar", "jar".getBytes(StandardCharsets.UTF_8));
        ReleaseCase release = world.runningRelease(null, null, TARGET);

        world.runner.ship(release.batch(), release.targets(), OPERATOR);

        List<BuildReleaseFile> captured =
                world.captured.forBatch(TENANT, release.batch().id());
        assertEquals(1, captured.size());
        BuildReleaseFile file = captured.getFirst();
        assertEquals(BuildReleaseFileAction.CREATED, file.action(), "the target had no such file");
        assertNull(file.oldSha256(), "there was no old content to keep");
        assertNull(file.backupPath());
    }

    @Test
    void aDispatchAfterCloseEndsEveryTargetInsteadOfLeavingItRunning(@TempDir Path dir) {
        World world = new World(dir);
        ReleaseCase release = world.runningRelease(null, null, TARGET);

        world.runner.close();
        world.runner.dispatch(release.batch(), release.targets(), OPERATOR);

        BuildRelease target = world.targetRows(release.batch().id()).get(TARGET);
        assertEquals(
                BuildReleaseStatus.FAILED,
                target.status(),
                "a driver that will never run must not leave the row RUNNING");
        BuildReleaseBatch batch =
                world.releases.findBatch(TENANT, release.batch().id()).orElseThrow();
        assertEquals(
                BuildRelease.INTERNAL,
                batch.failureReason(),
                "the terminal names the platform, not a target that never answered");
        assertTrue(batch.failureDetail().contains("shutting down"), batch.failureDetail());
    }

    @Test
    void aDispatchedReleaseCarriesTheRequestSnapshotOntoTheWorker(@TempDir Path dir) {
        World world = new World(dir);
        world.files.put("manifest.txt", "v2\nfile artifact-0-app.jar 3\n".getBytes(StandardCharsets.UTF_8));
        world.files.put("artifact-0-app.jar", "jar".getBytes(StandardCharsets.UTF_8));
        ReleaseCase release = world.runningRelease(null, null, TARGET);
        PermissionSnapshot snapshot = RolePolicy.legacySnapshot(OPERATOR, false);

        try {
            PermissionContext.runWith(
                    snapshot, () -> world.runner.dispatch(release.batch(), release.targets(), OPERATOR));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (world.seenSnapshot.get() == null && System.nanoTime() < deadline) {
                Thread.onSpinWait();
            }
            assertEquals(snapshot, world.seenSnapshot.get(), "the worker had to inherit the request's snapshot");
        } finally {
            world.runner.close();
        }
    }

    /** One batch and its target rows, created in the fake store the way the start use case creates them. */
    private record ReleaseCase(BuildReleaseBatch batch, List<BuildRelease> targets) {}

    /** Everything one case needs, wired the way production wires it, over an in-memory wire. */
    private static final class World {

        final Map<String, byte[]> files = new LinkedHashMap<>();
        /** The files the target machines already hold; a capture looks for them here. */
        final Map<String, byte[]> targetFiles = new LinkedHashMap<>();

        final List<String> pullsAndPushes = Collections.synchronizedList(new ArrayList<>());
        final Configs configs = new Configs();
        final Runs runs = new Runs();
        final Releases releases = new Releases();
        final Steps steps = new Steps();
        final Agents agents = new Agents();
        final Pull pull = new Pull(files, pullsAndPushes, targetFiles);
        final Push push = new Push(pullsAndPushes);
        final Ledger ledger = new Ledger();
        final Audit audit = new Audit();
        final Commands commands = new Commands();
        final Scripts scripts = new Scripts();
        final TransferSpool spool;
        final CapturedFiles captured = new CapturedFiles();
        final ReleaseBackupStore backups;
        final PullFileUseCase pullFile;
        final PushFileUseCase pushFile;
        final FinishBuildReleaseUseCase finish;
        final BuildReleaseRunner runner;
        final AtomicReference<PermissionSnapshot> seenSnapshot = new AtomicReference<>();

        World(Path dir) {
            agents.put(new AgentRecord(RUNNER, TENANT, "builder-1", "00", "1.0", NOW, NOW, null, SubjectKind.RUNNER));
            agents.put(new AgentRecord(TARGET, TENANT, "web-01", "00", "1.0", NOW, NOW, null, SubjectKind.AGENT));
            agents.put(new AgentRecord(TARGET_TWO, TENANT, "web-02", "00", "1.0", NOW, NOW, null, SubjectKind.AGENT));
            spool = new TransferSpool(dir.resolve("spool"), 1_048_576L);
            backups = com.lightningpom.contract.support.ContractAdapters.releaseBackupStore(
                    new SpoolReleaseBackupStore(spool));
            SpoolLeftoverSource leftovers = new SpoolLeftoverSource() {
                @Override
                public SpoolLeftovers leftovers(Instant now, Predicate<String> stillInFlight) {
                    return new SpoolLeftovers(List.of(), List.of());
                }
            };
            pullFile = new PullFileUseCase(
                    agents,
                    pull,
                    audit,
                    ledger,
                    DIRECT,
                    leftovers,
                    new PullSpoolReconciler(ledger, audit, DIRECT),
                    Duration.ofMinutes(10));
            pushFile = new PushFileUseCase(agents, push, audit, ledger, DIRECT, Duration.ofMinutes(10));
            RunScriptUseCase runScript = new RunScriptUseCase(
                    scripts,
                    new ScriptRuns(),
                    new Assets(),
                    new Cipher(),
                    new DispatchCommandUseCase(agents, commands, audit, DIRECT),
                    audit,
                    DIRECT);
            finish = new FinishBuildReleaseUseCase(releases, audit, DIRECT, new AuditGapCounter());
            runner = new BuildReleaseRunner(
                    configs,
                    runs,
                    releases,
                    steps,
                    captured,
                    backups,
                    audit,
                    DIRECT,
                    com.lightningpom.contract.support.ContractAdapters.pullFile(pullFile),
                    com.lightningpom.contract.support.ContractAdapters.releaseFilePusher(pushFile),
                    new com.lightningpom.asset.core.usecase.PipelineRunScriptAdapter(runScript),
                    finish,
                    com.lightningpom.contract.support.ContractAdapters.transferSpool(spool),
                    Clock.systemUTC(),
                    new ApplicationEventPublisher() {
                        @Override
                        public void publishEvent(ApplicationEvent event) {
                            capture(event);
                        }

                        @Override
                        public void publishEvent(Object event) {
                            capture(event);
                        }

                        private void capture(Object event) {
                            if (event instanceof PipelineProgressEvent) {
                                seenSnapshot.set(PermissionContext.current());
                            }
                        }
                    });
        }

        /** True when nothing was left in the spool's published-download directory. */
        boolean spoolIsEmpty() {
            Path pulls = spool.directory().resolve("pulls");
            if (!Files.isDirectory(pulls)) {
                return true;
            }
            try (var entries = Files.list(pulls)) {
                return entries.findAny().isEmpty();
            } catch (IOException unreadable) {
                throw new UncheckedIOException(unreadable);
            }
        }

        Map<AgentId, BuildRelease> targetRows(UUID batchId) {
            Map<AgentId, BuildRelease> out = new LinkedHashMap<>();
            for (BuildRelease row : releases.targets(TENANT, batchId)) {
                out.put(row.targetAgentId(), row);
            }
            return out;
        }

        ReleaseCase runningRelease(UUID preScript, UUID postScript, AgentId... targets) {
            BuildRun run = runs.succeeded;
            UUID batchId = UUID.randomUUID();
            List<BuildRelease> rows = new ArrayList<>();
            for (int index = 0; index < targets.length; index++) {
                AgentId agent = targets[index];
                rows.add(new BuildRelease(
                        UUID.randomUUID(),
                        batchId,
                        TENANT,
                        CONFIG,
                        run.id(),
                        BuildReleaseStatus.RUNNING,
                        agent,
                        "artifacts",
                        index == 0 ? "apps/widget" : "apps/two",
                        false,
                        preScript,
                        postScript,
                        OPERATOR.id(),
                        NOW,
                        null,
                        null,
                        0,
                        0,
                        null,
                        null));
            }
            BuildReleaseBatch batch = new BuildReleaseBatch(
                    batchId,
                    TENANT,
                    CONFIG,
                    run.id(),
                    BuildReleaseBatchStatus.RUNNING,
                    rows.size(),
                    0,
                    0,
                    preScript,
                    postScript,
                    OPERATOR.id(),
                    NOW,
                    null,
                    0,
                    0,
                    null,
                    null);
            releases.createRunning(batch, rows);
            return new ReleaseCase(batch, rows);
        }
    }

    /** The runner's artifact root and the two wires, keyed by the path relative to that root. */
    private static final class Pull implements FilePullGateway {

        private final Map<String, byte[]> files;
        private final Map<String, byte[]> targetFiles;
        private final List<String> timeline;
        boolean unreachable;

        Pull(Map<String, byte[]> files, List<String> timeline, Map<String, byte[]> targetFiles) {
            this.files = files;
            this.timeline = timeline;
            this.targetFiles = targetFiles;
        }

        @Override
        public Pulled pull(AgentRecord agent, FilePull pull) {
            if (unreachable) {
                throw new AgentUnreachableException("runner has no live session");
            }
            // A pull from the runner reads the run's artifacts; a pull from a target reads what that
            // machine currently holds, which is the content a rollback would have to put back.
            boolean fromRunner = RUNNER.equals(agent.id());
            byte[] content = fromRunner
                    ? files.get(withoutRunDirectory(pull.relativePath()))
                    : targetFiles.get(pull.relativePath());
            if (content == null) {
                throw new FileTransferRejectedException(ErrorCode.NO_SUCH_FILE, "no such file inside the root");
            }
            try {
                Files.write(pull.destination(), content);
            } catch (IOException failed) {
                throw new UncheckedIOException(failed);
            }
            timeline.add((fromRunner ? "pull:" : "capture:") + pull.relativePath());
            return new Pulled(pull.destination(), content.length, OpaqueBytes.of(Digests.sha256(content)));
        }

        private static String withoutRunDirectory(String path) {
            // <configId>/<buildNo>/<name>; the fixture only cares about the name.
            return path.substring(path.lastIndexOf('/') + 1);
        }
    }

    /** The captured files of a release, in memory. */
    private static final class CapturedFiles implements BuildReleaseFileStore {

        // The runner captures once per target on its own virtual thread, so every method here is guarded:
        // capture's iterate-then-add is one compound, not two independent operations.
        private final List<BuildReleaseFile> rows = new ArrayList<>();

        @Override
        public synchronized void capture(BuildReleaseFile file) {
            for (BuildReleaseFile row : rows) {
                if (row.targetId().equals(file.targetId()) && row.relativePath().equals(file.relativePath())) {
                    throw new IllegalStateException("that path was already captured");
                }
            }
            rows.add(file);
        }

        @Override
        public synchronized List<BuildReleaseFile> forBatch(TenantId tenant, UUID batchId) {
            return rows.stream()
                    .filter(row -> row.tenant().equals(tenant) && row.batchId().equals(batchId))
                    .toList();
        }

        @Override
        public synchronized List<BuildReleaseFile> forTenant(TenantId tenant) {
            return rows.stream().filter(row -> row.tenant().equals(tenant)).toList();
        }

        @Override
        public synchronized List<BuildReleaseFile> forTarget(TenantId tenant, UUID batchId, UUID targetId) {
            return rows.stream()
                    .filter(row -> row.tenant().equals(tenant)
                            && row.batchId().equals(batchId)
                            && row.targetId().equals(targetId))
                    .toList();
        }

        @Override
        public synchronized boolean markRollback(
                TenantId tenant,
                UUID batchId,
                UUID targetId,
                String relativePath,
                BuildReleaseFileRollbackState state,
                Instant at) {
            for (int index = 0; index < rows.size(); index++) {
                BuildReleaseFile row = rows.get(index);
                if (row.tenant().equals(tenant)
                        && row.batchId().equals(batchId)
                        && row.targetId().equals(targetId)
                        && row.relativePath().equals(relativePath)
                        && row.rollbackState() == BuildReleaseFileRollbackState.PENDING) {
                    rows.set(
                            index,
                            new BuildReleaseFile(
                                    row.id(),
                                    row.tenant(),
                                    row.batchId(),
                                    row.targetId(),
                                    row.relativePath(),
                                    row.action(),
                                    row.oldSha256(),
                                    row.oldSizeBytes(),
                                    row.backupPath(),
                                    state,
                                    row.capturedAt(),
                                    at));
                    return true;
                }
            }
            return false;
        }

        @Override
        public synchronized int clear(TenantId tenant, UUID batchId, Instant now) {
            int before = rows.size();
            rows.removeIf(row -> row.tenant().equals(tenant) && row.batchId().equals(batchId));
            return before - rows.size();
        }
    }

    private static final class Push implements FilePushGateway {

        private final List<String> timeline;
        final List<FilePush> requests = Collections.synchronizedList(new ArrayList<>());
        final Map<String, byte[]> delivered = new ConcurrentHashMap<>();
        AgentId failForAgent;
        boolean unreachable;
        Runnable afterPush;

        Push(List<String> timeline) {
            this.timeline = timeline;
        }

        @Override
        public Pushed push(AgentRecord agent, FilePush push) {
            if (unreachable) {
                throw new AgentUnreachableException("target has no live session");
            }
            if (failForAgent != null && agent.id().equals(failForAgent)) {
                throw new FileTransferRejectedException(
                        ErrorCode.INVALID_REQUEST, "the directory the write would land in does not exist yet");
            }
            try {
                byte[] content = Files.readAllBytes(push.source());
                delivered.put(push.relativePath(), content);
            } catch (IOException failed) {
                throw new UncheckedIOException(failed);
            }
            requests.add(push);
            timeline.add("push:" + push.relativePath());
            if (afterPush != null) {
                afterPush.run();
            }
            return new Pushed(push.transferId(), push.sizeBytes(), push.sha256());
        }
    }

    private static final class Ledger implements TransferLedger {

        private final Map<String, Transfer> rows = new ConcurrentHashMap<>();

        @Override
        public void opened(Transfer transfer) {
            rows.put(transfer.transferId(), transfer);
        }

        @Override
        public boolean finished(
                TenantId tenant,
                String transferId,
                State state,
                long bytesTransferred,
                Verified verified,
                String detail,
                Instant at) {
            Transfer row = rows.get(transferId);
            if (row == null || row.state() != State.IN_FLIGHT) {
                return false;
            }
            long size = verified == null ? row.sizeBytes() : verified.sizeBytes();
            String sha = verified == null ? row.sha256() : verified.sha256();
            rows.put(
                    transferId,
                    new Transfer(
                            row.transferId(),
                            row.tenant(),
                            row.agent(),
                            row.direction(),
                            row.pathDigest(),
                            size,
                            sha,
                            state,
                            bytesTransferred,
                            detail,
                            row.openedAt(),
                            at,
                            row.progressAt()));
            return true;
        }

        @Override
        public Optional<Transfer> find(TenantId tenant, String transferId) {
            return Optional.ofNullable(rows.get(transferId))
                    .filter(row -> row.tenant().equals(tenant));
        }

        @Override
        public Optional<Transfer> findById(String transferId) {
            return Optional.ofNullable(rows.get(transferId));
        }

        @Override
        public boolean requestCancel(TenantId tenant, String transferId, String reason, Instant at) {
            return false;
        }

        @Override
        public Optional<String> cancelRequested(TenantId tenant, String transferId) {
            return Optional.empty();
        }

        @Override
        public List<Transfer> recent(TenantId tenant, AgentId agent, int limit) {
            return List.of();
        }

        @Override
        public boolean progress(TenantId tenant, String transferId, long bytesTransferred, Instant at) {
            return false;
        }

        @Override
        public int collect(Instant now, Duration keep) {
            return 0;
        }
    }

    private static final class Commands implements CommandGateway {

        Integer exitCode = 0;
        final Map<AgentId, Integer> exitCodes = new ConcurrentHashMap<>();
        final Set<AgentId> seenAgents = ConcurrentHashMap.newKeySet();

        @Override
        public CommandResult dispatch(AgentRecord agent, CommandExecutionSpec spec) {
            seenAgents.add(agent.id());
            int code = exitCodes.getOrDefault(agent.id(), exitCode);
            return new CommandResult(
                    spec.commandId(),
                    code,
                    CommandResult.EMPTY_SHA256,
                    12,
                    CommandResult.EMPTY_SHA256,
                    0,
                    false,
                    false,
                    false);
        }

        @Override
        public AbortOutcome abort(AgentRecord agent, String commandId, String reason, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void disconnect(AgentId agent, String reason) {}
    }

    private static final class Audit implements AuditRecorder {

        final List<AuditEvent> events = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void append(AuditEvent event) {
            events.add(event);
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }

    private static final class Configs implements BuildConfigStore {

        @Override
        public List<BuildConfig> list(TenantId tenant) {
            return List.of(config());
        }

        @Override
        public Optional<BuildConfig> find(TenantId tenant, UUID id) {
            return CONFIG.equals(id) ? Optional.of(config()) : Optional.empty();
        }

        @Override
        public Optional<BuildConfig> findById(UUID id) {
            return CONFIG.equals(id) ? Optional.of(config()) : Optional.empty();
        }

        @Override
        public Optional<BuildConfig> findByName(TenantId tenant, String name) {
            return Optional.empty();
        }

        @Override
        public List<BuildConfig> listByRepository(TenantId tenant, UUID repositoryId) {
            return List.of();
        }

        @Override
        public void create(BuildConfig config) {}

        @Override
        public boolean update(BuildConfig config, Instant expectedUpdatedAt) {
            return false;
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return false;
        }

        private static BuildConfig config() {
            return new BuildConfig(
                    CONFIG,
                    TENANT,
                    "widget",
                    REPOSITORY,
                    "main",
                    "mvn -B package",
                    List.of("target/app.jar"),
                    14,
                    NOW,
                    "owner-1",
                    NOW,
                    "owner-1");
        }
    }

    private static final class Runs implements BuildRunStore {

        final BuildRun succeeded = new BuildRun(
                UUID.randomUUID(),
                TENANT,
                CONFIG,
                3,
                BuildRunStatus.SUCCEEDED,
                RUNNER,
                "owner-1",
                NOW.minusSeconds(60),
                NOW.minusSeconds(59),
                NOW.minusSeconds(10),
                0,
                null,
                false,
                "0123456789abcdef0123456789abcdef01234567");

        @Override
        public BuildRun createQueued(
                TenantId tenant, UUID id, UUID configId, AgentId runnerId, String requestedBy, Instant requestedAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<BuildRun> find(TenantId tenant, UUID id) {
            return succeeded.id().equals(id) && tenant.equals(TENANT) ? Optional.of(succeeded) : Optional.empty();
        }

        @Override
        public List<BuildRun> recent(TenantId tenant, UUID configId, int limit) {
            return List.of(succeeded);
        }

        @Override
        public Optional<String> findLastSucceededCommit(TenantId tenant, UUID configId) {
            return Optional.empty();
        }

        @Override
        public boolean markRunning(TenantId tenant, UUID id, Instant startedAt) {
            return false;
        }

        @Override
        public boolean finish(
                TenantId tenant,
                UUID id,
                BuildRunStatus status,
                Integer exitCode,
                String failureReason,
                String commitSha,
                String sourceRevision,
                boolean logTruncated,
                Instant finishedAt) {
            return false;
        }
    }

    private static final class Releases implements BuildReleaseStore {

        final Map<UUID, BuildReleaseBatch> batches = new ConcurrentHashMap<>();
        final Map<UUID, BuildRelease> rows = new ConcurrentHashMap<>();

        @Override
        public boolean createRunning(BuildReleaseBatch batch, List<BuildRelease> targets) {
            batches.put(batch.id(), batch);
            for (BuildRelease row : targets) {
                rows.put(row.id(), row);
            }
            return true;
        }

        @Override
        public Optional<BuildReleaseBatch> findBatch(TenantId tenant, UUID batchId) {
            return Optional.ofNullable(batches.get(batchId))
                    .filter(row -> row.tenant().equals(tenant));
        }

        @Override
        public Optional<BuildReleaseBatch> findRunningForRun(TenantId tenant, UUID runId) {
            return batches.values().stream()
                    .filter(row -> row.tenant().equals(tenant))
                    .filter(row -> row.runId().equals(runId) && row.status() == BuildReleaseBatchStatus.RUNNING)
                    .findFirst();
        }

        private final Set<UUID> cancelledBatches = new HashSet<>();

        @Override
        public boolean requestCancel(TenantId tenant, UUID batchId, Instant requestedAt) {
            BuildReleaseBatch found = batches.get(batchId);
            if (found == null
                    || !found.tenant().equals(tenant)
                    || found.status().isTerminal()) {
                return false;
            }
            return cancelledBatches.add(batchId);
        }

        @Override
        public boolean cancelRequested(TenantId tenant, UUID batchId) {
            BuildReleaseBatch found = batches.get(batchId);
            return found != null && found.tenant().equals(tenant) && cancelledBatches.contains(batchId);
        }

        @Override
        public List<BuildReleaseBatch> recentForRun(TenantId tenant, UUID runId, int limit) {
            return List.of();
        }

        @Override
        public List<BuildReleaseBatch> recentForConfig(TenantId tenant, UUID configId, int limit) {
            return List.of();
        }

        @Override
        public List<BuildRelease> targets(TenantId tenant, UUID batchId) {
            return rows.values().stream()
                    .filter(row -> row.tenant().equals(tenant) && row.batchId().equals(batchId))
                    .toList();
        }

        @Override
        public Optional<BuildRelease> findTarget(TenantId tenant, UUID targetId) {
            return Optional.ofNullable(rows.get(targetId))
                    .filter(row -> row.tenant().equals(tenant));
        }

        @Override
        public boolean startTarget(TenantId tenant, UUID targetId, Instant startedAt) {
            BuildRelease row = rows.get(targetId);
            if (row == null || !row.tenant().equals(tenant) || row.status() != BuildReleaseStatus.RUNNING) {
                return false;
            }
            rows.put(
                    targetId,
                    copyTarget(
                            row,
                            row.status(),
                            row.artifactCount(),
                            row.artifactBytes(),
                            row.failureReason(),
                            row.failureDetail(),
                            row.finishedAt(),
                            startedAt));
            return true;
        }

        @Override
        public boolean finishTarget(
                TenantId tenant,
                UUID targetId,
                BuildReleaseStatus status,
                int artifactCount,
                long artifactBytes,
                String failureReason,
                String failureDetail,
                Instant finishedAt) {
            BuildRelease row = rows.get(targetId);
            if (row == null || !row.tenant().equals(tenant) || row.status() != BuildReleaseStatus.RUNNING) {
                return false;
            }
            rows.put(
                    targetId,
                    copyTarget(
                            row,
                            status,
                            artifactCount,
                            artifactBytes,
                            failureReason,
                            failureDetail,
                            finishedAt,
                            row.startedAt()));
            return true;
        }

        @Override
        public boolean finishBatch(
                TenantId tenant,
                UUID batchId,
                BuildReleaseBatchStatus status,
                int succeededCount,
                int failedCount,
                int artifactCount,
                long artifactBytes,
                String failureReason,
                String failureDetail,
                Instant finishedAt) {
            BuildReleaseBatch batch = batches.get(batchId);
            if (batch == null || !batch.tenant().equals(tenant) || batch.status() != BuildReleaseBatchStatus.RUNNING) {
                return false;
            }
            batches.put(
                    batchId,
                    new BuildReleaseBatch(
                            batch.id(),
                            batch.tenant(),
                            batch.configId(),
                            batch.runId(),
                            status,
                            batch.targetCount(),
                            succeededCount,
                            failedCount,
                            batch.preScriptId(),
                            batch.postScriptId(),
                            batch.requestedBy(),
                            batch.requestedAt(),
                            finishedAt,
                            artifactCount,
                            artifactBytes,
                            failureReason,
                            failureDetail));
            return true;
        }

        private static BuildRelease copyTarget(
                BuildRelease row,
                BuildReleaseStatus status,
                int artifactCount,
                long artifactBytes,
                String failureReason,
                String failureDetail,
                Instant finishedAt,
                Instant startedAt) {
            return new BuildRelease(
                    row.id(),
                    row.batchId(),
                    row.tenant(),
                    row.configId(),
                    row.runId(),
                    status,
                    row.targetAgentId(),
                    row.rootId(),
                    row.targetPath(),
                    row.replaceExisting(),
                    row.preScriptId(),
                    row.postScriptId(),
                    row.requestedBy(),
                    row.requestedAt(),
                    startedAt,
                    finishedAt,
                    artifactCount,
                    artifactBytes,
                    failureReason,
                    failureDetail);
        }
    }

    private static final class Steps implements BuildReleaseStepStore {

        private final List<BuildReleaseStep> rows = Collections.synchronizedList(new ArrayList<>());
        private final AtomicLong sequence = new AtomicLong();

        @Override
        public void append(
                TenantId tenant,
                UUID batchId,
                UUID targetId,
                BuildReleaseStepKind kind,
                BuildReleaseStepStatus status,
                String detail,
                Instant occurredAt) {
            rows.add(new BuildReleaseStep(
                    sequence.incrementAndGet(), tenant, batchId, targetId, kind, status, detail, occurredAt));
        }

        @Override
        public List<BuildReleaseStep> read(
                TenantId tenant, UUID batchId, UUID targetId, long afterSequence, int limit) {
            synchronized (rows) {
                return rows.stream()
                        .filter(row ->
                                row.tenant().equals(tenant) && row.batchId().equals(batchId))
                        .filter(row -> targetId == null || targetId.equals(row.targetId()))
                        .filter(row -> row.sequence() > afterSequence)
                        .sorted(Comparator.comparingLong(BuildReleaseStep::sequence))
                        .limit(limit)
                        .toList();
            }
        }

        List<BuildReleaseStep> ofBatch(UUID batchId) {
            synchronized (rows) {
                return rows.stream()
                        .filter(row -> row.batchId().equals(batchId))
                        .sorted(Comparator.comparingLong(BuildReleaseStep::sequence))
                        .toList();
            }
        }
    }

    private static final class Agents implements AgentStore {

        private final Map<AgentId, AgentRecord> rows = new LinkedHashMap<>();

        void put(AgentRecord agent) {
            rows.put(agent.id(), agent);
        }

        @Override
        public void save(AgentRecord agent) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            return Optional.ofNullable(rows.get(id))
                    .filter(agent -> agent.tenant().equals(tenant));
        }

        @Override
        public Optional<AgentRecord> findByName(TenantId tenant, String name) {
            return Optional.empty();
        }

        @Override
        public List<AgentRecord> list(TenantId tenant) {
            return List.of();
        }

        @Override
        public List<AgentRecord> listRunners(TenantId tenant) {
            return List.of();
        }

        @Override
        public void markSeen(TenantId tenant, AgentId id, Instant seenAt) {}

        @Override
        public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
            return false;
        }

        @Override
        public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
            return Optional.empty();
        }
    }

    private static final class Scripts implements ScriptStore {

        private final Map<UUID, Script> rows = new LinkedHashMap<>();

        Script put() {
            Script script = new Script(
                    UUID.randomUUID(),
                    TENANT,
                    "deploy",
                    "",
                    "echo ok",
                    "",
                    NOW,
                    "owner-1",
                    NOW,
                    "owner-1",
                    ScriptKind.SHELL);
            rows.put(script.id(), script);
            return script;
        }

        @Override
        public PageResult<Script> page(
                TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
            return PageSlices.of(
                    list(tenant), script -> scope.allows(script.id(), script.createdBy(), callerId), request);
        }

        /** Not a port method: this is the double's own list, the one {@link #page} slices. */
        public List<Script> list(TenantId tenant) {
            return List.copyOf(rows.values());
        }

        @Override
        public Optional<Script> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id))
                    .filter(script -> script.tenant().equals(tenant));
        }

        @Override
        public Optional<Script> findByName(TenantId tenant, String name) {
            return Optional.empty();
        }

        @Override
        public void create(Script script) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean update(Script script, Instant expectedUpdatedAt) {
            return false;
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return false;
        }
    }

    private static final class ScriptRuns implements ScriptRunStore {

        @Override
        public void record(ScriptRun run) {}

        @Override
        public List<ScriptRun> list(TenantId tenant, UUID scriptId, int limit) {
            return List.of();
        }
    }

    private static final class Assets implements AssetStore {

        @Override
        public PageResult<Asset> page(
                TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
            return PageSlices.of(List.of(), asset -> scope.allows(asset.id(), null, callerId), request);
        }

        /** Not a port method: this is the double's own list, the one {@link #page} slices. */
        public List<Asset> list(TenantId tenant) {
            return List.of();
        }

        @Override
        public Optional<Asset> find(TenantId tenant, UUID id) {
            return Optional.empty();
        }

        @Override
        public void create(Asset asset) {}

        @Override
        public boolean update(Asset asset, Instant expectedUpdatedAt) {
            return false;
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return false;
        }
    }

    private static final class Cipher implements AssetSecretCipher {

        @Override
        public SealedSecret seal(AssetCredentials credentials) {
            throw new UnsupportedOperationException();
        }

        @Override
        public AssetCredentials open(SealedSecret sealed) {
            return AssetCredentials.password("secret");
        }
    }
}
